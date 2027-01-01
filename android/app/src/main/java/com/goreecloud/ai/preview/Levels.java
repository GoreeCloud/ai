package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Two small things a reply may hold after a tool was asked: how full something is, drawn as bars, and the questions
 * that come next. Both are plain lines between fences, so a reply is still readable where they are not known.
 */
final class Levels {
    static final int MOST = 12, MOST_NEXT = 3;
    static final class Level {
        final String name, said; final float full; final boolean low;
        Level(String name, String said, float full, boolean low) { this.name = name; this.said = said; this.full = full; this.low = low; }
    }
    private Levels() { }

    /** Null when a line is not a level, so that the lines are shown as they are. */
    static List<Level> read(String block) {
        List<Level> all = new ArrayList<>();
        for (String line : block.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.trim().replaceAll("^\\||\\|$", "").split("\\|", -1);
            if (parts.length < 3 || parts.length > 4 || all.size() == MOST) return null;
            String name = plain(parts[0], 60), said = plain(parts[1], 40), share = parts[2].trim().replaceAll("[ \\t]*%$", "");
            if (name.isEmpty() || !share.matches("\\d{1,3}(?:\\.\\d{1,4})?")) return null;
            float full = Float.parseFloat(share);
            if (full > 100) return null;
            boolean low = parts.length == 4 && parts[3].trim().equalsIgnoreCase("low");
            if (parts.length == 4 && !low && !parts[3].trim().isEmpty()) return null;
            all.add(new Level(name, said, full, low));
        }
        return all.isEmpty() ? null : all;
    }

    private static final Pattern NEXT = Pattern.compile("(?ms)^ {0,3}(`{3,32}|~{3,32})[ \\t]*next[ \\t]*\\n(.*?)(?:^ {0,3}\\1[ \\t]*$|\\z)");
    static List<String> next(String reply) {
        List<String> all = new ArrayList<>();
        java.util.regex.Matcher block = NEXT.matcher(reply);
        if (!block.find()) return all;
        for (String line : block.group(2).split("\n")) {
            String said = plain(line.replaceFirst("^[ \\t]*(?:[-*+]|\\d{1,2}[.)])[ \\t]+", ""), 120);
            if (!said.isEmpty() && !all.contains(said) && all.size() < MOST_NEXT) all.add(said);
        }
        return all;
    }

    /** The words of a reply for copying, keeping and reading aloud: bars become lines, and the next questions stay out. */
    static String words(String reply) {
        if (!reply.contains("```") && !reply.contains("~~~")) return reply;
        String text = NEXT.matcher(ProjectMemory.without(reply)).replaceAll("").replaceAll("\\s+$", "");
        java.util.regex.Matcher block = BARS.matcher(text);
        StringBuffer out = new StringBuffer();
        while (block.find()) {
            List<Level> all = read(block.group(2));
            StringBuilder lines = new StringBuilder();
            if (all == null) lines.append(block.group()); else for (Level one : all) lines.append("- ").append(one.name).append(": ").append(one.said.isEmpty() ? percent(one) + " full" : one.said).append('\n');
            block.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(lines.toString().trim()));
        }
        return block.appendTail(out).toString();
    }
    private static final Pattern BARS = Pattern.compile("(?ms)^ {0,3}(`{3,32}|~{3,32})[ \\t]*levels[ \\t]*\\n(.*?)^ {0,3}\\1[ \\t]*$");
    static String percent(Level one) { return Math.round(one.full) + "%"; }

    private static String plain(String text, int most) {
        StringBuilder words = new StringBuilder();
        for (InlineMarks.Span span : InlineMarks.parse(text.trim())) words.append(span.text);
        return McpTool.line(words.toString(), most);
    }

    static final String GUIDE = "Tools: use as few tool calls as the question needs, and answer in one to three sentences first. "
            + "If the answer is how full, used or far along some things are (drives, memory, a budget), add one block after the words, and do not repeat it as a list or table:\n"
            + "```levels\nBuilt-in drive | 36 GB free | 84 | low\nExternal drive | 1.2 TB free | 38\n```\n"
            + "Each line is a name, a short value, how full it is from 0 to 100, and low only when it needs attention. "
            + "If there are one or two natural next questions that your tools can answer, end with a block fenced the same way whose first line is ```next, one question per line in the user's words. Leave both out when they add nothing.\n";
}
