package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A small, linear, language-tolerant colorizer for passive code. It never evaluates anything. */
final class CodeTones {
    static final int MAX_CHARS = 20_000;
    enum Tone { KEYWORD, STRING, COMMENT, NUMBER }
    static final class Span {
        final int start, end;
        final Tone tone;
        Span(int start, int end, Tone tone) { this.start = start; this.end = end; this.tone = tone; }
    }
    private static final Set<String> WORDS = new HashSet<>(Arrays.asList((
            "abstract and as async await break case catch class const continue def default del do echo elif else "
            + "enum except export extends false final finally fn for from fun func function if implements import in "
            + "interface is lambda let match mut new nil not null object of or override package pass private protected "
            + "pub public raise return self static struct super suspend switch then this throw throws trait true try "
            + "type undefined use val var void when where while with yield None True False "
            + "SELECT FROM WHERE JOIN LEFT RIGHT INNER OUTER ON GROUP BY ORDER INSERT INTO VALUES UPDATE SET DELETE "
            + "CREATE TABLE PRIMARY KEY NOT NULL AND OR AS LIMIT").split(" ")));
    private static final Set<String> HASH = new HashSet<>(Arrays.asList(
            "py", "python", "sh", "bash", "shell", "zsh", "yaml", "yml", "ruby", "rb", "toml", "r", "perl", "dockerfile", "makefile", "ini", "conf"));
    private static final Set<String> DASH = new HashSet<>(Arrays.asList("sql", "lua", "haskell", "hs"));
    private static final Set<String> PLAIN = new HashSet<>(Arrays.asList("", "text", "txt", "plain", "output", "log", "markdown", "md"));

    private CodeTones() {}

    static List<Span> of(String code, String language) {
        String lang = language.toLowerCase(Locale.ROOT);
        if (code.length() > MAX_CHARS || PLAIN.contains(lang)) return Collections.emptyList();
        boolean hash = HASH.contains(lang), dash = DASH.contains(lang);
        boolean markup = lang.equals("html") || lang.equals("xml") || lang.equals("json") || lang.equals("css");
        List<Span> spans = new ArrayList<>();
        int n = code.length();
        for (int i = 0; i < n; ) {
            char c = code.charAt(i);
            if ((hash && c == '#') || (dash && code.startsWith("--", i))
                    || (!hash && !dash && !markup && code.startsWith("//", i))) {
                int end = code.indexOf('\n', i); if (end < 0) end = n;
                spans.add(new Span(i, end, Tone.COMMENT)); i = end; continue;
            }
            String open = !hash && code.startsWith("/*", i) ? "*/" : code.startsWith("<!--", i) ? "-->" : null;
            if (open != null) {
                int end = code.indexOf(open, i + 2); end = end < 0 ? n : end + open.length();
                spans.add(new Span(i, end, Tone.COMMENT)); i = end; continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                int end = i + 1;
                while (end < n && code.charAt(end) != c && (c == '`' || code.charAt(end) != '\n'))
                    end += code.charAt(end) == '\\' ? 2 : 1;
                // An unmatched quote, such as an apostrophe, is ordinary text.
                if (end < n && code.charAt(end) == c) { spans.add(new Span(i, end + 1, Tone.STRING)); i = end + 1; }
                else i++;
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(code.charAt(end)) || code.charAt(end) == '_')) end++;
                if (!lang.equals("html") && !lang.equals("xml") && WORDS.contains(code.substring(i, end)))
                    spans.add(new Span(i, end, Tone.KEYWORD));
                i = end; continue;
            }
            if (Character.isDigit(c)) {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(code.charAt(end)) || code.charAt(end) == '.' || code.charAt(end) == '_')) end++;
                spans.add(new Span(i, end, Tone.NUMBER)); i = end; continue;
            }
            i++;
        }
        return spans;
    }
}
