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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Debug-only source; not instantiated by the app. One explicit, operator-owned loopback session. */
final class LocalQualificationHttpSource implements LocalGatewayTurnCall.StreamSource {
    private final int port;
    private final String token;
    // Must dispatch off the calling thread, independently of the stream reader.
    private final Executor stopWorker;
    private final AtomicBoolean used = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();

    LocalQualificationHttpSource(int port, String token, Executor stopWorker) {
        this.port = port;
        this.token = token;
        this.stopWorker = Objects.requireNonNull(stopWorker);
    }

    @Override public Reader open(String prompt) throws IOException {
        if (!used.compareAndSet(false, true) || stopped.get()) throw new IOException("Session unavailable");
        LocalQualificationRequest request = LocalQualificationRequest.create(port, token, prompt);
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
            requireRunning();
            try (OutputStream out = connection.getOutputStream()) {
                requireRunning();
                out.write(body);
            }
            requireRunning();
            String type;
            if (connection.getResponseCode() != 200
                    || (type = connection.getHeaderField("Content-Type")) == null
                    || !"text/event-stream".equalsIgnoreCase(type.trim())
                    || connection.getHeaderField("Content-Encoding") != null) {
                throw new IOException("Unexpected qualification response");
            }
            requireRunning();
            return new FilterReader(new InputStreamReader(connection.getInputStream(),
                    StandardCharsets.UTF_8.newDecoder())) {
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
            HttpURLConnection connection = active.get();
            if (connection != null) stopWorker.execute(() -> release(connection));
        }
    }

    private void requireRunning() throws IOException {
        if (stopped.get()) throw new IOException("Qualification request stopped");
    }

    private void release(HttpURLConnection connection) {
        if (active.compareAndSet(connection, null)) connection.disconnect();
    }
}
