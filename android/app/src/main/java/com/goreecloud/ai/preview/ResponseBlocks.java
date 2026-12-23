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
    /** LIST keeps its marker in language and its nesting in level. TABLE and QUOTE keep raw lines in text. */
    enum Kind { TEXT, HEADING, LIST, CODE, QUOTE, TABLE, RULE }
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
    private static final Pattern LIST = Pattern.compile("^( {0,12})(?:([-+*])|([0-9]{1,9})[.)]) {1,4}([^\\s].*)$");
    private static final Pattern QUOTE = Pattern.compile("^> ?(.*)$");
    private static final Pattern RULE = Pattern.compile("^(?:-{3,}|\\*{3,}|_{3,})[ \\t]*$");
    private static final Pattern DIVIDER = Pattern.compile("^\\|?[ \\t]*:?-{2,}:?[ \\t]*(?:\\|[ \\t]*:?-{2,}:?[ \\t]*)*\\|?[ \\t]*$");
    private static final Pattern OPEN = Pattern.compile("^( {0,12})(`{3,32}|~{3,32})([A-Za-z0-9_+.-]{0,32})[ \\t]*$");

    private static List<Block> plain(String source) {
        return Collections.singletonList(new Block(Kind.TEXT, source, "", source, 0));
    }

    static List<Block> parse(String source) { return parse(source, false); }

    /** While streaming, a fence that has not closed yet is already shown as code. */
    static List<Block> parse(String source, boolean streaming) {
        if (source.length() > MAX_FORMAT_CHARS || source.indexOf('\r') >= 0) return plain(source);
        // No interpretation of bidi controls, HTML or images. InlineMarks handles text within a line.
        List<Block> blocks = new ArrayList<>();
        String[] lines = source.split("\\n", -1);
        if (lines.length > MAX_LINES) return plain(source);
        StringBuilder prose = new StringBuilder();
        for (int i = 0; i < lines.length;) {
            String line = lines[i];
            String raw = line + (i + 1 < lines.length ? "\n" : "");
            Matcher opening = OPEN.matcher(line);
            Matcher heading = HEADING.matcher(line);
            Matcher item = LIST.matcher(line);
            Block next = null;
            if (opening.matches()) {
                // A fence inside a list item is indented. Its code loses that indent; the original keeps it.
                int indent = opening.group(1).length();
                String fence = opening.group(2);
                int end = i + 1;
                while (end < lines.length && !lines[end].trim().equals(fence)) end++;
                // Unclosed or unsupported fences remain entirely literal.
                if (end == lines.length && streaming) {
                    StringBuilder open = new StringBuilder(), original = new StringBuilder(raw);
                    for (int j = i + 1; j < lines.length; j++) {
                        if (j > i + 1) { open.append('\n'); original.append('\n'); }
                        open.append(outdent(lines[j], indent)); original.append(lines[j]);
                    }
                    flush(blocks, prose);
                    blocks.add(new Block(Kind.CODE, open.toString(), opening.group(3), original.toString(), 0));
                    break;
                }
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
                    code.append(outdent(lines[j], indent));
                    original.append(lines[j]).append('\n');
                }
                original.append(lines[end]);
                if (end + 1 < lines.length) original.append('\n');
                next = new Block(Kind.CODE, code.toString(), opening.group(3), original.toString(), 0);
                i = end + 1;
            } else if (heading.matches()) {
                next = new Block(Kind.HEADING, heading.group(2), "", raw, heading.group(1).length());
                i++;
            } else if (RULE.matcher(line).matches()) {
                next = new Block(Kind.RULE, "", "", raw, 0);
                i++;
            } else if (item.matches()) {
                String marker = item.group(2) != null ? "" : item.group(3) + ".";
                next = new Block(Kind.LIST, item.group(4), marker, raw, Math.min(4, item.group(1).length() / 2));
                i++;
            } else if (QUOTE.matcher(line).matches()) {
                StringBuilder quote = new StringBuilder(), original = new StringBuilder();
                for (; i < lines.length; i++) {
                    Matcher q = QUOTE.matcher(lines[i]);
                    if (!q.matches()) break;
                    if (original.length() > 0) quote.append('\n');
                    quote.append(q.group(1));
                    original.append(lines[i]).append(i + 1 < lines.length ? "\n" : "");
                }
                next = new Block(Kind.QUOTE, quote.toString(), "", original.toString(), 0);
            } else if (line.indexOf('|') >= 0 && i + 1 < lines.length && DIVIDER.matcher(lines[i + 1]).matches()
                    && lines[i + 1].indexOf('|') >= 0 && cells(line).size() == cells(lines[i + 1]).size()) {
                StringBuilder table = new StringBuilder(line), original = new StringBuilder(raw);
                original.append(lines[i + 1]).append(i + 2 < lines.length ? "\n" : "");
                for (i += 2; i < lines.length && lines[i].indexOf('|') >= 0; i++) {
                    table.append('\n').append(lines[i]);
                    original.append(lines[i]).append(i + 1 < lines.length ? "\n" : "");
                }
                next = new Block(Kind.TABLE, table.toString(), "", original.toString(), 0);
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
    private static String outdent(String line, int most) {
        int spaces = 0;
        while (spaces < most && spaces < line.length() && line.charAt(spaces) == ' ') spaces++;
        return line.substring(spaces);
    }

    /** Cells of one table row, without outer pipes. An escaped pipe stays in its cell. */
    static List<String> cells(String row) {
        String line = row.trim();
        if (line.startsWith("|")) line = line.substring(1);
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '|') { cell.append('|'); i++; }
            else if (c == '|') { cells.add(cell.toString().trim()); cell.setLength(0); }
            else cell.append(c);
        }
        if (cell.toString().trim().length() > 0 || cells.isEmpty()) cells.add(cell.toString().trim());
        return cells;
    }

    private static void flush(List<Block> blocks, StringBuilder prose) {
        if (prose.length() == 0) return;
        String text = prose.toString();
        blocks.add(new Block(Kind.TEXT, text, "", text, 0));
        prose.setLength(0);
    }
}
