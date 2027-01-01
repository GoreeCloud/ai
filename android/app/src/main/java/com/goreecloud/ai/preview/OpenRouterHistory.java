package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded, completed text exchanges only. Storage may hold more than any request may send. */
final class OpenRouterHistory {
    static final int MAX_EXCHANGES = 512;
    /** The most of a chat that goes along with one message, the message included: about 98,000 tokens. With project files, tools and a long answer it stays within the 128,000 that common models can read. */
    static final int MAX_CONTEXT_BYTES = 393_216;
    /** The largest single reply. */
    static final int MAX_REPLY_BYTES = 65_536;
    // Largest saved chat. Older messages are kept on the device but not resent.
    static final int MAX_STORED_BYTES = 2_097_152;
    /** Room for what tools were sent and gave back with one message. It is kept to look at and never resent. */
    static final int MAX_USED_BYTES = 65_536;
    // Automatic sends resend only recent exchanges, which bounds the cost of long chats.
    static final int AUTOMATIC_CONTEXT_BYTES = 262_144;
    /** Where little should go along, or nobody knows how much a model can read. */
    static final int SHORT_CONTEXT_BYTES = 32_768;

    static final class Exchange {
        final long id;
        final String prompt, reply;
        // Null for replies saved before runs were recorded.
        final OpenRouterRun run;
        /** Pictures and files given with the message. What they hold is kept apart from the words. */
        final List<Attachment> given;
        /** What tools were used for this reply, in order. */
        final List<ToolUse> used;
        /** Pictures made for this reply. A model does not see them again unless they are given to it. */
        final List<Attachment> drawn;
        /** This answer stopped because the next message was added while it was being written. The next answer carries on from it. */
        final boolean cut;
        private Exchange(long id, String prompt, String reply, OpenRouterRun run, List<Attachment> given, List<ToolUse> used, List<Attachment> drawn, boolean cut) {
            this.cut = cut; this.id = id; this.prompt = prompt; this.reply = reply; this.run = run; this.given = given; this.used = used; this.drawn = drawn;
        }
        /** Everything stored beside this exchange. */
        List<Attachment> stored() { List<Attachment> all = new ArrayList<>(given); all.addAll(drawn); return all; }
        private int usedBytes() { int total = 0; for (ToolUse one : used) total += one.size(); return total; }
    }

    private final List<Exchange> exchanges;
    private final int bytes, usedBytes;

    private OpenRouterHistory(List<Exchange> exchanges, int bytes, int usedBytes) {
        this.exchanges = Collections.unmodifiableList(exchanges);
        this.bytes = bytes;
        this.usedBytes = usedBytes;
    }

    static OpenRouterHistory empty() {
        return new OpenRouterHistory(Collections.emptyList(), 0, 0);
    }

    List<Exchange> exchanges() { return exchanges; }

    OpenRouterHistory append(LocalTurnController.Snapshot turn) { return append(turn, null); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run) { return append(turn, run, Collections.<Attachment>emptyList()); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given) { return append(turn, run, given, Collections.<ToolUse>emptyList()); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given, List<ToolUse> uses) { return append(turn, run, given, uses, Collections.<Attachment>emptyList()); }

    OpenRouterHistory append(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given, List<ToolUse> uses, List<Attachment> drawn) {
        if (drawn.size() > Attachment.MAX) throw new IllegalArgumentException("Too many pictures");
        for (Attachment one : drawn) if (!one.isPicture()) throw new IllegalArgumentException("Not a picture");
        List<ToolUse> used = Collections.unmodifiableList(ToolUse.fit(uses, MAX_USED_BYTES));
        if (given.size() > Attachment.MAX) throw new IllegalArgumentException("Too many attachments");
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        if (!exchanges.isEmpty() && turn.id <= exchanges.get(exchanges.size() - 1).id)
            throw new IllegalArgumentException("Duplicate or out-of-order exchange");
        if (exchanges.size() == MAX_EXCHANGES)
            throw new IllegalArgumentException("Conversation history limit reached");
        WorkspaceRules.text(turn.prompt, OpenRouterRequest.MAX_PROMPT_BYTES, true);
        WorkspaceRules.text(turn.reply, MAX_REPLY_BYTES, true);
        int combined = bytes + size(turn.prompt) + size(turn.reply);
        Exchange added = new Exchange(turn.id, turn.prompt, turn.reply, run, Collections.unmodifiableList(new ArrayList<>(given)), used, Collections.unmodifiableList(new ArrayList<>(drawn)), false);
        if (combined + usedBytes + added.usedBytes() > MAX_STORED_BYTES)
            throw new IllegalArgumentException("Conversation storage limit reached");
        List<Exchange> next = new ArrayList<>(exchanges);
        next.add(added);
        return new OpenRouterHistory(next, combined, usedBytes + added.usedBytes());
    }

    // Live session IDs restart after process loss; archive order is independent of them.
    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn) { return appendNext(turn, null); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run) { return appendNext(turn, run, Collections.<Attachment>emptyList()); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given) { return appendNext(turn, run, given, Collections.<ToolUse>emptyList()); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given, List<ToolUse> used) { return appendNext(turn, run, given, used, Collections.<Attachment>emptyList()); }

    OpenRouterHistory appendNext(LocalTurnController.Snapshot turn, OpenRouterRun run, List<Attachment> given, List<ToolUse> used, List<Attachment> drawn) {
        if (turn.phase != LocalTurnController.Phase.COMPLETE || turn.id <= 0)
            throw new IllegalArgumentException("Only completed exchanges may be included");
        long next = exchanges.isEmpty() ? 1 : exchanges.get(exchanges.size() - 1).id + 1;
        return append(new LocalTurnController.Snapshot(next, turn.phase, turn.prompt, storable(turn.reply), null), run, given, used, drawn);
    }

    /** The same chat, with its newest answer marked as carried on by the message that comes next. */
    OpenRouterHistory cut() {
        if (exchanges.isEmpty()) throw new IllegalStateException("Nothing to carry on");
        List<Exchange> next = new ArrayList<>(exchanges);
        Exchange last = next.remove(next.size() - 1);
        next.add(new Exchange(last.id, last.prompt, last.reply, last.run, last.given, last.used, last.drawn, true));
        return new OpenRouterHistory(next, bytes, usedBytes);
    }

    /** The same chat when the message that would carry on never got its answer, and something else is said instead. */
    OpenRouterHistory settled() {
        if (!carriesOn()) return this;
        List<Exchange> next = new ArrayList<>(exchanges);
        Exchange last = next.remove(next.size() - 1);
        next.add(new Exchange(last.id, last.prompt, last.reply, last.run, last.given, last.used, last.drawn, false));
        return new OpenRouterHistory(next, bytes, usedBytes);
    }

    /** Whether the next answer carries on from the newest one. */
    boolean carriesOn() { return !exchanges.isEmpty() && exchanges.get(exchanges.size() - 1).cut; }

    /** An answer written in several parts, as one text. [index] is the last part. */
    String whole(int index) {
        String text = exchanges.get(index).reply;
        for (int i = index - 1; i >= 0 && exchanges.get(i).cut; i--) text = AddedWords.joined(exchanges.get(i).reply, text);
        return text;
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
                || bytes + usedBytes > MAX_STORED_BYTES - OpenRouterRequest.MAX_PROMPT_BYTES - MAX_REPLY_BYTES - MAX_USED_BYTES;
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
                bytes - size(latest.prompt) - size(latest.reply), usedBytes - latest.usedBytes());
    }

    /** Also for a request that can hold only so many messages. */
    OpenRouterHistory withoutOldest() {
        Exchange oldest = exchanges.get(0);
        return new OpenRouterHistory(new ArrayList<>(exchanges.subList(1, exchanges.size())),
                bytes - size(oldest.prompt) - size(oldest.reply), usedBytes - oldest.usedBytes());
    }

    static int size(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }

    void checkNextPrompt(String prompt) {
        if (size(prompt) > MAX_CONTEXT_BYTES - bytes)
            throw new IllegalArgumentException("Reviewed context is too large");
    }
}
