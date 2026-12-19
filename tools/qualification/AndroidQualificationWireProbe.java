package com.goreecloud.ai.preview;

import java.net.HttpURLConnection;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Host JVM probe for the exact request encoder, not the Android runtime or SSE parser. */
final class AndroidQualificationWireProbe {
    private static final String PROMPT = "A café says \"hello\".\nNext line.";
    private static final String EARLIER = "Previous café";
    private static final String REPLY = "Previously delivered reply";

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected ephemeral port and mode");
        int port = Integer.parseInt(args[0]);
        byte[] secret = System.in.readNBytes(44);
        if (secret.length != 43) throw new IllegalArgumentException("Expected an ephemeral session credential");
        String token = new String(secret, StandardCharsets.US_ASCII);
        Arrays.fill(secret, (byte) 0);
        switch (args[1]) {
            case "single" -> exchange(LocalQualificationRequest.create(port, token, PROMPT));
            case "selected" -> exchange(LocalQualificationRequest.createWithSelectedHistory(port, token, PROMPT,
                    new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, EARLIER, REPLY, null)));
            default -> throw new IllegalArgumentException("Unknown qualification mode");
        }
    }

    private static void exchange(LocalQualificationRequest request) throws Exception {
        var connection = (HttpURLConnection) request.endpoint.toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(3_000);
            connection.setReadTimeout(5_000);
            connection.setRequestProperty("Authorization", request.authorization());
            connection.setRequestProperty("Content-Type", LocalQualificationRequest.CONTENT_TYPE);
            connection.setDoOutput(true);
            byte[] body = request.body();
            connection.setFixedLengthStreamingMode(body.length);
            try (var output = connection.getOutputStream()) { output.write(body); }
            int status = connection.getResponseCode();
            System.out.println(status);
            if (status != 200) return;
            if (!"text/event-stream".equals(connection.getContentType()))
                throw new IllegalStateException("Expected qualification SSE content type");
            try (var stream = connection.getInputStream()) {
                byte[] wire = stream.readNBytes(16_385);
                if (wire.length > 16_384) throw new IllegalStateException("Qualification frame bound exceeded");
                System.out.write(wire);
            }
        } finally {
            connection.disconnect();
        }
    }
}
