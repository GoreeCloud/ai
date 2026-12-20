package com.goreecloud.ai.preview;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/** One explicitly approved text-only exchange. No implicit project context or routing. */
final class OpenRouterRequest {
    static final URI ENDPOINT = URI.create("https://openrouter.ai/api/v1/chat/completions");
    static final int MAX_PROMPT_BYTES = 16_384;
    static final int MAX_OUTPUT_TOKENS = 4_096;
    final String model;
    final String provider;
    final int maxTokens;
    private final String prompt;
    private final byte[] body;

    private OpenRouterRequest(String model, String provider, int maxTokens, String prompt, byte[] body) {
        this.model = model;
        this.provider = provider;
        this.maxTokens = maxTokens;
        this.prompt = prompt;
        this.body = body;
    }

    static OpenRouterRequest approved(String model, String provider, int maxTokens,
            String prompt, boolean approvedExternalTransfer) {
        if (!approvedExternalTransfer)
            throw new IllegalArgumentException("Approve this external transfer before sending");
        if (model == null || model.length() > 128
                || !model.matches("[a-z0-9][a-z0-9._-]*/[a-zA-Z0-9][a-zA-Z0-9._-]*")
                || model.startsWith("openrouter/"))
            throw new IllegalArgumentException("Select an explicit model, not an automatic router");
        if (provider == null || provider.length() > 80
                || !provider.matches("[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)?"))
            throw new IllegalArgumentException("Select an explicit provider");
        if (maxTokens < 1 || maxTokens > MAX_OUTPUT_TOKENS)
            throw new IllegalArgumentException("Select a bounded output token limit");
        WorkspaceRules.text(prompt, MAX_PROMPT_BYTES, true);
        if (prompt.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw new IllegalArgumentException("Enter a nonblank prompt");
        StringBuilder body = new StringBuilder();
        body.append("{\"model\":").append(quote(model))
                .append(",\"messages\":[{\"role\":\"user\",\"content\":").append(quote(prompt))
                .append("}],\"stream\":true,\"max_tokens\":").append(maxTokens)
                .append(",\"provider\":{\"only\":[").append(quote(provider))
                .append("],\"allow_fallbacks\":false,\"data_collection\":\"deny\",\"zdr\":true,\"require_parameters\":true}}");
        return new OpenRouterRequest(model, provider, maxTokens, prompt,
                body.toString().getBytes(StandardCharsets.UTF_8));
    }

    void requirePrompt(String value) {
        if (!prompt.equals(value)) throw new IllegalArgumentException("Reviewed prompt changed");
    }
    byte[] body() { return body.clone(); }

    // Only receives validated strings; no unpaired surrogates or disallowed controls.
    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            switch (value.charAt(i)) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\t': out.append("\\t"); break;
                default: out.append(value.charAt(i));
            }
        }
        return out.append('"').toString();
    }
}
