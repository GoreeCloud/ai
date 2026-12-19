package com.goreecloud.ai.preview;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LocalQualificationHttpSourceTest {
    private static final String TOKEN = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Test public void readsOnlySuccessfulEventStream() throws Exception {
        probe(200, "text/event-stream", false);
        probe(200, "text/event-stream", false, true);
        probe(200, "application/json", false);
        probe(307, "text/event-stream", true);
    }

    @Test public void turnDistinguishesGatewayRefusalsWithoutReadingErrorText() throws Exception {
        rejectedTurn(400, LocalTurnController.Failure.GATEWAY_REQUEST_REJECTED);
        rejectedTurn(413, LocalTurnController.Failure.GATEWAY_REQUEST_REJECTED);
        rejectedTurn(401, LocalTurnController.Failure.AUTHORIZATION_REJECTED);
        rejectedTurn(403, LocalTurnController.Failure.AUTHORIZATION_REJECTED);
        rejectedTurn(409, LocalTurnController.Failure.GATEWAY_SESSION_STOPPED);
        rejectedTurn(410, LocalTurnController.Failure.GATEWAY_SESSION_EXPIRED);
        rejectedTurn(429, LocalTurnController.Failure.GATEWAY_RATE_LIMITED);
        rejectedTurn(502, LocalTurnController.Failure.GATEWAY_GENERATION_FAILED);
        rejectedTurn(503, LocalTurnController.Failure.GATEWAY_UNAVAILABLE);
        rejectedTurn(500, LocalTurnController.Failure.TRANSPORT);
    }

    private static void rejectedTurn(int status, LocalTurnController.Failure expected) throws Exception {
        probe(status, "text/event-stream", false, false, false, expected);
    }

    @Test public void stopBeforeOpenRemainsSticky() throws Exception {
        ExecutorService stop = Executors.newSingleThreadExecutor();
        try {
            LocalQualificationHttpSource source = new LocalQualificationHttpSource(1, TOKEN, stop);
            source.requestStop();
            try {
                source.open("fixture");
                fail("Cancelled source must not open");
            } catch (IOException expected) {
                assertEquals("Session unavailable", expected.getMessage());
            }
        } finally {
            stop.shutdownNow();
        }
    }

    @Test public void streamCannotDeliverDataAfterItsResponseWindow() throws Exception {
        probe(200, "text/event-stream", false, false, true);
    }

    private static void probe(int status, String type, boolean redirect) throws Exception {
        probe(status, type, redirect, false);
    }

    private static void probe(int status, String type, boolean redirect, boolean selected) throws Exception {
        probe(status, type, redirect, selected, false);
    }

    private static void probe(int status, String type, boolean redirect, boolean selected, boolean expire) throws Exception {
        probe(status, type, redirect, selected, expire, null);
    }

    private static void probe(int status, String type, boolean redirect, boolean selected, boolean expire,
            LocalTurnController.Failure expectedFailure) throws Exception {
        java.util.concurrent.atomic.AtomicLong monotonic = new java.util.concurrent.atomic.AtomicLong();
        ExecutorService server = Executors.newSingleThreadExecutor();
        ExecutorService stop = Executors.newSingleThreadExecutor();
        String body = expectedFailure == null ? "data: [DONE]\n\n" : "Synthetic gateway error body";
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(3_000);
            Future<?> observed = server.submit(() -> {
                try (Socket socket = listener.accept()) {
                    socket.setSoTimeout(3_000);
                    BufferedReader input = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.UTF_8));
                    assertEquals("POST /v1/chat/completions HTTP/1.1", input.readLine());
                    int length = 0;
                    boolean bearer = false;
                    String header;
                    while ((header = input.readLine()) != null && !header.isEmpty()) {
                        String lower = header.toLowerCase(java.util.Locale.ROOT);
                        if (lower.startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
                        if (lower.startsWith("authorization:")) bearer = ("Bearer " + TOKEN).equals(header.substring(14).trim());
                    }
                    assertTrue(bearer);
                    assertTrue(length > 0 && length < 2048);
                    StringBuilder request = new StringBuilder();
                    for (int i = 0; i < length; i++) request.append((char) input.read());
                    assertTrue(request.toString().contains("\"content\":\"fixture\""));
                    assertEquals(selected, request.toString().contains("\"content\":\"selected prior\""));
                    assertEquals(selected, request.toString().contains("\"content\":\"selected reply\""));
                    String response = "HTTP/1.1 " + status + " Fixture\r\nContent-Type: " + type
                            + "\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n"
                            + (redirect ? "Location: http://127.0.0.1:" + listener.getLocalPort()
                                    + "/unexpected\r\n" : "") + "\r\n" + body;
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            if (expectedFailure == null) {
                LocalQualificationHttpSource source;
                if (selected) {
                    LocalTurnController prior = new LocalTurnController();
                    long id = prior.begin("selected prior");
                    prior.append(id, "selected reply");
                    prior.complete(id);
                    source = LocalQualificationHttpSource.prepared("fixture",
                            LocalQualificationRequest.createWithSelectedHistory(
                                    listener.getLocalPort(), TOKEN, "fixture", prior.snapshot()), stop);
                } else {
                    source = new LocalQualificationHttpSource(listener.getLocalPort(), TOKEN, stop, monotonic::get);
                }
                try (Reader result = source.open("fixture")) {
                    assertTrue(status == 200 && type.equals("text/event-stream"));
                    if (expire) {
                        assertEquals((int) 'd', result.read());
                        monotonic.set(TimeUnit.SECONDS.toNanos(30));
                        assertThrows(java.net.SocketTimeoutException.class, result::read);
                        assertThrows(java.net.SocketTimeoutException.class, () -> result.read(new char[10], 0, 10));
                    } else {
                        assertEquals(body, new BufferedReader(result).readLine() + "\n\n");
                    }
                } catch (IOException expected) {
                    assertFalse(status == 200 && type.equals("text/event-stream"));
                    assertEquals("Unexpected qualification response", expected.getMessage());
                }
            } else {
                ExecutorService reader = Executors.newSingleThreadExecutor();
                try {
                    LocalTurnSession session = new LocalTurnSession();
                    LocalTurnSession.ProviderCall call = DebugQualificationTurn.prepareCall(
                            listener.getLocalPort(), TOKEN, "fixture", reader, stop);
                    session.start("fixture", call);
                    reader.submit(() -> {}).get(4, TimeUnit.SECONDS);
                    LocalTurnController.Snapshot snapshot = session.snapshot();
                    assertEquals(LocalTurnController.Phase.FAILED, snapshot.phase);
                    assertEquals(expectedFailure, snapshot.failure);
                    assertEquals("", snapshot.reply);
                } finally {
                    reader.shutdownNow();
                }
            }
            observed.get(4, TimeUnit.SECONDS);
            if (redirect || expectedFailure != null) {
                listener.setSoTimeout(100);
                try (Socket unexpected = listener.accept()) {
                    fail("Unexpected second connection: " + unexpected.getPort());
                } catch (java.net.SocketTimeoutException expected) {
                    // Refusals and redirects must not trigger a second request.
                }
            }
        } finally {
            server.shutdownNow();
            stop.shutdownNow();
        }
    }
}
