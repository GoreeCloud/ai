package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Volatile, bounded, completed text exchanges only. Never implicitly transmitted. */
final class OpenRouterHistory {
    static final int MAX_EXCHANGES = 64;
    static final int MAX_CONTEXT_BYTES = 65_536;
    // Automatic sends resend only recent exchanges, which bounds the cost of long chats.
    static final int AUTOMATIC_CONTEXT_BYTES = 32_768;

    static final class Exchange {
        final long id;
        final String prompt, reply;
        private Exchange(long id, String prompt, String reply) {
            this.id = id; this.prompt = prompt; this.reply = reply;
        }
    }

    private final List<Exchange> exchanges;
    private final int bytes;

    private OpenRouterHistory(List<Exchange> exchanges, int bytes) {
        this.exchanges = Collections.unmodifiableList(exchanges);
        this.bytes = bytes;
    }

    static OpenRouterHistory empty() {
        return new OpenRouterHistory(Collections.emptyList(), 0);
    }

    List<Exchange> exchanges() { return exchanges; }

    OpenRouterHistory append(LocalTurnController.Snapshot turn) {
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        if (!exchanges.isEmpty() && turn.id <= exchanges.get(exchanges.size() - 1).id)
            throw new IllegalArgumentException("Duplicate or out-of-order exchange");
        if (exchanges.size() == MAX_EXCHANGES)
            throw new IllegalArgumentException("Conversation history limit reached");
        WorkspaceRules.text(turn.prompt, OpenRouterRequest.MAX_PROMPT_BYTES, true);
        WorkspaceRules.text(turn.reply, MAX_CONTEXT_BYTES, true);
        int combined = bytes + size(turn.prompt) + size(turn.reply);
        if (combined > MAX_CONTEXT_BYTES)
            throw new IllegalArgumentException("Conversation context limit reached");
        List<Exchange> next = new ArrayList<>(exchanges);
        next.add(new Exchange(turn.id, turn.prompt, turn.reply));
        return new OpenRouterHistory(next, combined);
    }

    // Live session IDs restart after process loss; archive order is independent of them.
    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn) {
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        long next = exchanges.isEmpty() ? 1 : exchanges.get(exchanges.size() - 1).id + 1;
        return append(new LocalTurnController.Snapshot(next, turn.phase, turn.prompt, turn.reply, null));
    }

    /** Keeps the newest exchanges when a chat reaches its limits. The caller must say so on screen. */
    OpenRouterHistory appendRolling(LocalTurnController.Snapshot turn) {
        OpenRouterHistory kept = this;
        while (true) {
            try { return kept.appendNext(turn); }
            catch (IllegalArgumentException full) {
                if (kept.exchanges.isEmpty()) throw full;
                kept = kept.withoutOldest();
            }
        }
    }

    /** The newest complete exchanges that fit the automatic context limit with this prompt. */
    OpenRouterHistory recentFor(String prompt) {
        OpenRouterHistory kept = this;
        while (!kept.exchanges.isEmpty() && kept.bytes + size(prompt) > AUTOMATIC_CONTEXT_BYTES)
            kept = kept.withoutOldest();
        return kept;
    }

    private OpenRouterHistory withoutOldest() {
        Exchange oldest = exchanges.get(0);
        return new OpenRouterHistory(new ArrayList<>(exchanges.subList(1, exchanges.size())),
                bytes - size(oldest.prompt) - size(oldest.reply));
    }

    static int size(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }

    void checkNextPrompt(String prompt) {
        if (size(prompt) > MAX_CONTEXT_BYTES - bytes)
            throw new IllegalArgumentException("Reviewed context is too large");
    }
}
