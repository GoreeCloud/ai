package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

/** Real Keystore and file round trips with synthetic text on a disposable device. */
public final class ChatLibraryRuntimeTest {
    static OpenRouterHistory history(String... pairs) {
        OpenRouterHistory h = OpenRouterHistory.empty();
        for (int i = 0; i < pairs.length; i += 2)
            h = h.appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, pairs[i], pairs[i + 1], null));
        return h;
    }

    @Test public void chatsStayEncryptedSeparateAndRecoverable() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = new File(context.getNoBackupFilesDir(), "gcai.connected.chats.v1");
        ChatLibrary library = new ChatLibrary(context);
        assertTrue("Fresh disposable library required", library.list().chats.isEmpty());
        String a = ChatLibrary.newId(), b = ChatLibrary.newId();
        assertNotEquals(a, b);
        library.save(a, "Alpha synthetic title", 1000, history("Alpha question", "Alpha answer"));
        library.save(b, "Beta synthetic title", 2000, history("Beta question", "Beta answer"));

        ChatLibrary reopened = new ChatLibrary(context);
        assertEquals(b, reopened.list().chats.get(0).id);
        assertEquals("Alpha synthetic title", reopened.list().chats.get(1).title);
        assertEquals("Alpha answer", reopened.load(a).exchanges().get(0).reply);
        File fileA = new File(directory, a + ".bin"), fileB = new File(directory, b + ".bin");
        String raw = new String(Files.readAllBytes(fileA.toPath()), StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("synthetic") || raw.contains("Alpha"));

        // Continuing a chat replaces only that chat and moves it to the top.
        reopened.save(a, "Alpha synthetic title", 3000, history("Alpha question", "Alpha answer", "More", "Second answer"));
        assertEquals(a, reopened.list().chats.get(0).id);
        assertEquals(2, reopened.load(a).exchanges().size());
        assertEquals("Beta answer", reopened.load(b).exchanges().get(0).reply);
        assertEquals("Renamed", reopened.rename(b, "Renamed").title);
        assertEquals(2000, reopened.list().chats.get(1).updatedAt);
        assertEquals("Beta answer", reopened.load(b).exchanges().get(0).reply);
        assertThrows(IllegalArgumentException.class, () -> reopened.rename(b, "two\nlines"));
        assertThrows(IllegalArgumentException.class, () -> reopened.load("../escape"));
        assertThrows(IOException.class, () -> reopened.load(ChatLibrary.newId()));

        // A swapped or damaged file is refused, counted, preserved, and does not hide the rest.
        byte[] good = Files.readAllBytes(fileB.toPath());
        Files.write(fileB.toPath(), Files.readAllBytes(fileA.toPath()));
        assertThrows(IOException.class, () -> reopened.load(b));
        assertEquals(1, reopened.list().unreadable);
        assertEquals(1, reopened.list().chats.size());
        byte[] tampered = good.clone();
        tampered[tampered.length - 1] ^= 1;
        Files.write(fileB.toPath(), tampered);
        assertThrows(IOException.class, () -> reopened.load(b));
        assertArrayEquals(tampered, Files.readAllBytes(fileB.toPath()));
        Files.write(fileB.toPath(), good);
        assertEquals("Beta answer", reopened.load(b).exchanges().get(0).reply);

        // The largest saved chat round-trips.
        OpenRouterHistory large = OpenRouterHistory.empty();
        while (!large.full()) large = large.appendNext(new LocalTurnController.Snapshot(1,
                LocalTurnController.Phase.COMPLETE, "q", "x".repeat(60_000), null));
        reopened.save(b, "Large", 4000, large);
        assertEquals(large.exchanges().size(), reopened.load(b).exchanges().size());

        // The older single slot moves in once, and only then is the original removed.
        OpenRouterArchiveStore old = new OpenRouterArchiveStore(context);
        assertNull(old.revision());
        old.save(history("Legacy question", "Legacy answer"), null);
        reopened.importSingle(old, 5000);
        assertNull(old.revision());
        assertEquals("Legacy question", reopened.list().chats.get(0).title);
        assertEquals("Legacy answer", reopened.load(ChatLibrary.IMPORTED).exchanges().get(0).reply);
        reopened.importSingle(old, 6000);
        assertEquals(3, reopened.list().chats.size());

        reopened.remove(a); reopened.remove(b);
        assertEquals(1, reopened.list().chats.size());
        reopened.remove(ChatLibrary.IMPORTED);
        assertTrue(new ChatLibrary(context).list().chats.isEmpty());
        assertThrows(IOException.class, () -> reopened.load(a));
    }
}
