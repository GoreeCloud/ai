package com.goreecloud.ai.preview;

import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.content.PdfPageTextContent;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.util.Xml;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.xmlpull.v1.XmlPullParser;

/**
 * Reads only the words out of a chosen file, on this phone. Pictures, macros and links are ignored and
 * nothing in the file is run. The original file is never kept or changed.
 */
final class FileText {
    static final int MAX_INPUT = 20 * 1024 * 1024, MAX_TEXT = 1024 * 1024;
    /** Its message is written for the person. */
    static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;
        Refused(String message) { super(message); }
    }
    final String text, kind;
    private FileText(String text, String kind) { this.text = text; this.kind = kind; }

    static byte[] all(InputStream source) throws IOException { return bounded(source, MAX_INPUT, "That file is larger than 20 MB."); }
    static boolean isPdf(byte[] bytes) { return starts(bytes, "%PDF-"); }

    static FileText read(InputStream source, String name) throws IOException { return read(all(source), name); }

    static FileText read(byte[] bytes, String name) throws IOException {
        FileText result;
        if (isPdf(bytes)) result = new FileText(clean(pdf(bytes)), "pdf");
        else if (starts(bytes, "PK\u0003\u0004")) result = new FileText(clean(word(bytes)), "doc");
        else result = new FileText(plain(bytes), kind(name));
        if (result.text.trim().isEmpty()) throw new Refused(result.kind.equals("pdf")
                ? "No words were found. It may be a scan. Send photos of its pages instead." : "That file has no words in it.");
        if (result.text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT) throw new Refused("That file has too many words to keep here.");
        return result;
    }

    static String kind(String name) {
        String end = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (end) {
            case "md": case "markdown": return "md";
            case "csv": case "tsv": return "csv";
            case "c": case "cc": case "cpp": case "cs": case "css": case "go": case "h": case "html": case "htm": case "ini":
            case "java": case "js": case "json": case "kt": case "kts": case "lua": case "php": case "py": case "rb": case "rs":
            case "sh": case "sql": case "swift": case "toml": case "ts": case "tsx": case "xml": case "yaml": case "yml": return "code";
            default: return "txt";
        }
    }

    /** Text must decode exactly. A file that is not really text is refused, never guessed at. */
    static String plain(byte[] bytes) throws Refused {
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException other) { throw new Refused("This kind of file cannot be read. Use text, Word, PDF or code."); }
        if (text.indexOf('\0') >= 0) throw new Refused("This kind of file cannot be read. Use text, Word, PDF or code.");
        return clean(text);
    }

    /** Line ends and layout marks become plain ones. Other control characters carry no words, so they go. */
    static String clean(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\uFEFF' && i == 0) continue;
            if (c == '\r') { if (i + 1 >= text.length() || text.charAt(i + 1) != '\n') out.append('\n'); }
            else if (c == '\f' || c == '\u000B' || c == '\u0085') out.append('\n');
            else if (c == '\n' || c == '\t' || !Character.isISOControl(c)) {
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) out.append(c).append(text.charAt(++i));
                } else if (!Character.isLowSurrogate(c)) out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean starts(byte[] bytes, String magic) {
        if (bytes.length < magic.length()) return false;
        for (int i = 0; i < magic.length(); i++) if (bytes[i] != (byte) magic.charAt(i)) return false;
        return true;
    }

    private static byte[] bounded(InputStream source, int limit, String refusal) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16_384];
        for (int n; (n = source.read(buffer)) >= 0; ) {
            if (out.size() + n > limit) throw new Refused(refusal);
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static String word(byte[] bytes) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int seen = 0;
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null && seen < 4_096; seen++)
                if (entry.getName().equals("word/document.xml"))
                    return wordText(bounded(zip, MAX_INPUT, "That Word file is too large to read."));
        } catch (Refused refused) { throw refused; }
        catch (Exception damaged) { throw new Refused("That file is damaged, so it could not be read."); }
        throw new Refused("This kind of file cannot be read. Use text, Word, PDF or code.");
    }

    private static String wordText(byte[] xml) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(xml), "UTF-8");
        StringBuilder out = new StringBuilder();
        boolean words = false;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event == XmlPullParser.START_TAG) switch (parser.getName()) {
                case "t": words = true; break;
                case "tab": out.append('\t'); break;
                case "br": case "cr": out.append('\n'); break;
                default: break;
            } else if (event == XmlPullParser.END_TAG) switch (parser.getName()) {
                case "t": words = false; break;
                case "p": case "tr": out.append('\n'); break;
                case "tc": if (out.length() > 0 && out.charAt(out.length() - 1) == '\n') out.setLength(out.length() - 1); out.append('\t'); break;
                default: break;
            } else if (event == XmlPullParser.TEXT && words) out.append(parser.getText());
            if (out.length() > MAX_TEXT) throw new Refused("That file has too many words to keep here.");
        }
        return out.toString();
    }

    /** Android's own reader, from memory, so an unencrypted copy never touches storage. */
    private static String pdf(byte[] bytes) throws IOException {
        if (Build.VERSION.SDK_INT < 35) throw new Refused("Reading a PDF needs Android 15 or newer. Text and Word files work.");
        StringBuilder out = new StringBuilder();
        FileDescriptor memory = null;
        try {
            memory = Os.memfd_create("pdf", 0);
            for (int at = 0; at < bytes.length; ) at += Os.write(memory, bytes, at, bytes.length - at);
            Os.lseek(memory, 0, OsConstants.SEEK_SET);
            try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(memory); PdfRenderer pdf = new PdfRenderer(file)) {
                for (int i = 0; i < pdf.getPageCount(); i++) {
                    try (PdfRenderer.Page page = pdf.openPage(i)) {
                        for (PdfPageTextContent part : page.getTextContents()) out.append(part.getText()).append('\n');
                    }
                    if (out.length() > MAX_TEXT) throw new Refused("That PDF has too many words to keep here.");
                }
            }
        } catch (SecurityException locked) { throw new Refused("That PDF is locked with a password."); }
        catch (Refused refused) { throw refused; }
        catch (Exception damaged) { throw new Refused("That PDF could not be read."); }
        finally { if (memory != null) try { Os.close(memory); } catch (android.system.ErrnoException ignored) { } }
        return out.toString();
    }
}
