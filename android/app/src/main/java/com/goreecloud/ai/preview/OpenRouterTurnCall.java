package com.goreecloud.ai.preview;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/** Unwired connected-client candidate. One reviewed prompt and one credential lease, no retry. */
final class OpenRouterTurnCall implements LocalTurnSession.ProviderCall {
    interface CredentialLease {
        // Must return a caller-owned disposable copy for the exact approved workspace.
        char[] acquire();
    }
    interface ConnectionFactory {
        HttpsURLConnection open() throws IOException;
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
    private final AtomicReference<HttpsURLConnection> active = new AtomicReference<>();
    private volatile String answeredModel;
    private volatile OpenRouterRun usage;
    private volatile long startedAt, finishedAt;

    /** Provider-reported metadata for display only; null until a valid reply frame arrives. */
    String answeredModel() { return answeredModel; }

    /** Provider-reported usage with locally measured time, for a finished reply. */
    OpenRouterRun run() {
        OpenRouterRun reported = usage;
        long millis = finishedAt == 0 ? OpenRouterRun.UNKNOWN : (finishedAt - startedAt) / 1_000_000;
        return reported == null ? new OpenRouterRun(answeredModel, -1, -1, -1, millis)
                : new OpenRouterRun(answeredModel, reported.inputTokens, reported.outputTokens, reported.cost, millis);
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

    @Override public void start(String prompt, LocalTurnSession.Listener listener) {
        Objects.requireNonNull(listener);
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("Call already used");
        request.requirePrompt(prompt);
        worker.execute(() -> run(listener));
    }

    @Override public void requestStop() {
        if (stopped.compareAndSet(false, true)) stopWorker.execute(this::disconnect);
    }

    private void disconnect() {
        HttpsURLConnection connection = active.getAndSet(null);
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

    private void run(LocalTurnSession.Listener listener) {
        if (cancelled()) return;
        startedAt = System.nanoTime();
        ScheduledFuture<?> deadline = null;
        char[] secret = null;
        LocalTurnController.Failure failure = null;
        try {
            deadline = stopWorker.schedule(() -> {
                expired.set(true);
                disconnect();
            }, request.maxTokens > OpenRouterRequest.MAX_OUTPUT_TOKENS ? LONG_WINDOW_SECONDS : WINDOW_SECONDS, TimeUnit.SECONDS);
            ensureActive();
            secret = credential.acquire();
            String auth = authorization(secret);
            Arrays.fill(secret, '\0'); secret = null;
            ensureActive();
            HttpsURLConnection connection = factory.open();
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
                failure = statusFailure(status);
            } else if (!eventStream(connection.getHeaderField("Content-Type"),
                    connection.getHeaderField("Content-Encoding"))) {
                failure = LocalTurnController.Failure.INVALID_REPLY;
            } else {
                try (Reader response = new InputStreamReader(connection.getInputStream(),
                        StandardCharsets.UTF_8.newDecoder())) {
                    LocalGatewayReply.Result result = OpenRouterReply.read(response,
                            request.isAutomatic() ? null : request.model,
                            this::cancelled, text -> {
                                if (cancelled()) return false;
                                listener.onText(text);
                                return !cancelled();
                            }, model -> answeredModel = model, reported -> usage = reported);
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
        finishedAt = System.nanoTime();
        if (stopped.get()) return;
        if (expired.get()) failure = LocalTurnController.Failure.TIMEOUT;
        if (failure == null) listener.onComplete();
        else listener.onFailure(failure);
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
