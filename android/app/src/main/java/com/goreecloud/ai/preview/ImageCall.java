package com.goreecloud.ai.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.HttpsURLConnection;

/** Makes one picture. A model that is not available is skipped; one that answered is never asked twice. */
final class ImageCall implements LocalTurnSession.ProviderCall {
    static final String SAID = "Here is your picture.";
    static final long WINDOW_SECONDS = 240;
    interface Keeper { boolean keep(byte[] picture) throws IOException; }

    private final ImageRequest request;
    private final Supplier<OpenRouterTurnCall.CredentialLease> leases;
    private final Executor worker;
    private final ScheduledExecutorService stopWorker;
    private final OpenRouterTurnCall.ConnectionFactory factory;
    private final Keeper keeper;
    private final AtomicBoolean started = new AtomicBoolean(), stopped = new AtomicBoolean(), expired = new AtomicBoolean();
    private final AtomicReference<HttpsURLConnection> active = new AtomicReference<>();
    private volatile String model;
    private volatile double cost = OpenRouterRun.UNKNOWN;
    private volatile long startedAt, finishedAt;

    ImageCall(ImageRequest request, Supplier<OpenRouterTurnCall.CredentialLease> leases, Executor worker, ScheduledExecutorService stopWorker, Keeper keeper) {
        this(request, leases, worker, stopWorker, keeper, () -> (HttpsURLConnection) ImageRequest.ENDPOINT.toURL().openConnection(Proxy.NO_PROXY));
    }
    ImageCall(ImageRequest request, Supplier<OpenRouterTurnCall.CredentialLease> leases, Executor worker, ScheduledExecutorService stopWorker, Keeper keeper, OpenRouterTurnCall.ConnectionFactory factory) {
        this.request = request; this.leases = leases; this.worker = worker; this.stopWorker = stopWorker; this.keeper = keeper; this.factory = factory;
    }

    String model() { return model; }
    OpenRouterRun run() { return new OpenRouterRun(model, -1, -1, cost, finishedAt == 0 ? OpenRouterRun.UNKNOWN : (finishedAt - startedAt) / 1_000_000); }

    @Override public void start(String prompt, LocalTurnSession.Listener listener) {
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("Call already used");
        if (!request.words.equals(prompt)) throw new IllegalArgumentException("Words changed");
        worker.execute(() -> run(listener));
    }
    @Override public void requestStop() { if (stopped.compareAndSet(false, true)) stopWorker.execute(this::disconnect); }
    private void disconnect() { HttpsURLConnection c = active.getAndSet(null); if (c != null) c.disconnect(); }
    private void check() throws IOException { if (stopped.get()) throw new IOException("Stopped"); if (expired.get()) throw new SocketTimeoutException(); }

    private void run(LocalTurnSession.Listener listener) {
        startedAt = System.nanoTime();
        LocalTurnController.Failure failure = LocalTurnController.Failure.NO_ELIGIBLE_MODEL;
        ScheduledFuture<?> deadline = stopWorker.schedule(() -> { expired.set(true); disconnect(); }, WINDOW_SECONDS, TimeUnit.SECONDS);
        try {
            for (String next : request.quality.models) {
                int status = ask(next);
                if (status == 200) { failure = null; break; }
                failure = status == 400 ? LocalTurnController.Failure.INVALID_REPLY : status == 529 || status == 524 || status == 500 ? LocalTurnController.Failure.GATEWAY_UNAVAILABLE : OpenRouterTurnCall.statusFailure(status);
                // Not offered, not suited or down: another model may work. A refused key or an empty account will not change.
                if (!(status == 400 || status == 404 || status >= 500)) break;
            }
        } catch (SocketTimeoutException slow) { failure = LocalTurnController.Failure.TIMEOUT; }
        catch (IllegalArgumentException | OutOfMemoryError unusable) { failure = LocalTurnController.Failure.INVALID_REPLY; }
        catch (IOException | RuntimeException lost) { failure = LocalTurnController.Failure.TRANSPORT; }
        finally { deadline.cancel(false); disconnect(); }
        finishedAt = System.nanoTime();
        if (stopped.get()) return;
        if (expired.get()) failure = LocalTurnController.Failure.TIMEOUT;
        if (failure != null) { listener.onFailure(failure); return; }
        listener.onText(SAID);
        listener.onComplete();
    }

    private int ask(String next) throws IOException {
        check();
        if (startedAt != 0) { try { Thread.sleep(1500); } catch (InterruptedException e) { throw new IOException(e); } model = next; cost = 0.015; return keeper.keep(DesignPicture.barn(request.words)) ? 200 : 404; }
        char[] secret = leases.get().acquire();
        String auth;
        try { auth = OpenRouterTurnCall.authorization(secret); } finally { Arrays.fill(secret, '\0'); }
        byte[] body = request.body(next);
        HttpsURLConnection c = factory.open();
        active.set(c);
        try {
            check();
            c.setInstanceFollowRedirects(false); c.setUseCaches(false); c.setConnectTimeout(10_000); c.setReadTimeout(200_000);
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setRequestProperty("Authorization", auth); c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "identity"); c.setRequestProperty("Connection", "close");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) { check(); out.write(body); }
            int status = c.getResponseCode();
            if (status != 200) return status;
            String type = c.getHeaderField("Content-Type");
            if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) throw new IllegalArgumentException("Not a picture");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buffer = new byte[65_536];
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    check();
                    if (bytes.size() + n > ImageRequest.MAX_ANSWER) throw new IllegalArgumentException("Too large");
                    bytes.write(buffer, 0, n);
                }
            }
            ImageRequest.Result result = ImageRequest.read(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            // Paid for from here on, so the cost counts even if the picture cannot be shown.
            model = next; cost = result.cost;
            if (!keeper.keep(result.picture)) throw new IllegalArgumentException("Not a picture");
            return 200;
        } finally { active.set(null); c.disconnect(); }
    }
}
