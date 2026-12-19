package com.goreecloud.ai.preview;

import android.security.NetworkSecurityPolicy;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual Android HTTP/SSE transport with a synthetic, numeric-loopback fixture only. */
public final class LocalQualificationRuntimeTest {
    private static final String TOKEN = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String PROMPT = "Disposable fixture prompt";
    private static final String SSE =
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Fixture \"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"reply\"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
            + "data: [DONE]\n\n";

    @Test public void executesAuthorizedLoopbackTurnWithoutStorage() throws Exception {
        var inst = InstrumentationRegistry.getInstrumentation();
        var context = inst.getTargetContext();
        assertEquals("com.goreecloud.ai.preview.qualification", context.getPackageName());
        assertEquals("fresh-hosted-loopback",
                InstrumentationRegistry.getArguments().getString("gcLocalQualification"));
        var policy = NetworkSecurityPolicy.getInstance();
        assertTrue(policy.isCleartextTrafficPermitted("127.0.0.1"));
        assertFalse(policy.isCleartextTrafficPermitted("example.invalid"));
        assertEquals(0, context.databaseList().length);

        ExecutorService server = Executors.newSingleThreadExecutor();
        ExecutorService reader = Executors.newSingleThreadExecutor();
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(4_000);
            Future<Void> result = server.submit(() -> {
                try (Socket socket = listener.accept()) {
                    socket.setSoTimeout(4_000);
                    assertTrue(socket.getInetAddress().isLoopbackAddress());
                    var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    assertEquals("POST /v1/chat/completions HTTP/1.1", in.readLine());
                    boolean bearer = false;
                    int bytes = -1;
                    boolean ended = false;
                    for (int i = 0; i < 40; i++) {
                        String header = in.readLine();
                        assertNotNull(header);
                        if (header.isEmpty()) { ended = true; break; }
                        String lower = header.toLowerCase(Locale.ROOT);
                        if (lower.startsWith("authorization:")) bearer = ("Bearer " + TOKEN).equals(header.substring(14).trim());
                        if (lower.startsWith("content-length:")) bytes = Integer.parseInt(header.substring(15).trim());
                    }
                    assertTrue(ended && bearer && bytes > 0 && bytes < 1024);
                    var body = new StringBuilder();
                    for (int i = 0; i < bytes; i++) {
                        int c = in.read();
                        assertTrue(c >= 0 && c < 128);
                        body.append((char)c);
                    }
                    assertTrue(body.toString().contains("\"content\":\"" + PROMPT + "\""));
                    String reply = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: "
                            + SSE.length() + "\r\nConnection: close\r\n\r\n" + SSE;
                    socket.getOutputStream().write(reply.getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            try (DebugQualificationTurn turn = DebugQualificationTurn.begin(
                    listener.getLocalPort(), TOKEN, PROMPT, reader, stopper)) {
                result.get(7, TimeUnit.SECONDS);
                reader.submit(() -> {}).get(7, TimeUnit.SECONDS);
                var snap = turn.snapshot();
                assertEquals(LocalTurnController.Phase.COMPLETE, snap.phase);
                assertEquals("Fixture reply", snap.reply);
                assertEquals(0, context.databaseList().length);
            }
        } finally {
            server.shutdownNow();
            reader.shutdownNow();
            stopper.shutdownNow();
        }
    }
}
