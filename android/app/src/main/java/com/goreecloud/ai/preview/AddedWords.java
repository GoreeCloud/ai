package com.goreecloud.ai.preview;

/**
 * Words the person adds while an answer is still being written. The answer so far stays on the screen and goes along
 * as the start of the answer, and the model carries on from there with the new information.
 */
final class AddedWords {
    enum Way {
        /** Carry on from what is written. */
        CONTINUE,
        /** Nothing worth keeping yet, or a page or tool that cannot be cut in two: write it again with everything known. */
        AGAIN
    }
    static final int KEEP = 24;
    static final String GUIDE = "The newest message was added while you were still writing your last answer, and that answer stopped where it was added. "
            + "Carry on with the same answer from exactly where it stopped, as one text. Do not greet, thank, start over, or repeat what is already written. "
            + "Do not mention that something was added. Use the new information in everything that follows. "
            + "If it makes something already written wrong, correct that in a few plain words where it matters.";

    private AddedWords() {}

    /** Ends on a whole word, so that the next part never starts in the middle of one. */
    static String settled(String soFar) {
        String text = OpenRouterHistory.storable(soFar);
        int end = text.length();
        while (end > 0 && !Character.isWhitespace(text.charAt(end - 1))) end--;
        // Languages without spaces have no word to finish, and neither does a full stop.
        String last = text.substring(end);
        boolean whole = last.isEmpty() || ".!?:;)]}\"”。！？".indexOf(last.charAt(last.length() - 1)) >= 0 || last.length() > 40;
        return trimmed(whole ? text : text.substring(0, end));
    }

    private static String trimmed(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    static Way way(String soFar) {
        String text = settled(soFar);
        return text.length() < KEEP || openBlock(text) ? Way.AGAIN : Way.CONTINUE;
    }

    /** Whether a fenced block, such as a page or an interactive answer, has started and not ended. */
    static boolean openBlock(String text) {
        String fence = null;
        for (String line : text.split("\n", -1)) {
            String start = line.trim();
            if (fence == null) {
                if (start.startsWith("```")) fence = "```"; else if (start.startsWith("~~~")) fence = "~~~";
            } else if (start.startsWith(fence) && start.replace(fence.charAt(0), ' ').trim().isEmpty()) fence = null;
        }
        return fence != null;
    }

    /** The guide for the next part, after any guide the message already had. */
    static String guide(String before) { return before.isEmpty() ? GUIDE : before + (before.endsWith("\n") ? "\n" : "\n\n") + GUIDE; }

    /** Two parts as one text: a new line after a finished sentence, a space inside one. */
    static String joined(String before, String next) {
        String more = fresh(before, next);
        if (more.isEmpty()) return before;
        boolean ended = before.isEmpty() || ".!?:。！？|`".indexOf(before.charAt(before.length() - 1)) >= 0;
        return before + (ended || more.startsWith("#") || more.startsWith("- ") ? "\n\n" : ",.;:!?)".indexOf(more.charAt(0)) >= 0 ? "" : " ") + more;
    }

    /** What is new in the next part. Some models first repeat the end of what they were given. */
    static String fresh(String before, String next) {
        String text = next;
        int start = 0;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        text = text.substring(start);
        for (int size = Math.min(400, Math.min(before.length(), text.length())); size >= 12; size--)
            if (before.regionMatches(before.length() - size, text, 0, size)) return text.substring(size).trim().isEmpty() ? text.substring(size).trim() : text.substring(size).replaceFirst("^\\s+", "");
        return text;
    }

    /** For writing it again: both messages as one, in the order they were said. */
    static String together(String first, String added) { return trimmed(first) + "\n\n" + added.trim(); }
}
