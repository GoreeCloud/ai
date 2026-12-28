package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds what a reply made besides words: interactive answers and whole web pages. Nothing here is run. */
final class Made {
    enum Kind { INTERACTIVE, PAGE, FILE }
    final Kind kind; final String title;
    /** Which program opens it, for a file. */
    final MadeFile.Type type;
    private Made(Kind kind, String title) { this(kind, title, null); }
    private Made(Kind kind, String title, MadeFile.Type type) { this.kind = kind; this.title = title; this.type = type; }

    private static final Pattern FENCE = Pattern.compile("(?ms)^ {0,3}(`{3,32}|~{3,32})[ \\t]*([A-Za-z0-9_+.-]*)[^\\n]*\\n(.*?)^ {0,3}\\1[ \\t]*$");
    private static final Pattern HEADING = Pattern.compile("\\bHeading\\(\\s*\"((?:[^\"\\\\\\n]|\\\\.){1,120})\"");
    private static final Pattern NAME = Pattern.compile("\\binterface\\s+([A-Za-z][A-Za-z0-9_]{0,80})");
    private static final Pattern PAGE_TITLE = Pattern.compile("(?is)<title[^>]*>\\s*([^<]{1,200}?)\\s*</title>");

    static List<Made> find(String reply) {
        List<Made> made = new ArrayList<>();
        if (!reply.contains("```") && !reply.contains("~~~")) return made;
        StringBuilder words = new StringBuilder();
        for (MadeFile.Piece piece : MadeFile.split(reply)) {
            if (piece.file == null) words.append(piece.words).append('\n');
            else if (piece.file.whole) made.add(new Made(Kind.FILE, piece.file.title, piece.file.type));
        }
        Matcher fence = FENCE.matcher(words);
        while (fence.find() && made.size() < 16) {
            String language = fence.group(2).toLowerCase(java.util.Locale.ROOT), body = fence.group(3);
            if (language.equals("iui")) made.add(new Made(Kind.INTERACTIVE, interactive(body)));
            else if (language.equals("html") && body.toLowerCase(java.util.Locale.ROOT).contains("<html")) {
                Matcher title = PAGE_TITLE.matcher(body);
                made.add(new Made(Kind.PAGE, title.find() ? line(title.group(1)) : "Web page"));
            }
        }
        return made;
    }

    /** The opening words of a reply on one line, without code or marks, for Home. */
    static String gist(String reply) {
        StringBuilder rest = new StringBuilder();
        for (MadeFile.Piece piece : MadeFile.split(reply)) if (piece.file == null) rest.append(piece.words).append('\n');
        String words = FENCE.matcher(rest).replaceAll("\n");
        int open = words.indexOf("```");
        if (open >= 0) words = words.substring(0, open);
        words = words.replaceAll("(?m)^ {0,3}(#{1,6}|>|[-+*]|\\d{1,3}[.)]) +", "").replaceAll("(?m)^\\|.*$", "").replaceAll("[*`]{1,3}(?=\\S)|(?<=\\S)[*`]{1,3}|(?<!\\w)_{1,2}(?=\\S)|(?<=\\S)_{1,2}(?!\\w)", "")
                .replaceAll("\\s+", " ").trim();
        if (words.length() <= 160) return words;
        int end = words.lastIndexOf(' ', 160);
        return words.substring(0, end < 80 ? words.offsetByCodePoints(0, 80) : end) + "\u2026";
    }

    private static String interactive(String body) {
        Matcher heading = HEADING.matcher(body);
        if (heading.find()) return line(heading.group(1).replace("\\\"", "\"").replace("\\\\", "\\"));
        Matcher name = NAME.matcher(body);
        if (!name.find()) return "Interactive answer";
        // "SplitBill" reads as "Split bill".
        String words = name.group(1).replace('_', ' ').replaceAll("(?<=[a-z0-9])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static String line(String text) { return ChatLibrary.title(text); }
}
