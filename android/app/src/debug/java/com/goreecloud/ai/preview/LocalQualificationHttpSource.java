package com.goreecloud.ai.preview;

import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.net.SocketTimeoutException;

/** Debug-only source; not instantiated by the app. One explicit, operator-owned loopback session. */
final class LocalQualificationHttpSource implements LocalGatewayTurnCall.StreamSource {
    private static final long RESPONSE_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(30);
    private final AtomicReference<Function<String, LocalQualificationRequest>> pending;
    private final LongSupplier monotonicClock;
    // Must dispatch off the calling thread, independently of the stream reader.
    private final Executor stopWorker;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();

    LocalQualificationHttpSource(int port, String token, Executor stopWorker) {
        this(port, token, stopWorker, System::nanoTime);
    }

    LocalQualificationHttpSource(int port, String token, Executor stopWorker, LongSupplier monotonicClock) {
        this(prompt -> LocalQualificationRequest.create(port, token, prompt), stopWorker, monotonicClock);
    }

    private LocalQualificationHttpSource(Function<String, LocalQualificationRequest> factory,
            Executor stopWorker, LongSupplier monotonicClock) {
        pending = new AtomicReference<>(factory);
        this.stopWorker = Objects.requireNonNull(stopWorker);
        this.monotonicClock = Objects.requireNonNull(monotonicClock);
    }

    static LocalQualificationHttpSource prepared(String expectedPrompt,
            LocalQualificationRequest request, Executor stopWorker) {
        Objects.requireNonNull(expectedPrompt);
        Objects.requireNonNull(request);
        return new LocalQualificationHttpSource(prompt -> {
            if (!expectedPrompt.equals(prompt)) throw new IllegalArgumentException("Prepared prompt does not match");
            return request;
        }, stopWorker, System::nanoTime);
    }

    @Override public Reader open(String prompt) throws IOException {
        Function<String, LocalQualificationRequest> factory = pending.getAndSet(null);
        if (factory == null || stopped.get()) throw new IOException("Session unavailable");
        LocalQualificationRequest request = factory.apply(prompt);
        long startedAt = monotonicClock.getAsLong();
        HttpURLConnection connection = (HttpURLConnection) request.endpoint.toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(2_000);
            connection.setReadTimeout(25_000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", request.authorization());
            connection.setRequestProperty("Content-Type", LocalQualificationRequest.CONTENT_TYPE);
            connection.setRequestProperty("Accept", "text/event-stream");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Connection", "close");
            byte[] body = request.body();
            connection.setFixedLengthStreamingMode(body.length);
            active.set(connection);
            requireRunning(startedAt);
            try (OutputStream out = connection.getOutputStream()) {
                requireRunning(startedAt);
                out.write(body);
            }
            requireRunning(startedAt);
            int status = connection.getResponseCode();
            requireRunning(startedAt);
            switch (status) {
                case 400:
                case 413:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_REQUEST_REJECTED);
                case 401:
                case 403:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.AUTHORIZATION_REJECTED);
                case 409:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_SESSION_STOPPED);
                case 410:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_SESSION_EXPIRED);
                case 429:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_RATE_LIMITED);
                case 502:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_GENERATION_FAILED);
                case 503:
                    throw new LocalGatewayTurnCall.OpenRejected(
                            LocalTurnController.Failure.GATEWAY_UNAVAILABLE);
                default:
                    break;
            }
            String type;
            if (status != 200
                    || (type = connection.getHeaderField("Content-Type")) == null
                    || !"text/event-stream".equalsIgnoreCase(type.trim())
                    || connection.getHeaderField("Content-Encoding") != null) {
                throw new IOException("Unexpected qualification response");
            }
            requireRunning(startedAt);
            return new FilterReader(new InputStreamReader(connection.getInputStream(),
                    StandardCharsets.UTF_8.newDecoder())) {
                @Override public int read() throws IOException {
                    requireRunning(startedAt);
                    int value = super.read();
                    requireRunning(startedAt);
                    return value;
                }

                @Override public int read(char[] buffer, int offset, int length) throws IOException {
                    requireRunning(startedAt);
                    int count = super.read(buffer, offset, length);
                    requireRunning(startedAt);
                    return count;
                }

                @Override public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        release(connection);
                    }
                }
            };
        } catch (IOException | RuntimeException failure) {
            release(connection);
            throw failure;
        }
    }

    @Override public void requestStop() {
        if (stopped.compareAndSet(false, true)) {
            pending.set(null);
            HttpURLConnection connection = active.get();
            if (connection != null) stopWorker.execute(() -> release(connection));
        }
    }

    private void requireRunning(long startedAt) throws IOException {
        if (stopped.get()) throw new IOException("Qualification request stopped");
        // Checked around I/O; the platform inactivity timeout still governs blocked calls.
        if (monotonicClock.getAsLong() - startedAt >= RESPONSE_WINDOW_NANOS)
            throw new SocketTimeoutException("Qualification response window expired");
    }

    private void release(HttpURLConnection connection) {
        if (active.compareAndSet(connection, null)) connection.disconnect();
    }
}
