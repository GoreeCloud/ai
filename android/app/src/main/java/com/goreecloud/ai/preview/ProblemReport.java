package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * The words of a problem report. The app sends none of them itself: the person reads the whole report, and then hands
 * it to another app or posts it on GitHub. What looks like a key, an e-mail address or a home network address is left out.
 */
final class ProblemReport {
    static final String SOURCE = "https://github.com/GoreeCloud/ai";
    /** Opens GitHub's form for reports that only the owner of the repository can read. */
    static final String SECURITY = SOURCE + "/security/advisories/new";
    static final int MAX_ANSWER = 2_000;
    /** Longer addresses are refused by GitHub or cut off by a browser. */
    static final int MAX_LINK = 7_500;
    static final String LEFT_OUT = "[left out]";

    private static final Pattern[] PRIVATE = {
        Pattern.compile("(?i)\\bbearer\\s+\\S{6,}"),
        Pattern.compile("(?i)\\b(?:sk|pk|ghp|gho|ghs|github_pat|gcai|goree)[-_][A-Za-z0-9_-]{12,}"),
        // Any long run with both letters and digits: most keys and tokens look like that, and hardly any word does.
        Pattern.compile("(?<![A-Za-z0-9_+=-])(?=[A-Za-z_+=-]*[0-9])(?=[0-9_+=-]*[A-Za-z])[A-Za-z0-9_+=-]{28,}"),
        Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+"),
        Pattern.compile("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.]*[0-9])(?::[0-9]{1,5})?"),
        Pattern.compile("(?i)(?<![0-9a-f:])(?:[0-9a-f]{1,4}:){4,7}[0-9a-f]{0,4}"),
    };

    final String happened, before, expected, details;
    /** Something was left out, so the page can say so. */
    final boolean covered;

    ProblemReport(String happened, String before, String expected, String details) {
        this.happened = cover(happened); this.before = cover(before); this.expected = cover(expected);
        this.details = details == null ? "" : details.trim();
        covered = !this.happened.equals(tidy(happened)) || !this.before.equals(tidy(before)) || !this.expected.equals(tidy(expected));
    }

    private static String tidy(String words) { return words == null ? "" : words.trim(); }

    static String cover(String words) {
        String out = tidy(words);
        for (Pattern one : PRIVATE) out = one.matcher(out).replaceAll(java.util.regex.Matcher.quoteReplacement(LEFT_OUT));
        return out;
    }

    /** The first line of what happened, short enough for a subject line. */
    String title() {
        String line = happened.split("\\R", 2)[0].trim();
        if (line.length() <= 72) return line;
        int space = line.lastIndexOf(' ', 71);
        return line.substring(0, space < 30 ? 71 : space) + "…";
    }

    String text() { return written("", ""); }

    private String written(String open, String close) {
        StringBuilder out = new StringBuilder();
        String[][] parts = {{"What happened", happened}, {"Before that", before}, {"Expected", expected}, {"Technical details", details}};
        for (String[] part : parts) if (!part[1].isEmpty()) out.append(out.length() == 0 ? "" : "\n\n").append(open).append(part[0]).append(close).append('\n').append(part[1]);
        return out.toString();
    }

    /** GitHub's form for a new public report with these words filled in, or null when they do not fit in an address. */
    String link() {
        // An @ before a word would call somebody on GitHub who has nothing to do with this.
        String link = SOURCE + "/issues/new?title=" + coded(title()) + "&body=" + coded(written("**", "**").replace("@", "@\u200B"));
        return link.length() <= MAX_LINK ? link : null;
    }

    private static String coded(String words) {
        StringBuilder out = new StringBuilder();
        for (byte one : words.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (one & 0xFF);
            if (c < 128 && (Character.isLetterOrDigit(c) || "-_.~".indexOf(c) >= 0)) out.append(c);
            else out.append(String.format(java.util.Locale.ROOT, "%%%02X", (int) c));
        }
        return out.toString();
    }

    /** What went wrong last, as one of a fixed set of descriptions. Nothing from a chat or an address can be in it. */
    static String said(LocalTurnController.Failure failure) {
        switch (failure) {
            case TRANSPORT: return "no connection";
            case TIMEOUT: return "no answer in time";
            case AUTHORIZATION_REJECTED: return "key or token refused";
            case GATEWAY_RATE_LIMITED: return "too many requests";
            case GATEWAY_UNAVAILABLE: return "service not available";
            case INVALID_REPLY: return "answer could not be read";
            case INCOMPLETE_REPLY: return "answer ended early";
            case EMPTY_REPLY: return "answer was empty";
            case REPLY_LIMIT: return "answer was too long";
            case CREDITS_REQUIRED: return "no credit left";
            case NO_ELIGIBLE_MODEL: return "no fitting model";
            case CONTEXT_FULL: return "chat too long for the model";
            case MODEL_LOADING: return "server was still loading its model";
            default: return "unknown";
        }
    }
}
