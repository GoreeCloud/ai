package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Makes an answer fit to be read aloud: no marks, no addresses, and code or tools named instead of spelled out. */
final class Spoken {
    static final String GUIDE = "The person is talking with you and hears your answer read aloud. Answer the way people speak: a few short, plain sentences. "
            + "No lists, headings, tables, links, code or symbols. If something is long, say the most important part and offer to go on.\n";
    private static final Pattern LINK = Pattern.compile("!?\\[([^\\]\\n]*)\\]\\([^)\\s]*\\)"), ADDRESS = Pattern.compile("https?://\\S+"),
            MARKS = Pattern.compile("(\\*\\*|__|~~|`)"), LEAD = Pattern.compile("^\\s*(#{1,6}\\s+|[-*+]\\s+|>\\s*)"), RULE = Pattern.compile("^\\s*([-*_]\\s*){3,}$"),
            TABLE = Pattern.compile("^\\s*\\|?[\\s:|-]+\\|[\\s:|-]*$"), STAR = Pattern.compile("(?<![\\w*])[*_](?=\\S)|(?<=\\S)[*_](?![\\w*])");

    private Spoken() {}

    static String plain(String answer) {
        StringBuilder out = new StringBuilder();
        StringBuilder words = new StringBuilder();
        for (MadeFile.Piece piece : MadeFile.split(Levels.words(answer))) words.append(piece.file == null ? piece.words : piece.file.title + " is on the screen, as a file for " + piece.file.type.label + ".").append('\n');
        boolean code = false;
        for (String raw : words.toString().split("\n", -1)) {
            String start = raw.trim();
            if (start.startsWith("```") || start.startsWith("~~~")) {
                if (!code) line(out, start.length() > 3 && start.replaceFirst("^[`~]+", "").trim().startsWith("iui") ? "There is something to try on the screen." : "The code is on the screen.");
                code = !code; continue;
            }
            if (code || RULE.matcher(raw).matches() || TABLE.matcher(raw).matches() && raw.indexOf('-') >= 0) continue;
            String text = LEAD.matcher(raw).replaceFirst("");
            text = LINK.matcher(text).replaceAll("$1");
            text = ADDRESS.matcher(text).replaceAll("a link");
            text = MARKS.matcher(text).replaceAll("");
            text = STAR.matcher(text).replaceAll("");
            if (text.trim().startsWith("|")) text = text.trim().replaceAll("^\\||\\|$", "").replaceAll("\\s*\\|\\s*", ", ");
            text = text.trim();
            if (text.isEmpty()) continue;
            boolean title = start.startsWith("#") || start.matches("([-*+]|\\d+[.)])\\s.*");
            line(out, title && Character.isLetterOrDigit(text.codePointBefore(text.length())) ? text + "." : text);
        }
        return out.toString();
    }

    private static void line(StringBuilder out, String text) { if (out.length() > 0) out.append('\n'); out.append(text); }

    /** Pieces that end where a voice can rest. The first is short, so that reading starts soon. */
    static List<String> pieces(String plain, int first, int later) {
        List<String> out = new ArrayList<>();
        String rest = plain.trim();
        while (!rest.isEmpty()) {
            int most = out.isEmpty() ? first : later;
            if (rest.length() <= most) { out.add(rest); break; }
            int cut = end(rest, most);
            out.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        return out;
    }

    private static int end(String text, int most) {
        for (String marks : new String[]{"\n", ".!?\u3002\uFF01\uFF1F", ";:,", " "})
            for (int i = most - 1; i > most / 3; i--) if (marks.indexOf(text.charAt(i)) >= 0 && (i + 1 >= text.length() || text.charAt(i) == '\n' || Character.isWhitespace(text.charAt(i + 1)) || text.charAt(i) > 255)) return i + 1;
        return Character.isHighSurrogate(text.charAt(most - 1)) ? most - 1 : most;
    }

    /** Hands out whole sentences while the rest of an answer is still being written. */
    static final class Reader {
        private int read;
        /** What can be said now. With [done], also the last words that end without a full stop. */
        List<String> next(String answer, boolean done) {
            List<String> out = new ArrayList<>();
            // Inside code nothing is final yet, and plain text would still change behind what was said.
            String plain = plain(done || !AddedWords.openBlock(answer) ? answer : answer.substring(0, Math.max(0, answer.lastIndexOf("\n```"))));
            if (!done) { int cut = Math.max(plain.lastIndexOf(". "), Math.max(plain.lastIndexOf("? "), Math.max(plain.lastIndexOf("! "), plain.lastIndexOf('\n')))); plain = cut < 0 ? "" : plain.substring(0, cut + 1); }
            if (plain.length() <= read) return out;
            out.addAll(pieces(plain.substring(read), 280, 280));
            read = plain.length();
            return out;
        }
    }
}
