package com.goreecloud.ai.preview;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A finished file inside a reply. A model writes its words and tables between two fences, and the app makes the real
 * file of them on this phone. The reply stays what it was, so the same file can be made again at any time.
 */
final class MadeFile {
    enum Type {
        EXCEL("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "Excel"),
        WORD("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word"),
        SLIDES("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "PowerPoint"),
        PDF("pdf", "application/pdf", "PDF");
        final String end, mime, label;
        Type(String end, String mime, String label) { this.end = end; this.mime = mime; this.label = label; }
        static Type of(String end) { for (Type one : values()) if (one.end.equals(end.toLowerCase(Locale.ROOT))) return one; return null; }
    }
    static final int MOST = 16;

    final Type type; final String title, text;
    /** False while it is being written, and when the reply ended before the file did. */
    final boolean whole;
    private MadeFile(Type type, String title, String text, boolean whole) { this.type = type; this.title = title; this.text = text; this.whole = whole; }
    String name() { return title + "." + type.end; }
    @Override public boolean equals(Object other) { return other instanceof MadeFile && ((MadeFile) other).type == type && ((MadeFile) other).title.equals(title) && ((MadeFile) other).text.equals(text) && ((MadeFile) other).whole == whole; }
    @Override public int hashCode() { return (type.hashCode() * 31 + title.hashCode()) * 31 + text.hashCode(); }

    /** A stretch of a reply: words, or a file. */
    static final class Piece { final String words; final MadeFile file; private Piece(String words, MadeFile file) { this.words = words; this.file = file; } }

    private static final Pattern OPEN = Pattern.compile("^ {0,3}(`{3,32}|~{3,32})[ \\t]*(xlsx|docx|pptx|pdf)\\b[ \\t]*([^`]*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,32}|~{3,32})[ \\t]*([^`]*)$");

    static boolean in(String reply) {
        if (!reply.contains("```") && !reply.contains("~~~")) return false;
        for (Piece one : split(reply)) if (one.file != null) return true;
        return false;
    }

    static List<Piece> split(String reply) {
        List<Piece> all = new ArrayList<>();
        StringBuilder words = new StringBuilder(), body = null;
        Type type = null; String title = "", fence = "", inner = null;
        int files = 0;
        String[] lines = reply.replace("\r\n", "\n").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher mark = FENCE.matcher(line);
            boolean marked = mark.matches();
            if (body != null) {
                // Code inside a file has fences too. One with a language opens, and the next bare one closes it.
                if (inner != null) { if (marked && mark.group(2).trim().isEmpty() && closes(mark.group(1), inner)) inner = null; }
                else if (marked && mark.group(2).trim().isEmpty() && closes(mark.group(1), fence)) { all.add(new Piece(null, new MadeFile(type, title, body.toString().trim(), true))); body = null; continue; }
                else if (marked && !mark.group(2).trim().isEmpty()) inner = mark.group(1);
                body.append(line).append('\n');
                continue;
            }
            if (inner != null) { if (marked && mark.group(2).trim().isEmpty() && closes(mark.group(1), inner)) inner = null; }
            else if (marked) {
                Matcher open = OPEN.matcher(line);
                if (open.matches() && files < MOST) {
                    if (words.toString().trim().length() > 0) all.add(new Piece(words.toString(), null));
                    words.setLength(0); body = new StringBuilder(); files++;
                    type = Type.of(open.group(2)); fence = open.group(1); title = title(open.group(3), type);
                    continue;
                }
                inner = mark.group(1);
            }
            words.append(line); if (i + 1 < lines.length) words.append('\n');
        }
        if (body != null) all.add(new Piece(null, new MadeFile(type, title, body.toString().trim(), false)));
        else if (words.toString().trim().length() > 0) all.add(new Piece(words.toString(), null));
        return all;
    }
    private static boolean closes(String mark, String open) { return mark.charAt(0) == open.charAt(0) && mark.length() >= open.length(); }

    /** A name that every phone and computer can keep. */
    private static String title(String said, Type type) {
        String name = said.trim().replaceAll("^(?:name|title)[ \\t]*[=:][ \\t]*", "").replaceAll("[\"“”'`]", "").trim().replaceAll("(?i)\\." + type.end + "$", "");
        name = ChatBackup.fileName(name, "");
        return name.equals("Chat") ? type == Type.EXCEL ? "Workbook" : type == Type.SLIDES ? "Slides" : "Document" : name;
    }

    static final class Made { final byte[] bytes; final String said; Made(byte[] bytes, String said) { this.bytes = bytes; this.said = said; } }
    /** Everything but a PDF, which Android draws. Null when there is nothing in it to make this kind of file of. */
    Made make() throws IOException {
        switch (type) {
            case EXCEL: {
                Workbook book = Workbook.read(text, title);
                if (book == null) return null;
                String said = many(book.sheets.size(), "sheet");
                if (book.refused > 0) said += book.refused == 1 ? ", one formula kept as words" : ", " + book.refused + " formulas kept as words";
                return new Made(OfficeFiles.excel(book), said);
            }
            case WORD: { Doc.Draft draft = draft(); return draft.body.isEmpty() && draft.title.isEmpty() ? null : new Made(OfficeFiles.word(draft.title, Doc.read(draft.body)), "Word document"); }
            case SLIDES: { if (text.isEmpty()) return null; List<OfficeFiles.Slide> slides = OfficeFiles.slides(title, text); return new Made(OfficeFiles.slides(slides), many(slides.size(), "slide")); }
            default: throw new IllegalStateException("A PDF is drawn");
        }
    }
    /** The title stands in the file only when the words begin with one, because a letter has none. */
    Doc.Draft draft() { return Doc.answer(text, ""); }

    static String many(int count, String what) { return count == 1 ? "1 " + what : String.format(Locale.US, "%,d %ss", count, what); }
    static String size(int bytes) { return bytes < 1_000_000 ? String.format(Locale.US, "%,d KB", Math.max(1, Math.round(bytes / 1000f))) : String.format(Locale.US, "%.1f MB", bytes / 1_000_000f); }

    private static final String KINDS = "(?:excel|xlsx?|spread ?sheets?|workbooks?|docx?|word (?:doc(?:ument)?s?|files?)|pdfs?|power ?points?|pptx?|slides?|slide ?(?:decks?|shows?)|presentations?)";
    private static final Pattern NAMED = Pattern.compile("(?i)\\b(?:" + KINDS + "|letters?|invoices?|receipts?|resumes?|résumés?|cvs?|flyers?|contracts?|budgets?|checklists?|reports?|documents?|files?|tables?)\\b|\\b(?:in|as|for|to) (?:a )?Word\\b");
    private static final Pattern WANTED = Pattern.compile("(?i)\\b(?:make|create|write|build|prepare|draft|generate|export|give|send|put|turn|save|convert|need|want)\\b(?:(?!\\b(?:of|from|about|in|on|at) (?:this|the|that|these|my|attached)\\b)[^.?!\\n]){0,120}?\\b" + KINDS + "\\b|\\bas (?:an? )?" + KINDS + "\\b|\\bin (?:an? )?(?:excel|word|power ?point)\\b");
    private static final Pattern ASKS = Pattern.compile("(?i)^\\s*(?:how|why|what|who|when|where|which|is|are|does|did|summari[sz]e|explain|read|translate|describe)\\b.*", Pattern.DOTALL);
    /** Whether a message may be about a file, so the model is told how to write one. Being told costs little, not knowing costs the answer. */
    static boolean about(String prompt) { return NAMED.matcher(prompt).find(); }
    /** Whether a message plainly asks for one. */
    static boolean wanted(String prompt) { return !ASKS.matcher(prompt).matches() && WANTED.matcher(prompt).find(); }

    static final String GUIDE = "Files: this app makes real Excel, Word, PowerPoint and PDF files from your answer. When the user asks for a file, or for a document, letter, spreadsheet or slides to keep or send, write each file as its own block, fenced with four backticks. "
            + "The first line holds the type and a short name, like this:\n````xlsx Garden budget\n| Item | Count | Price | Total |\n|---|---|---|---|\n| Soil | 4 | $8.50 | =B2*C2 |\n````\n"
            + "xlsx: one Markdown table for each sheet, under a ## line with the name of the sheet. The header is row 1 and the first column is A. Write everything that is worked out as a formula, never as a number. Known functions: " + Workbook.functions() + ". Other sheets are 'Sheet name'!B2.\n"
            + "docx and pdf: Markdown. Begin with \"# Title\" only if the title should stand on the page; a letter has none. ## and ### are headings. Lists, tables, > and **bold** work. No pictures or HTML.\n"
            + "pptx: every slide begins with \"# \" and its title, then at most five short points or one table.\n"
            + "Outside the blocks write one or two sentences and do not repeat what is in the files. Never say that you cannot make files. To change a file, write its whole block again under the same name. When no file is wanted, answer as usual without a block.\n";
}
