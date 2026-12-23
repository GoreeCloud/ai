package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/** Real Keystore, storage and Android document readers. Fresh disposable installation only. */
public final class ProjectFilesRuntimeTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void filesAreSealedSwitchedAndKeptApart() throws Exception {
        ProjectFiles files = new ProjectFiles(context);
        assertTrue("Fresh disposable storage required", files.list(1).items.isEmpty());
        ProjectFiles.Item plan = files.add(1, "Storage plan.md", "md", "Synthetic secret words", true);
        files.add(1, "alpha.txt", "txt", "Second", false);
        files.add(12, "Other project.txt", "txt", "Elsewhere", true);
        ProjectFiles.Listing listing = new ProjectFiles(context).list(1);
        assertEquals(2, listing.items.size());
        assertEquals("alpha.txt", listing.items.get(0).name);
        assertEquals("Synthetic secret words", files.text(listing.items.get(1)));
        assertFalse(files.turn(plan, false).on);
        assertEquals("Synthetic secret words", files.text(files.list(1).items.get(1)));
        assertFalse(files.list(1).items.get(1).on);
        // Nothing readable is left on storage, not even the name.
        File folder = new File(context.getNoBackupFilesDir(), ProjectFiles.ALIAS);
        for (File file : folder.listFiles()) {
            String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            assertFalse(raw.contains("Synthetic") || raw.contains("Storage plan"));
        }
        // A file moved under another project's name does not open there.
        File mine = new File(folder, "1-" + plan.id + ".bin"), stolen = new File(folder, "12-" + plan.id + ".bin");
        Files.copy(mine.toPath(), stolen.toPath());
        assertEquals(1, files.list(12).unreadable);
        assertEquals(1, files.list(12).items.size());
        files.removeUnreadable(12);
        assertEquals(0, files.list(12).unreadable);
        assertEquals(1, files.list(12).items.size());
        assertThrows(IllegalArgumentException.class, () -> files.add(0, "a", "txt", "b", true));
        assertThrows(IllegalArgumentException.class, () -> files.add(1, "a", "exe", "b", true));
        files.removeAll(1);
        assertTrue(files.list(1).items.isEmpty());
        assertEquals("Elsewhere", files.text(files.list(12).items.get(0)));
        files.removeAll(12);
        assertThrows(IOException.class, () -> files.text(plan));
    }

    @Test public void wordsComeOutOfWordAndPdfFiles() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml")); zip.write("<Types/>".getBytes()); zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>"
                    + "<w:p><w:r><w:t>Keep three</w:t></w:r><w:r><w:t xml:space=\"preserve\"> copies &amp; test</w:t></w:r></w:p>"
                    + "<w:p><w:r><w:instrText>HIDDEN FIELD</w:instrText></w:r><w:r><w:t>One</w:t><w:tab/><w:t>Two</w:t></w:r></w:p>"
                    + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
                    + "</w:body></w:document>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        FileText word = FileText.read(new ByteArrayInputStream(out.toByteArray()), "notes.docx");
        assertEquals("doc", word.kind);
        assertEquals("Keep three copies & test\nOne\tTwo\nA\tB\t\n", word.text);
        assertThrows(FileText.Refused.class, () -> FileText.read(new ByteArrayInputStream("%PDF-1.7 broken".getBytes()), "bad.pdf"));

        PdfDocument document = new PdfDocument();
        for (String line : new String[]{"Synthetic first page", "Synthetic second page"}) {
            PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(400, 400, document.getPages().size() + 1).create());
            Paint paint = new Paint(); paint.setTextSize(20);
            page.getCanvas().drawText(line, 40, 80, paint);
            document.finishPage(page);
        }
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        document.writeTo(pdf); document.close();
        FileText read = FileText.read(new ByteArrayInputStream(pdf.toByteArray()), "manual.pdf");
        assertEquals("pdf", read.kind);
        assertTrue(read.text, read.text.contains("Synthetic first page") && read.text.contains("Synthetic second page"));
    }
}
