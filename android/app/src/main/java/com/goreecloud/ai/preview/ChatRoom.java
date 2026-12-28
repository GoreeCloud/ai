package com.goreecloud.ai.preview;

/**
 * How much of a chat goes along with the next message, against the most this app sends. Older messages beyond that
 * stay in the chat, and the model no longer sees them. Counted from the words themselves, so nothing here is reported
 * by a model or sent anywhere.
 */
final class ChatRoom {
    enum State { OPEN, ALMOST, FULL }
    /** How far back the model reads. Short costs the least. */
    enum Reach {
        SHORT(OpenRouterHistory.SHORT_CONTEXT_BYTES, 2 * OpenRouterHistory.SHORT_CONTEXT_BYTES), NORMAL(OpenRouterHistory.AUTOMATIC_CONTEXT_BYTES, OpenRouterHistory.MAX_CONTEXT_BYTES),
        LONG(OpenRouterHistory.MAX_CONTEXT_BYTES, OpenRouterHistory.MAX_CONTEXT_BYTES);
        final int usual, building;
        Reach(int usual, int building) { this.usual = usual; this.building = building; }
        static Reach named(String name) { for (Reach one : values()) if (one.name().equals(name)) return one; return NORMAL; }
    }
    /** From here on the person is told, while there is still time to finish the thought. */
    static final int ALMOST = 80;
    final State state;
    /** In bytes: what goes along now, and the most that can. */
    final int used, limit;
    /** From 1 to 100. Only a chat that no longer fits says 100. */
    final int percent;
    /** How many of the oldest questions and their answers are left out. */
    final int left;

    private ChatRoom(int used, int limit, int left) {
        this.used = used; this.limit = limit; this.left = left;
        percent = left > 0 ? 100 : Math.max(1, Math.min(99, (int) (used * 100L / limit)));
        state = left > 0 ? State.FULL : percent >= ALMOST ? State.ALMOST : State.OPEN;
    }

    /** The most of a chat that goes along. Work on a page or on code needs more of it in view. */
    static int limit(Reach reach, SmartRouter.Kind kind, boolean carriesOn) {
        return kind == SmartRouter.Kind.BUILD || kind == SmartRouter.Kind.CODE || kind == SmartRouter.Kind.FILES || carriesOn ? reach.building : reach.usual;
    }

    /** The size of each question with its answer. Worked out once for a chat, because it reads every word. */
    static int[] sizes(OpenRouterHistory history) {
        int[] sizes = new int[history.exchanges().size()];
        for (int i = 0; i < sizes.length; i++) {
            OpenRouterHistory.Exchange one = history.exchanges().get(i);
            sizes[i] = OpenRouterHistory.size(one.prompt) + OpenRouterHistory.size(one.reply);
        }
        return sizes;
    }

    /** Leaves out the same messages as {@link OpenRouterHistory#recentFor}, which decides what is really sent. */
    static ChatRoom of(int[] sizes, String prompt, int limit) {
        int used = OpenRouterHistory.size(prompt), from = sizes.length;
        while (from > 0 && used + sizes[from - 1] <= limit) used += sizes[--from];
        return new ChatRoom(used, limit, from);
    }

    /** Models count in tokens, about four letters each. Rounded, because it is an estimate. */
    static String tokens(long bytes) {
        long tokens = (bytes + 3) / 4;
        long rounded = tokens < 100 ? tokens : Math.round(tokens / 100.0) * 100;
        return String.format(java.util.Locale.US, "%,d", rounded);
    }
}
