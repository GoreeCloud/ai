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

    @Test public void aWholeProjectComesBackAfterLoss() throws Exception {
        ProjectFiles files = new ProjectFiles(context);
        ChatLibrary chats = new ChatLibrary(context);
        assertTrue("Fresh disposable storage required", chats.list().chats.isEmpty());
        char[] pass = "synthetic passphrase".toCharArray();
        String inside = ChatLibrary.newId(), outside = ChatLibrary.newId();
        try (WorkspaceStore store = new WorkspaceStore(context)) {
            int before = store.projects().size();
            long id = store.create("Synthetic kitchen");
            store.update(id, 0, "Synthetic kitchen", "Plans", "Use metric.", "", "hammer", "#0B5C7A", "system");
            store.saveDraft(id, "Older draft"); store.saveDraft(id, "Newer draft");
            files.add(id, "Sizes.csv", "csv", "north,3.4", true);
            files.add(id, "Notes.txt", "txt", "Later", false);
            chats.save(inside, "Inside", 2000, id, true, ChatLibraryRuntimeTest.history("q", "a"));
            chats.save(outside, "Outside", 1000, ChatLibraryRuntimeTest.history("q", "a"));
            WorkspaceStore.Project project = store.read(id);
            assertTrue(project.uid.matches("[0-9a-f]{32}"));
            java.util.List<ChatBackup.Entry> entries = new java.util.ArrayList<>();
            entries.add(ChatBackup.room(store.archive(project)));
            for (ProjectFiles.Item item : files.list(id).items) entries.add(ChatBackup.paper(item, project.uid, files::text));
            for (ChatLibrary.Summary chat : chats.list().chats) entries.add(ChatBackup.chat(chat, chat.project == id ? project.uid : "", chats::load));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ChatBackup.write(out, pass, entries);
            // Deleting a project keeps its chats. One of them is then lost as well.
            chats.move(inside, 0); chats.remove(outside); files.removeAll(id); store.remove(id);
            assertEquals(0, store.find(project.uid));
            long[] back = {0};
            java.util.List<Object> said = new java.util.ArrayList<>();
            ChatBackup.Sink sink = new ChatBackup.Sink() {
                @Override public void room(ChatBackup.Room room) {
                    long here = store.find(room.uid);
                    said.add(here == 0); back[0] = here == 0 ? store.restore(room) : here;
                }
                @Override public void paper(ChatBackup.Paper paper) throws IOException { said.add(files.restore(back[0], paper, paper.on)); }
                @Override public void chat(ChatLibrary.Summary chat, String room, OpenRouterHistory history) throws IOException {
                    said.add(chats.restore(new ChatLibrary.Summary(chat.id, chat.title, chat.updatedAt, room.isEmpty() ? 0 : back[0], chat.pinned), history, true));
                }
            };
            ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass, sink);
            assertEquals(java.util.Arrays.asList(true, true, true, ChatLibrary.Restored.UPDATED, ChatLibrary.Restored.ADDED), said);
            assertTrue(back[0] > id);
            WorkspaceStore.Project again = store.read(back[0]);
            assertEquals(project.uid, again.uid);
            assertEquals("Use metric.", again.instructions);
            assertEquals("hammer#0B5C7A", again.glyph + again.color);
            assertEquals("Newer draft", store.drafts(back[0]).get(0).text);
            assertEquals("Older draft", store.drafts(back[0]).get(1).text);
            assertFalse(files.list(back[0]).items.get(0).on);
            assertTrue(files.list(back[0]).items.get(1).on);
            assertEquals("north,3.4", files.text(files.list(back[0]).items.get(1)));
            assertEquals(back[0], chats.list().chats.get(0).project);
            assertTrue(chats.list().chats.get(0).pinned);
            assertEquals(0, chats.list().chats.get(1).project);
            // A second restore changes nothing, and never undoes an edit made on this phone.
            store.update(again.id, again.revision, "Renamed here", "", "", "", "house", "#1E6B4A", "system");
            said.clear();
            ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass, sink);
            assertEquals(java.util.Arrays.asList(false, false, false, ChatLibrary.Restored.SAME, ChatLibrary.Restored.SAME), said);
            assertEquals("Renamed here", store.read(back[0]).name);
            assertEquals(before + 1, store.projects().size());
            assertThrows(RuntimeException.class, () -> store.restore(store.archive(store.read(back[0]))));
            assertEquals(before + 1, store.projects().size());
            chats.remove(inside); chats.remove(outside); files.removeAll(back[0]); store.remove(back[0]);
        }
    }

    @Test public void memoryAndTasksComeBackOffAndOnlyOnce() throws Exception {
        char[] pass = "synthetic passphrase".toCharArray();
        String fact = ChatLibrary.newId(), task = ChatLibrary.newId();
        long project = 4_242;
        Schedule daily = new Schedule(Schedule.Repeat.DAILY, 0, 0, null, java.time.LocalTime.of(7, 30));
        try (MemoryStore memory = new MemoryStore(context); TaskStore tasks = new TaskStore(context)) {
            java.util.List<ProjectMemory.Fact> before = memory.facts();
            memory.add(java.util.Collections.singletonList(new ProjectMemory.Fact(fact, ProjectMemory.SHARED, "Synthetic lasting fact", 9)));
            tasks.save(task, "Synthetic task", "What is new?", daily, 0, true, false, true, 1_000);
            tasks.record(task, 2_000, new TaskStore.Result(2_000, TaskStore.State.ANSWERED, "", 0.1, null));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ChatBackup.write(out, pass, java.util.Arrays.asList(ChatBackup.fact(memory.facts().stream().filter(one -> one.id.equals(fact)).findFirst().get(), ""), ChatBackup.task(task, AccountThings.job(tasks.find(task), ""))));
            memory.remove(fact); tasks.remove(task);
            java.util.List<Object> said = new java.util.ArrayList<>();
            java.util.List<ProjectMemory.Fact> here = memory.facts();
            assertEquals(before.size(), here.size());
            ChatBackup.Sink sink = new ChatBackup.Sink() {
                @Override public void chat(ChatLibrary.Summary chat, String room, OpenRouterHistory history) { fail(); }
                @Override public void fact(ProjectMemory.Fact one, String room) throws IOException { said.add(memory.restore(here, new ProjectMemory.Fact(one.id, project, one.words, one.at))); }
                @Override public void task(String id, AccountThings.Job job) { said.add(tasks.restore(id, job, 0, 5_000)); }
            };
            ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass, sink);
            ProjectMemory.Fact again = memory.facts().stream().filter(one -> one.id.equals(fact)).findFirst().get();
            assertEquals("Synthetic lasting fact", again.words); assertEquals(project, again.project); assertEquals(9, again.at);
            TaskStore.Task back = tasks.find(task);
            assertFalse("a restored task asks nothing by itself", back.on); assertFalse(back.asked); assertTrue(back.results.isEmpty());
            assertEquals("Synthetic task", back.title); assertEquals(daily, back.schedule); assertTrue(back.fresh); assertFalse(back.tell);
            // A second time changes nothing, not even one that was turned on meanwhile.
            tasks.turn(task, true, 6_000);
            ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass, sink);
            assertEquals(java.util.Arrays.asList(ProjectMemory.Back.ADD, true, ProjectMemory.Back.HERE, false), said);
            assertTrue(tasks.find(task).on);
            memory.leave(project); tasks.remove(task);
            assertEquals(before.size(), memory.facts().size());
        }
    }

    @Test public void promptsStartWithExamplesAndRestoreWithoutDoubling() throws Exception {
        try (PromptStore store = new PromptStore(context)) {
            java.util.List<PromptStore.Prompt> first = store.list();
            assertEquals("two to start with", 2, first.size());
            assertTrue(first.get(0).pinned);
            // An example of an earlier version goes away, unless somebody made it their own.
            PromptStore.Prompt kind = new PromptStore.Prompt(String.format("%032x", 3), "Kind reply", "Write a warm reply to this message in two or three sentences:\n[message]", "Writing", false);
            PromptStore.Prompt bug = new PromptStore.Prompt(String.format("%032x", 10), "Find the bug", "Find what is wrong in this code:\n[code]", "Code", false);
            store.save(kind); store.save(bug);
            try (PromptStore again = new PromptStore(context)) { assertEquals(3, again.list().size()); assertTrue(again.list().stream().anyMatch(p -> p.uid.equals(bug.uid))); }
            store.remove(bug.uid);
            PromptStore.Prompt mine = new PromptStore.Prompt(ChatLibrary.newId(), "Synthetic prompt", "Say [this]", "Work", false);
            store.save(mine);
            store.save(new PromptStore.Prompt(mine.uid, "Synthetic prompt two", "Say [that]", "Work", true));
            assertEquals(first.size() + 1, store.list().size());
            assertFalse("A prompt on this phone is left alone", store.restore(mine));
            store.remove(mine.uid);
            assertTrue(store.restore(mine));
            assertEquals("Say [this]", store.list().stream().filter(p -> p.uid.equals(mine.uid)).findFirst().get().words);
            store.remove(mine.uid);
            assertFalse(store.restore(first.get(0)));
            assertEquals(first.size(), store.list().size());
        }
        RouterLog log = new RouterLog(context);
        log.write(java.util.Collections.singletonList(new SmartRouter.Entry(5, SmartRouter.Kind.BUILD, SmartRouter.Level.STRONG, "a/b", 0.5, SmartRouter.Outcome.LIKED)));
        assertEquals(SmartRouter.Outcome.LIKED, new RouterLog(context).read().get(0).outcome);
        log.clear();
        assertTrue(new RouterLog(context).read().isEmpty());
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
