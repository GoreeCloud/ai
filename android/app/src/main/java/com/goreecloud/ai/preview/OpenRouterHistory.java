package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded, completed text exchanges only. Storage may hold more than any request may send. */
final class OpenRouterHistory {
    static final int MAX_EXCHANGES = 512;
    // Largest request, including the next prompt, and largest single reply.
    static final int MAX_CONTEXT_BYTES = 65_536;
    // Largest saved chat. Older messages are kept on the device but not resent.
    static final int MAX_STORED_BYTES = 524_288;
    // Automatic sends resend only recent exchanges, which bounds the cost of long chats.
    static final int AUTOMATIC_CONTEXT_BYTES = 32_768;

    static final class Exchange {
        final long id;
        final String prompt, reply;
        // Null for replies saved before runs were recorded.
        final OpenRouterRun run;
        /** Pictures and files given with the message. What they hold is kept apart from the words. */
        final List<Attachment> given;
        private Exchange(long id, String prompt, String reply, OpenRouterRun run, List<Attachment> given) {
            this.id = id; this.prompt = prompt; this.reply = reply; this.run = run; this.given = given;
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

    OpenRouterHistory append(LocalTurnController.Snapshot turn) { return append(turn, null); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run) { return append(turn, run, Collections.<Attachment>emptyList()); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given) {
        if (given.size() > Attachment.MAX) throw new IllegalArgumentException("Too many attachments");
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        if (!exchanges.isEmpty() && turn.id <= exchanges.get(exchanges.size() - 1).id)
            throw new IllegalArgumentException("Duplicate or out-of-order exchange");
        if (exchanges.size() == MAX_EXCHANGES)
            throw new IllegalArgumentException("Conversation history limit reached");
        WorkspaceRules.text(turn.prompt, OpenRouterRequest.MAX_PROMPT_BYTES, true);
        WorkspaceRules.text(turn.reply, MAX_CONTEXT_BYTES, true);
        int combined = bytes + size(turn.prompt) + size(turn.reply);
        if (combined > MAX_STORED_BYTES)
            throw new IllegalArgumentException("Conversation storage limit reached");
        List<Exchange> next = new ArrayList<>(exchanges);
        next.add(new Exchange(turn.id, turn.prompt, turn.reply, run,
                Collections.unmodifiableList(new ArrayList<>(given))));
        return new OpenRouterHistory(next, combined);
    }

    // Live session IDs restart after process loss; archive order is independent of them.
    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn) { return appendNext(turn, null); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run) { return appendNext(turn, run, Collections.<Attachment>emptyList()); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given) {
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        long next = exchanges.isEmpty() ? 1 : exchanges.get(exchanges.size() - 1).id + 1;
        return append(new LocalTurnController.Snapshot(next, turn.phase, turn.prompt, storable(turn.reply), null), run, given);
    }

    /** Line endings become newlines and other control characters are dropped; visible text is unchanged. */
    static String storable(String reply) {
        String lines = reply.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder kept = new StringBuilder(lines.length());
        for (int i = 0; i < lines.length(); i++) {
            char c = lines.charAt(i);
            if (c == '\n' || c == '\t' || !Character.isISOControl(c)) kept.append(c);
        }
        return kept.toString();
    }

    /** True when another full-size exchange might not fit, so nothing paid for is ever dropped. */
    boolean full() {
        return exchanges.size() >= MAX_EXCHANGES
                || bytes > MAX_STORED_BYTES - OpenRouterRequest.MAX_PROMPT_BYTES - MAX_CONTEXT_BYTES;
    }

    /** The newest complete exchanges that fit the automatic context limit with this prompt. */
    OpenRouterHistory recentFor(String prompt) { return recentFor(prompt, AUTOMATIC_CONTEXT_BYTES); }

    /** A larger limit keeps a long page in view while it is being changed. */
    OpenRouterHistory recentFor(String prompt, int limit) {
        if (limit > MAX_CONTEXT_BYTES) throw new IllegalArgumentException("Context limit too large");
        OpenRouterHistory kept = this;
        while (!kept.exchanges.isEmpty() && kept.bytes + size(prompt) > limit)
            kept = kept.withoutOldest();
        return kept;
    }

    /** For asking again: everything before the newest exchange. */
    OpenRouterHistory withoutLatest() {
        if (exchanges.isEmpty()) return this;
        Exchange latest = exchanges.get(exchanges.size() - 1);
        return new OpenRouterHistory(new ArrayList<>(exchanges.subList(0, exchanges.size() - 1)),
                bytes - size(latest.prompt) - size(latest.reply));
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
