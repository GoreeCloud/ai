package com.goreecloud.ai.preview;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.io.InputStream;
import java.net.HttpURLConnection;
import javax.net.ssl.HttpsURLConnection;

/** One approved message. It may take several steps when tools were offered. One credential lease for each step, no retry. */
final class OpenRouterTurnCall implements LocalTurnSession.ProviderCall {
    interface CredentialLease {
        // Must return a caller-owned disposable copy for the exact approved workspace.
        char[] acquire();
    }
    interface ConnectionFactory {
        HttpURLConnection open() throws IOException;
    }
    /** Runs what a model asked for, after checking what the person allows. It may wait for an answer from them. */
    interface ToolRunner {
        List<String> run(List<ToolCalls.Call> calls) throws IOException;
        /** Called from another thread. Anything waiting must give up. */
        void stop();
    }
    // Long enough for the largest approved output; inactivity is bounded separately below.
    static final long WINDOW_SECONDS = 180;
    /** For a reply allowed to be long, such as a web page. */
    static final long LONG_WINDOW_SECONDS = 420;
    private final OpenRouterRequest request;
    private final CredentialLease credential;
    private final Executor worker;
    private final ScheduledExecutorService stopWorker;
    private final ConnectionFactory factory;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicBoolean expired = new AtomicBoolean();
    private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();
    private volatile String answeredModel;
    private volatile OpenRouterRun usage;
    private volatile long startedAt, finishedAt;
    private ToolRunner runner;
    private Supplier<CredentialLease> renew;

    /** Provider-reported metadata for display only; null until a valid reply frame arrives. */
    String answeredModel() { return answeredModel; }

    /** Provider-reported usage with locally measured time, for a finished reply. */
    OpenRouterRun run() {
        OpenRouterRun reported = usage;
        long millis = finishedAt == 0 ? OpenRouterRun.UNKNOWN : (finishedAt - startedAt) / 1_000_000;
        return reported == null ? new OpenRouterRun(answeredModel, -1, -1, -1, millis, request.mayKeep)
                : new OpenRouterRun(answeredModel, reported.inputTokens, reported.outputTokens, reported.cost, millis, request.mayKeep);
    }

    OpenRouterTurnCall(OpenRouterRequest request, CredentialLease credential,
            Executor worker, ScheduledExecutorService stopWorker) {
        this(request, credential, worker, stopWorker,
                () -> (HttpsURLConnection) OpenRouterRequest.ENDPOINT.toURL().openConnection(Proxy.NO_PROXY));
    }
    // Package-private injection only for synthetic tests; no UI-controlled endpoint.
    OpenRouterTurnCall(OpenRouterRequest request, CredentialLease credential, Executor worker,
            ScheduledExecutorService stopWorker, ConnectionFactory factory) {
        this.request = Objects.requireNonNull(request);
        this.credential = Objects.requireNonNull(credential);
        this.worker = Objects.requireNonNull(worker);
        this.stopWorker = Objects.requireNonNull(stopWorker);
        this.factory = Objects.requireNonNull(factory);
    }

    /** Must be set before starting when the request offers tools. */
    OpenRouterTurnCall withTools(ToolRunner runner, Supplier<CredentialLease> renew) {
        if (started.get()) throw new IllegalStateException("Call already used");
        this.runner = Objects.requireNonNull(runner); this.renew = Objects.requireNonNull(renew);
        return this;
    }

    @Override public void start(String prompt, LocalTurnSession.Listener listener) {
        Objects.requireNonNull(listener);
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("Call already used");
        request.requirePrompt(prompt);
        worker.execute(() -> run(listener));
    }

    @Override public void requestStop() {
        if (stopped.compareAndSet(false, true)) stopWorker.execute(() -> { if (runner != null) runner.stop(); disconnect(); });
    }

    private void disconnect() {
        HttpURLConnection connection = active.getAndSet(null);
        if (connection != null) connection.disconnect();
    }

    private boolean cancelled() { return stopped.get() || expired.get(); }

    private void ensureActive() throws IOException {
        if (expired.get()) throw new SocketTimeoutException("Request window expired");
        if (stopped.get()) throw new IOException("Request stopped");
    }

    static String authorization(char[] secret) {
        if (secret == null || secret.length < 16 || secret.length > 512)
            throw new IllegalArgumentException("Invalid provider credential");
        for (char c : secret) if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '-' || c == '_'))
            throw new IllegalArgumentException("Invalid provider credential");
        return "Bearer " + new String(secret);
    }

    /** The person's own server decides what its tokens look like, so any plain visible characters are let through. */
    static String serverAuthorization(char[] secret) {
        if (secret == null || secret.length < 8 || secret.length > 1_024) throw new IllegalArgumentException("Invalid access token");
        for (char c : secret) if (c < '!' || c > '~') throw new IllegalArgumentException("Invalid access token");
        return "Bearer " + new String(secret);
    }

    /** Several steps count as one reply: tokens and cost are added up. */
    private void count(OpenRouterRun step) {
        OpenRouterRun before = usage;
        usage = before == null ? step : new OpenRouterRun(step.model, sum(before.inputTokens, step.inputTokens), sum(before.outputTokens, step.outputTokens),
                before.cost < 0 || step.cost < 0 ? Math.max(before.cost, step.cost) : before.cost + step.cost, OpenRouterRun.UNKNOWN);
    }
    private static long sum(long a, long b) { return a < 0 || b < 0 ? Math.max(a, b) : a + b; }

    private void run(LocalTurnSession.Listener listener) {
        if (cancelled()) return;
        startedAt = System.nanoTime();
        LocalTurnController.Failure failure;
        OpenRouterRequest step = request;
        CredentialLease lease = credential;
        boolean[] spoke = {false};
        while (true) {
            ToolCalls calls = step.tools.isEmpty() || step.rounds.size() >= ToolOffer.MAX_ROUNDS || runner == null ? null : new ToolCalls();
            StringBuilder text = new StringBuilder();
            failure = step(step, lease, calls, text, spoke, listener);
            if (failure != null || cancelled() || calls == null || !calls.any()) break;
            try {
                List<ToolCalls.Call> wanted = calls.calls();
                // No time limit while a person decides. Each tool has its own.
                step = step.after(new ToolCalls.Round(text.toString(), calls.thinking(), wanted, runner.run(wanted)), answeredModel);
                if (cancelled()) break;
                lease = renew.get();
            } catch (IOException | RuntimeException rejected) {
                failure = LocalTurnController.Failure.INVALID_REPLY;
                break;
            }
        }
        finishedAt = System.nanoTime();
        if (stopped.get()) return;
        if (expired.get()) failure = LocalTurnController.Failure.TIMEOUT;
        if (failure == null) listener.onComplete();
        else listener.onFailure(failure);
    }

    /** One request and its answer. Null when it arrived whole. */
    private LocalTurnController.Failure step(OpenRouterRequest request, CredentialLease credential, ToolCalls calls, StringBuilder said, boolean[] spoke, LocalTurnSession.Listener listener) {
        ScheduledFuture<?> deadline = null;
        char[] secret = null;
        LocalTurnController.Failure failure = null;
        try {
            // The person's own computer may take as long as it needs. It gives a sign of life every few seconds.
            if (!request.own) deadline = stopWorker.schedule(() -> {
                expired.set(true);
                disconnect();
            }, request.maxTokens > OpenRouterRequest.MAX_OUTPUT_TOKENS ? LONG_WINDOW_SECONDS : WINDOW_SECONDS, TimeUnit.SECONDS);
            ensureActive();
            secret = credential.acquire();
            String auth = request.own ? serverAuthorization(secret) : authorization(secret);
            Arrays.fill(secret, '\0'); secret = null;
            ensureActive();
            HttpURLConnection connection = factory.open();
            active.set(connection);
            ensureActive();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(15_000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", auth);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Connection", "close");
            byte[] body = request.body();
            // Listening to a sound or watching a video takes a model longer before its first word.
            if (body.length > 2_000_000 || request.own) connection.setReadTimeout(60_000);
            connection.setFixedLengthStreamingMode(body.length);
            ensureActive();
            try (OutputStream out = connection.getOutputStream()) {
                ensureActive();
                out.write(body);
            } finally { Arrays.fill(body, (byte) 0); }
            ensureActive();
            int status = connection.getResponseCode();
            ensureActive();
            if (status != 200) {
                failure = request.own && (status == 400 || status == 503) ? serverFailure(status, refusal(connection)) : statusFailure(status);
            } else if (!eventStream(connection.getHeaderField("Content-Type"),
                    connection.getHeaderField("Content-Encoding"))) {
                failure = LocalTurnController.Failure.INVALID_REPLY;
            } else {
                try (Reader response = new InputStreamReader(connection.getInputStream(),
                        StandardCharsets.UTF_8.newDecoder())) {
                    LocalSseReader.EventSink sink = text -> {
                                if (cancelled()) return false;
                                // What it says after a tool starts a new paragraph.
                                if (said.length() == 0 && spoke[0]) listener.onText("\n\n");
                                said.append(text);
                                spoke[0] = true;
                                listener.onText(text);
                                return !cancelled();
                            };
                    LocalGatewayReply.Result result = request.own ? OpenRouterReply.readOwn(response, this::cancelled, sink, model -> answeredModel = model, this::count)
                            : OpenRouterReply.read(response, request.isAutomatic() ? null : request.model, this::cancelled, sink, model -> answeredModel = model, this::count, calls);
                    if (result != LocalGatewayReply.Result.COMPLETE)
                        failure = LocalGatewayTurnCall.failureFor(result);
                }
            }
        } catch (SocketTimeoutException ignored) {
            failure = LocalTurnController.Failure.TIMEOUT;
        } catch (IOException | RuntimeException ignored) {
            failure = LocalTurnController.Failure.TRANSPORT;
        } finally {
            if (secret != null) Arrays.fill(secret, '\0');
            if (deadline != null) deadline.cancel(false);
            disconnect();
        }
        return failure;
    }

    /** The person's own server says why: a conversation longer than its model can keep in view, or a model that is still loading. */
    static LocalTurnController.Failure serverFailure(int status, String refusal) {
        Object type;
        try { type = Json.object(Json.object(refusal).get("error")).get("type"); } catch (RuntimeException unreadable) { type = null; }
        return status == 400 && "context_full".equals(type) ? LocalTurnController.Failure.CONTEXT_FULL
                : status == 503 && "model_loading".equals(type) ? LocalTurnController.Failure.MODEL_LOADING : statusFailure(status);
    }

    private static String refusal(HttpURLConnection connection) {
        try (InputStream in = connection.getErrorStream()) {
            if (in == null) return "";
            byte[] part = new byte[4_096];
            int size = 0;
            for (int n; size < part.length && (n = in.read(part, size, part.length - size)) > 0; ) size += n;
            return new String(part, 0, size, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unreadable) { return ""; }
    }

    static boolean eventStream(String type, String encoding) {
        if (encoding != null && !"identity".equalsIgnoreCase(encoding.trim())) return false;
        if (type == null) return false;
        String[] parts = type.split(";", -1);
        if (!"text/event-stream".equalsIgnoreCase(parts[0].trim())) return false;
        return parts.length == 1 || (parts.length == 2
                && ("charset=utf-8".equalsIgnoreCase(parts[1].trim())
                || "charset=\"utf-8\"".equalsIgnoreCase(parts[1].trim())));
    }

    static LocalTurnController.Failure statusFailure(int status) {
        switch (status) {
            case 401: case 403: return LocalTurnController.Failure.AUTHORIZATION_REJECTED;
            case 402: return LocalTurnController.Failure.CREDITS_REQUIRED;
            case 404: return LocalTurnController.Failure.NO_ELIGIBLE_MODEL;
            case 429: return LocalTurnController.Failure.GATEWAY_RATE_LIMITED;
            case 502: case 503: case 504: return LocalTurnController.Failure.GATEWAY_UNAVAILABLE;
            default: return LocalTurnController.Failure.TRANSPORT;
        }
    }
}
