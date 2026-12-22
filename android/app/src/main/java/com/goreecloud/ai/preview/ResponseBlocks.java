package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounded presentation subset, not a Markdown engine. Original response remains authoritative. */
final class ResponseBlocks {
    static final int MAX_BLOCKS = 256;
    static final int MAX_FORMAT_CHARS = 65536;
    static final int MAX_LINES = 4096;
    enum Kind { TEXT, HEADING, LIST, CODE }
    static final class Block {
        final Kind kind;
        final String text, language, source;
        final int level;
        Block(Kind kind, String text, String language, String source, int level) {
            this.kind = kind; this.text = text; this.language = language;
            this.source = source; this.level = level;
        }
    }
    private static final Pattern HEADING = Pattern.compile("^(#{1,6}) ([^\\s].*)$");
    private static final Pattern LIST = Pattern.compile("^(?:[-+*] |[0-9]{1,9}\\. )[^\\s].*$");
    private static final Pattern OPEN = Pattern.compile("^(`{3,32}|~{3,32})([A-Za-z0-9_+.-]{0,32})[ \\t]*$");

    private static List<Block> plain(String source) {
        return Collections.singletonList(new Block(Kind.TEXT, source, "", source, 0));
    }

    static List<Block> parse(String source) {
        if (source.length() > MAX_FORMAT_CHARS || source.indexOf('\r') >= 0) return plain(source);
        // No interpretation of bidi controls, HTML, URLs, links, or inline Markdown.
        List<Block> blocks = new ArrayList<>();
        String[] lines = source.split("\\n", -1);
        if (lines.length > MAX_LINES) return plain(source);
        StringBuilder prose = new StringBuilder();
        for (int i = 0; i < lines.length;) {
            String line = lines[i];
            String raw = line + (i + 1 < lines.length ? "\n" : "");
            Matcher opening = OPEN.matcher(line);
            Matcher heading = HEADING.matcher(line);
            Block next = null;
            if (opening.matches()) {
                String fence = opening.group(1);
                int end = i + 1;
                while (end < lines.length && !lines[end].equals(fence)) end++;
                // Unclosed or unsupported fences remain entirely literal.
                if (end == lines.length) {
                    for (; i < lines.length; i++) {
                        prose.append(lines[i]);
                        if (i + 1 < lines.length) prose.append('\n');
                    }
                    break;
                }
                StringBuilder code = new StringBuilder(), original = new StringBuilder(raw);
                for (int j = i + 1; j < end; j++) {
                    if (j > i + 1) code.append('\n');
                    code.append(lines[j]);
                    original.append(lines[j]).append('\n');
                }
                original.append(lines[end]);
                if (end + 1 < lines.length) original.append('\n');
                next = new Block(Kind.CODE, code.toString(), opening.group(2), original.toString(), 0);
                i = end + 1;
            } else if (heading.matches()) {
                next = new Block(Kind.HEADING, heading.group(2), "", raw, heading.group(1).length());
                i++;
            } else if (LIST.matcher(line).matches()) {
                next = new Block(Kind.LIST, line, "", raw, 0);
                i++;
            } else {
                // Unsupported fence syntax must not expose inner pseudo-headings as markup.
                if (line.startsWith("```") || line.startsWith("~~~")) return plain(source);
                prose.append(raw);
                i++;
            }
            if (next != null) {
                flush(blocks, prose);
                blocks.add(next);
                if (blocks.size() >= MAX_BLOCKS) return plain(source);
            }
        }
        flush(blocks, prose);
        return blocks.isEmpty() ? plain(source) : Collections.unmodifiableList(blocks);
    }
    private static void flush(List<Block> blocks, StringBuilder prose) {
        if (prose.length() == 0) return;
        String text = prose.toString();
        blocks.add(new Block(Kind.TEXT, text, "", text, 0));
        prose.setLength(0);
    }
}
