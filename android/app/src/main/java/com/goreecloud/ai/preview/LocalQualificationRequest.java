package com.goreecloud.ai.preview;

import java.net.URI;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Request for the operator-started, IPv4 loopback qualification gateway. */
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
        return createWithSelectedHistory(port, token, prompt);
    }

    /** Prior turns are supplied explicitly in display order; never reads conversation storage. */
    static LocalQualificationRequest createWithSelectedHistory(int port, String token, String prompt,
            LocalTurnController.Snapshot... selected) {
        if (port < 1 || port > 65_535) throw new IllegalArgumentException("Invalid loopback port");
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Invalid qualification credential");
        if (selected == null || selected.length > 2)
            throw new IllegalArgumentException("Select at most two completed turns");
        StringBuilder json = new StringBuilder("{\"model\":\"qualification-qwen\",\"messages\":[");
        int contentBytes = 0;
        for (LocalTurnController.Snapshot turn : selected.clone()) {
            if (turn == null || turn.phase != LocalTurnController.Phase.COMPLETE || turn.failure != null)
                throw new IllegalArgumentException("Only completed turns may be included");
            contentBytes += appendMessage(json, "user", turn.prompt);
            json.append(',');
            contentBytes += appendMessage(json, "assistant", turn.reply);
            json.append(',');
        }
        contentBytes += appendMessage(json, "user", prompt);
        if (contentBytes > 1024) throw new IllegalArgumentException("Qualification context exceeds byte limit");
        byte[] body = json.append("],\"stream\":true}").toString().getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_BODY_BYTES) throw new IllegalArgumentException("Qualification request exceeds byte limit");
        return new LocalQualificationRequest(port, token, body);
    }

    /** Validate with the same bounded encoder used by the request, without opening a connection. */
    static String promptIssue(String prompt) {
        String limit = "Shorten the prompt to " + MAX_PROMPT_BYTES + " UTF-8 bytes.";
        if (prompt != null && prompt.length() > MAX_PROMPT_BYTES) return limit;
        try {
            appendMessage(new StringBuilder(), "user", prompt);
            return null;
        } catch (IllegalArgumentException invalid) {
            if ("Qualification prompt exceeds byte limit".equals(invalid.getMessage())) return limit;
            return "Enter a prompt without unsupported characters.";
        }
    }

    private static int appendMessage(StringBuilder json, String role, String prompt) {
        if (prompt == null || prompt.length() > MAX_PROMPT_BYTES)
            throw new IllegalArgumentException("Invalid qualification prompt");
        boolean nonblank = false;
        json.append("{\"role\":\"").append(role).append("\",\"content\":\"");
        for (int i = 0; i < prompt.length(); i++) {
            char c = prompt.charAt(i);
            if (!(Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085')) nonblank = true;
            switch (c) {
                case '\n': json.append("\\n"); break;
                case '\t': json.append("\\t"); break;
                case '"': json.append("\\\""); break;
                case '\\': json.append("\\\\"); break;
                default:
                    if (c < 32 || c == 127)
                        throw new IllegalArgumentException("Unsupported qualification prompt character");
                    json.append(c);
            }
        }
        if (!nonblank) throw new IllegalArgumentException("A qualification prompt is required");
        int bytes;
        try {
            bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(prompt)).remaining();
        } catch (CharacterCodingException ignored) {
            throw new IllegalArgumentException("Invalid qualification prompt encoding");
        }
        if (bytes > MAX_PROMPT_BYTES)
            throw new IllegalArgumentException("Qualification prompt exceeds byte limit");
        json.append("\"}");
        return bytes;
    }

    String authorization() { return authorization; }
    byte[] body() { return body.clone(); }
}
