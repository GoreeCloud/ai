package com.goreecloud.ai.preview;

/** Owns one volatile assistant turn. Callbacks must carry the id returned by begin. */
final class LocalTurnController {
    static final int MAX_PROMPT_CHARS = 32_768;
    static final int MAX_REPLY_CHARS = 262_144;

    enum Phase { IDLE, RUNNING, COMPLETE, CANCELLED, FAILED }
    enum Failure {
        TRANSPORT, TIMEOUT, AUTHORIZATION_REJECTED, GATEWAY_RATE_LIMITED, GATEWAY_UNAVAILABLE,
        INVALID_REPLY, INCOMPLETE_REPLY, EMPTY_REPLY, REPLY_LIMIT, CREDITS_REQUIRED, NO_ELIGIBLE_MODEL,
        /** The conversation is longer than the model on the person's own server can keep in view. */
        CONTEXT_FULL,
        /** The person's own server runs, and its model program is still loading the model. */
        MODEL_LOADING
    }

    static final class Snapshot {
        final long id;
        final Phase phase;
        final String prompt;
        final String reply;
        final Failure failure;

        Snapshot(long id, Phase phase, String prompt, String reply, Failure failure) {
            this.id = id;
            this.phase = phase;
            this.prompt = prompt;
            this.reply = reply;
            this.failure = failure;
        }
    }

    private long id;
    private Phase phase = Phase.IDLE;
    private String prompt = "";
    private StringBuilder reply = new StringBuilder();
    private Failure failure;

    synchronized long begin(String text) {
        if (phase == Phase.RUNNING) throw new IllegalStateException("A turn is already running");
        if (text == null || text.length() > MAX_PROMPT_CHARS || !hasVisibleText(text))
            throw new IllegalArgumentException("Enter a nonblank prompt within the length limit");
        id = Math.incrementExact(id);
        prompt = text;
        reply = new StringBuilder();
        failure = null;
        phase = Phase.RUNNING;
        return id;
    }

    private static boolean hasVisibleText(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) return true;
        }
        return false;
    }

    synchronized boolean append(long turnId, String delta) {
        if (!active(turnId) || delta == null || delta.isEmpty()) return false;
        if (delta.length() > MAX_REPLY_CHARS - reply.length()) {
            phase = Phase.FAILED;
            failure = Failure.REPLY_LIMIT;
            return false;
        }
        reply.append(delta);
        return true;
    }

    synchronized boolean complete(long turnId) {
        if (!active(turnId)) return false;
        if (!hasVisibleText(reply)) {
            phase = Phase.FAILED;
            failure = Failure.EMPTY_REPLY;
            return false;
        }
        phase = Phase.COMPLETE;
        return true;
    }

    synchronized boolean fail(long turnId) {
        return fail(turnId, Failure.TRANSPORT);
    }

    synchronized boolean fail(long turnId, Failure reason) {
        if (!active(turnId)) return false;
        phase = Phase.FAILED;
        failure = reason == null ? Failure.TRANSPORT : reason;
        return true;
    }

    synchronized boolean cancel(long turnId) {
        if (!active(turnId)) return false;
        phase = Phase.CANCELLED;
        return true;
    }

    synchronized boolean clear() {
        if (phase == Phase.RUNNING) return false;
        phase = Phase.IDLE;
        prompt = "";
        reply = new StringBuilder();
        failure = null;
        return true;
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(id, phase, prompt, reply.toString(), failure);
    }

    private boolean active(long turnId) {
        return phase == Phase.RUNNING && turnId == id;
    }
}
