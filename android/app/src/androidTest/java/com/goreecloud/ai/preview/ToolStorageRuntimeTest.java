package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Permissions, access keys and documents on real Android storage. Synthetic data only. */
public final class ToolStorageRuntimeTest {
    private Context context;
    @Before public void start() { context = InstrumentationRegistry.getInstrumentation().getTargetContext(); clear(); }
    @After public void clear() {
        context.deleteDatabase(McpToolStore.DATABASE);
        for (String place : new String[]{McpKeys.ALIAS, DocStore.ALIAS}) {
            File[] all = new File(context.getNoBackupFilesDir(), place).listFiles();
            if (all != null) for (File one : all) assertTrue(one.delete());
        }
    }
    private static McpTool tool(String name, String about) { return new McpTool(name, null, about, "{\"type\":\"object\"}", false); }
    private static McpClient.Listing offers(McpTool... tools) { return new McpClient.Listing(Arrays.asList(tools), 0, false); }

    @Test public void decisionsLastAndNeverMoveToAnotherTool() {
        try (McpToolStore store = new McpToolStore(context)) {
            assertFalse(store.read(5).on);
            store.turn(5, true);
            store.offered(5, offers(tool("add", "Adds"), tool("wipe", "Deletes")), 1_000);
            assertEquals(McpTool.Permission.ASK, store.read(5).find("add").permission);
            assertTrue(store.allow(5, tool("add", "Adds"), McpTool.Permission.ALWAYS));
            assertTrue(store.allow(5, tool("wipe", "Deletes"), McpTool.Permission.NEVER));
            // A choice made while looking at an older description does not count for the new one.
            assertFalse(store.allow(5, tool("add", "Something else"), McpTool.Permission.ALWAYS));
        }
        try (McpToolStore store = new McpToolStore(context)) {
            assertTrue(store.read(5).on);
            assertEquals(McpTool.Permission.ALWAYS, store.read(5).find("add").permission);
            store.offered(5, offers(tool("add", "Adds and emails it"), tool("wipe", "Deletes all")), 2_000);
            assertEquals(McpTool.Permission.ASK, store.read(5).find("add").permission); assertTrue(store.read(5).find("add").changed);
            assertEquals(McpTool.Permission.NEVER, store.read(5).find("wipe").permission);
            store.problem(5, "It is not answering."); assertEquals(2, store.read(5).tools.size());
            store.turn(6, true); assertTrue(store.read(6).tools.isEmpty());
            try { store.start(5, McpTool.Permission.ALWAYS); fail(); } catch (IllegalArgumentException expected) { }
            store.remove(5); assertFalse(store.read(5).on); assertTrue(store.read(5).tools.isEmpty());
        }
    }

    @Test public void oneChoiceForManyToolsLeavesNeverAndWhatChangedAlone() {
        try (McpToolStore store = new McpToolStore(context)) {
            store.offered(8, offers(tool("add", "Adds"), tool("wipe", "Deletes"), tool("send", "Sends")), 1_000);
            store.allow(8, tool("wipe", "Deletes"), McpTool.Permission.NEVER);
            java.util.Map<McpTool, McpTool.Permission> all = new java.util.HashMap<>();
            all.put(tool("add", "Adds"), McpTool.Permission.ALWAYS); all.put(tool("wipe", "Deletes"), McpTool.Permission.ALWAYS); all.put(tool("send", "Sends something else"), McpTool.Permission.ALWAYS);
            store.allow(8, all);
            assertEquals(McpTool.Permission.ALWAYS, store.read(8).find("add").permission); assertEquals(McpTool.Permission.NEVER, store.read(8).find("wipe").permission);
            assertEquals("not as the person saw it", McpTool.Permission.ASK, store.read(8).find("send").permission);
            all.put(tool("add", "Adds"), McpTool.Permission.NEVER); try { store.allow(8, all); fail(); } catch (IllegalArgumentException expected) { }
            assertEquals("all or none", McpTool.Permission.ALWAYS, store.read(8).find("add").permission);
        }
    }

    @Test public void accessKeysStayWithTheirServerAndAddress() throws Exception {
        McpKeys keys = new McpKeys(context);
        char[] mine = "synthetic-access-value".toCharArray();
        keys.put(3, "https://one.example/mcp", mine);
        assertEquals("Cleared after saving", '\0', mine[0]);
        assertEquals("synthetic-access-value", new String(keys.get(3, "https://one.example/mcp")));
        File file = new File(new File(context.getNoBackupFilesDir(), McpKeys.ALIAS), "3.bin");
        assertFalse(new String(Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.ISO_8859_1).contains("synthetic"));
        try { keys.get(3, "https://two.example/mcp"); fail(); } catch (IOException expected) { }
        assertTrue(file.renameTo(new File(file.getParentFile(), "4.bin")));
        try { keys.get(4, "https://one.example/mcp"); fail(); } catch (IOException expected) { }
        keys.keepOnly(Collections.singleton(9L)); assertFalse(keys.has(4));
    }

    @Test public void documentsAreSealedAndDamageIsNoticed() throws Exception {
        DocStore store = new DocStore(context);
        String first = DocStore.newId(), second = DocStore.newId();
        store.put(new DocStore.Saved(first, "Tile order", "- [ ] Measure\n- [x] Buy \u00e9\ud83d\ude00", 10));
        store.put(new DocStore.Saved(second, "", "", 20));
        DocStore.Listing found = new DocStore(context).list();
        assertEquals(2, found.documents.size()); assertEquals("Untitled document", found.documents.get(0).title);
        assertEquals("- [ ] Measure\n- [x] Buy \u00e9\ud83d\ude00", found.documents.get(1).body);
        assertFalse(store.restore(new DocStore.Saved(first, "Other", "Other", 99))); assertEquals("Tile order", store.get(first).title);
        File folder = new File(context.getNoBackupFilesDir(), DocStore.ALIAS), file = new File(folder, first + ".bin");
        byte[] bytes = Files.readAllBytes(file.toPath());
        assertFalse(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("Measure"));
        bytes[bytes.length / 2] ^= 1; Files.write(file.toPath(), bytes);
        assertEquals(1, store.list().unreadable); assertEquals(1, store.list().documents.size());
        store.remove(second); assertFalse(store.has(second));
    }
}
