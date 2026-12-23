package com.goreecloud.ai.preview;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/** One explicitly approved text-only request, optionally including reviewed completed turns. */
final class OpenRouterRequest {
    static final URI ENDPOINT = URI.create("https://openrouter.ai/api/v1/chat/completions");
    static final int MAX_PROMPT_BYTES = 16_384;
    static final int MAX_OUTPUT_TOKENS = 4_096;
    static final int MAX_INSTRUCTION_BYTES = 16_384;
    static final String AUTOMATIC_MODEL = "openrouter/auto";
    // Hard ceilings in US dollars per million tokens. OpenRouter refuses rather than exceed them.
    static final int MAX_INPUT_PRICE = 3, MAX_OUTPUT_PRICE = 15;
    final String model;
    final String provider;
    final int maxTokens;
    final OpenRouterHistory history;
    // Exactly what the person wrote in the project, or empty. Shown to them before use.
    final String instructions;
    private final String prompt;
    private final byte[] body;

    private OpenRouterRequest(String model, String provider, int maxTokens, String prompt, byte[] body,
            OpenRouterHistory history, String instructions) {
        this.instructions = instructions;
        this.model = model;
        this.provider = provider;
        this.maxTokens = maxTokens;
        this.prompt = prompt;
        this.body = body;
        this.history = history;
    }

    static OpenRouterRequest approved(String model, String provider, int maxTokens,
            String prompt, boolean approvedExternalTransfer) {
        return approvedWithHistory(model, provider, maxTokens, prompt, OpenRouterHistory.empty(), approvedExternalTransfer);
    }

    static OpenRouterRequest approvedWithHistory(String model, String provider, int maxTokens,
            String prompt, OpenRouterHistory history, boolean approvedExternalTransfer) {
        return approvedWithHistory(model, provider, maxTokens, prompt, history, "", approvedExternalTransfer);
    }

    static OpenRouterRequest approvedWithHistory(String model, String provider, int maxTokens,
            String prompt, OpenRouterHistory history, String instructions, boolean approvedExternalTransfer) {
        if (history == null) throw new IllegalArgumentException("Missing reviewed history");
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
        checkPrompt(prompt, history);
        String system = checkedInstructions(instructions);
        String body = messages(model, system, prompt, history, maxTokens)
                + ",\"provider\":{\"only\":[" + quote(provider)
                + "],\"allow_fallbacks\":false,\"data_collection\":\"deny\",\"zdr\":true,\"require_parameters\":true}}";
        return new OpenRouterRequest(model, provider, maxTokens, prompt,
                body.getBytes(StandardCharsets.UTF_8), history, system);
    }

    /** The user approved automatic routing once, when saving the key. Limits and privacy stay fixed. */
    static OpenRouterRequest automatic(String prompt, OpenRouterHistory history, boolean approvedAutomaticRouting) {
        return automatic(prompt, history, "", approvedAutomaticRouting);
    }

    static OpenRouterRequest automatic(String prompt, OpenRouterHistory history, String instructions,
            boolean approvedAutomaticRouting) {
        if (history == null) throw new IllegalArgumentException("Missing conversation history");
        if (!approvedAutomaticRouting)
            throw new IllegalArgumentException("Approve automatic routing before sending");
        checkPrompt(prompt, history);
        String system = checkedInstructions(instructions);
        String body = messages(AUTOMATIC_MODEL, system, prompt, history, MAX_OUTPUT_TOKENS)
                + ",\"plugins\":[{\"id\":\"auto-router\",\"cost_tier\":\"low\"}]"
                + ",\"provider\":{\"data_collection\":\"deny\",\"zdr\":true,\"max_price\":{\"prompt\":" + MAX_INPUT_PRICE
                + ",\"completion\":" + MAX_OUTPUT_PRICE + "}}}";
        return new OpenRouterRequest(AUTOMATIC_MODEL, "automatic", MAX_OUTPUT_TOKENS, prompt,
                body.getBytes(StandardCharsets.UTF_8), history, system);
    }

    boolean isAutomatic() { return AUTOMATIC_MODEL.equals(model); }

    private static void checkPrompt(String prompt, OpenRouterHistory history) {
        WorkspaceRules.text(prompt, MAX_PROMPT_BYTES, true);
        if (prompt.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw new IllegalArgumentException("Enter a nonblank prompt");
        history.checkNextPrompt(prompt);
    }

    /** Blank means none. Anything else is sent word for word, or refused, never shortened. */
    private static String checkedInstructions(String value) {
        if (value == null) throw new IllegalArgumentException("Missing instructions");
        if (value.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) return "";
        return WorkspaceRules.text(value, MAX_INSTRUCTION_BYTES, true);
    }

    // Leaves the object open so each caller adds its own reviewed routing fields.
    private static String messages(String model, String instructions, String prompt, OpenRouterHistory history, int maxTokens) {
        StringBuilder body = new StringBuilder();
        body.append("{\"model\":").append(quote(model)).append(",\"messages\":[");
        if (!instructions.isEmpty())
            body.append("{\"role\":\"system\",\"content\":").append(quote(instructions)).append("},");
        for (OpenRouterHistory.Exchange exchange : history.exchanges()) {
            body.append("{\"role\":\"user\",\"content\":").append(quote(exchange.prompt))
                    .append("},{\"role\":\"assistant\",\"content\":").append(quote(exchange.reply)).append("},");
        }
        return body.append("{\"role\":\"user\",\"content\":").append(quote(prompt))
                .append("}],\"stream\":true,\"max_tokens\":").append(maxTokens).toString();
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
