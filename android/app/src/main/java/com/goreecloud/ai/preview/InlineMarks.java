package com.goreecloud.ai.preview;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bold, italic, code and link text inside one line of a reply. Presentation only; nothing opens. */
final class InlineMarks {
    static final int MAX_CHARS = 16_384;
    private static final int MAX_DEPTH = 4;
    private static final Pattern LINK = Pattern.compile("\\[([^\\]\\n]{1,300})\\]\\((https?://[^\\s)]{1,2000})\\)");

    static final class Span {
        final String text;
        final boolean bold, italic, code, muted;
        Span(String text, boolean bold, boolean italic, boolean code, boolean muted) {
            this.text = text; this.bold = bold; this.italic = italic; this.code = code; this.muted = muted;
        }
    }

    private InlineMarks() {}

    static List<Span> parse(String source) {
        List<Span> spans = new ArrayList<>();
        if (source.length() > MAX_CHARS) spans.add(new Span(source, false, false, false, false));
        else scan(source, false, false, 0, spans);
        return spans;
    }

    private static void scan(String s, boolean bold, boolean italic, int depth, List<Span> out) {
        StringBuilder text = new StringBuilder();
        Matcher link = LINK.matcher(s);
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && "\\`*_[]()#-".indexOf(s.charAt(i + 1)) >= 0) {
                text.append(s.charAt(i + 1)); i += 2; continue;
            }
            if (c == '`') {
                int run = run(s, i, '`');
                String fence = s.substring(i, i + run);
                int end = s.indexOf(fence, i + run);
                if (end > i + run) {
                    flush(text, bold, italic, out);
                    out.add(new Span(s.substring(i + run, end).trim(), bold, italic, true, false));
                    i = end + run; continue;
                }
                text.append(fence); i += run; continue;
            }
            if ((c == '*' || c == '_') && depth < MAX_DEPTH) {
                int width = run(s, i, c) >= 2 ? 2 : 1;
                int end = closing(s, i, c, width);
                if (end > 0) {
                    flush(text, bold, italic, out);
                    scan(s.substring(i + width, end), bold || width == 2, italic || width == 1, depth + 1, out);
                    i = end + width; continue;
                }
                int run = run(s, i, c);
                text.append(s, i, i + run); i += run; continue;
            }
            if (c == '[' && link.region(i, s.length()).lookingAt()) {
                String host = host(link.group(2));
                if (host != null) {
                    flush(text, bold, italic, out);
                    scan(link.group(1), bold, italic, MAX_DEPTH, out);
                    // The destination stays visible, so a label can never hide where it points.
                    if (!link.group(1).equals(host)) out.add(new Span(" (" + host + ")", bold, italic, false, true));
                    i = link.end(); continue;
                }
            }
            text.append(c); i++;
        }
        flush(text, bold, italic, out);
    }

    private static int run(String s, int from, char c) {
        int n = 0;
        while (from + n < s.length() && s.charAt(from + n) == c) n++;
        return n;
    }

    // Conservative: arithmetic like 2 * 3 and names like snake_case stay literal.
    private static int closing(String s, int open, char c, int width) {
        int first = open + width;
        if (first >= s.length() || Character.isWhitespace(s.charAt(first))) return -1;
        if (c == '_' && open > 0 && Character.isLetterOrDigit(s.charAt(open - 1))) return -1;
        for (int i = first + 1; i <= s.length() - width; i++) {
            if (s.charAt(i) == '`') {
                int close = s.indexOf('`', i + 1);
                if (close > 0) { i = close; continue; }
            }
            if (s.charAt(i) != c) continue;
            int run = run(s, i, c);
            if (run < width || (width == 1 && run != 1)) { i += run - 1; continue; }
            if (Character.isWhitespace(s.charAt(i - 1))) { i += run - 1; continue; }
            int at = i + run - width, after = i + run;
            if (c == '_' && after < s.length() && Character.isLetterOrDigit(s.charAt(after))) { i += run - 1; continue; }
            return at;
        }
        return -1;
    }

    private static String host(String url) {
        try {
            String host = new URI(url).getHost();
            return host == null || !host.matches("[A-Za-z0-9.-]{1,253}") ? null : host;
        } catch (java.net.URISyntaxException invalid) { return null; }
    }

    private static void flush(StringBuilder text, boolean bold, boolean italic, List<Span> out) {
        if (text.length() == 0) return;
        out.add(new Span(text.toString(), bold, italic, false, false));
        text.setLength(0);
    }
}
