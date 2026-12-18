package com.goreecloud.ai.preview;

import java.net.URI;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Request for the operator-started, single-prompt IPv4 loopback qualification gateway. */
final class LocalQualificationRequest {
    static final String CONTENT_TYPE = "application/json";
    private static final int MAX_PROMPT_BYTES = 512;
    private static final int MAX_BODY_BYTES = 2048;

    final URI endpoint;
    private final String authorization;
    private final byte[] body;

    private LocalQualificationRequest(int port, String token, byte[] body) {
        endpoint = URI.create("http://127.0.0.1:" + port + "/v1/chat/completions");
        authorization = "Bearer " + token;
        this.body = body;
    }

    static LocalQualificationRequest create(int port, String token, String prompt) {
        if (port < 1 || port > 65_535) throw new IllegalArgumentException("Invalid loopback port");
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Invalid qualification credential");
        if (prompt == null || prompt.length() > MAX_PROMPT_BYTES)
            throw new IllegalArgumentException("Invalid qualification prompt");
        boolean nonblank = false;
        StringBuilder quoted = new StringBuilder(prompt.length());
        for (int i = 0; i < prompt.length(); i++) {
            char c = prompt.charAt(i);
            if (!(Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085')) nonblank = true;
            switch (c) {
                case '\n': quoted.append("\\n"); break;
                case '\t': quoted.append("\\t"); break;
                case '"': quoted.append("\\\""); break;
                case '\\': quoted.append("\\\\"); break;
                default:
                    if (c < 32 || c == 127)
                        throw new IllegalArgumentException("Unsupported qualification prompt character");
                    quoted.append(c);
            }
        }
        if (!nonblank) throw new IllegalArgumentException("A qualification prompt is required");
        try {
            if (StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(prompt)).remaining() > MAX_PROMPT_BYTES)
                throw new IllegalArgumentException("Qualification prompt exceeds byte limit");
        } catch (CharacterCodingException ignored) {
            throw new IllegalArgumentException("Invalid qualification prompt encoding");
        }
        byte[] body = ("{\"model\":\"qualification-qwen\",\"messages\":[{\"role\":\"user\",\"content\":\""
                + quoted + "\"}],\"stream\":true}").getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_BODY_BYTES) throw new IllegalArgumentException("Qualification request exceeds byte limit");
        return new LocalQualificationRequest(port, token, body);
    }

    String authorization() { return authorization; }
    byte[] body() { return body.clone(); }
}
