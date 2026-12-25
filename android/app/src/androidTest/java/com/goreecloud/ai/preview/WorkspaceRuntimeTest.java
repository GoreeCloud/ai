package com.goreecloud.ai.preview;

import android.content.Context;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real SQLite fixture. Never run against an existing workspace database. */
public final class WorkspaceRuntimeTest {
    @Test public void freshWorkspacePersistsAndRejectsCrossProjectChanges() {
        assertLocalGatewayFrames();
        assertBoundGatewayTurn();
        assertCancelDuringGatewayRead();
        assertQualificationRequest();
        assertExplicitQualificationHistory();
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Inflate the installed manifest icon, including the themed layer on API 33+.
        Drawable launcherIcon = context.getApplicationInfo().loadIcon(context.getPackageManager());
        assertTrue(launcherIcon instanceof AdaptiveIconDrawable);
        AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) launcherIcon;
        assertNotNull(adaptive.getBackground());
        assertNotNull(adaptive.getForeground());
        if (Build.VERSION.SDK_INT >= 33) {
            assertNotNull(adaptive.getMonochrome());
        }
        assertFalse("Requires a fresh disposable app installation",
                context.getDatabasePath("workspace.db").exists());
        long alpha, beta, draft;
        try (WorkspaceStore store = new WorkspaceStore(context)) {
            assertTrue(store.projects().isEmpty());
            alpha = store.create("QA Alpha");
            beta = store.create("QA Beta");
            for (int i = 1; i <= 7; i++) store.create("QA Fixture " + i);
            store.update(alpha, 0, "QA Alpha", "Synthetic description",
                    "Synthetic instructions", "local-test-model", "brain", "#224466", "dark");
            store.update(beta, 0, "QA Beta", "Alpha reference only", "", "", "book", "#668844", "light");
            assertThrows(IllegalArgumentException.class, () ->
                    store.update(alpha, 0, "Stale", "", "", "", "folder", "#123456", "system"));
            store.saveDraft(alpha, "Synthetic Alpha draft");
            store.saveDraft(beta, "Synthetic Beta draft");
            draft = store.drafts(alpha).get(0).id;
            assertThrows(IllegalArgumentException.class, () -> store.removeDraft(beta, draft));
            assertThrows(IllegalArgumentException.class, () -> store.saveDraft(alpha, " "));
            assertThrows(IllegalArgumentException.class, () -> store.saveDraft(Long.MAX_VALUE, "No such project"));
            assertThrows(IllegalArgumentException.class, () ->
                    store.updateDraft(beta, draft, "Synthetic Alpha draft", "Cross-project edit"));
            assertThrows(IllegalArgumentException.class, () ->
                    store.updateDraft(alpha, draft, "Synthetic Alpha draft", " "));
            store.updateDraft(alpha, draft, "Synthetic Alpha draft", "Edited Alpha draft");
            assertThrows(IllegalArgumentException.class, () ->
                    store.updateDraft(alpha, draft, "Synthetic Alpha draft", "Stale edit"));
            assertEquals(1, store.drafts(alpha).size());
            assertEquals(draft, store.drafts(alpha).get(0).id);
            assertEquals("Edited Alpha draft", store.drafts(alpha).get(0).text);
            assertEquals("Synthetic Beta draft", store.drafts(beta).get(0).text);
        }
        try (WorkspaceStore reopened = new WorkspaceStore(context)) {
            assertEquals(9, reopened.projects().size());
            assertEquals(1, reopened.read(alpha).revision);
            assertEquals("Synthetic instructions", reopened.read(alpha).instructions);
            assertEquals("local-test-model", reopened.read(alpha).model);
            assertEquals("brain", reopened.read(alpha).glyph);
            assertEquals("#224466", reopened.read(alpha).color);
            assertEquals("dark", reopened.read(alpha).theme);
            assertEquals("", reopened.read(beta).instructions);
            assertEquals("light", reopened.read(beta).theme);
            assertEquals("Edited Alpha draft", reopened.drafts(alpha).get(0).text);
            reopened.removeDraft(alpha, draft);
            assertTrue(reopened.drafts(alpha).isEmpty());
            // Removing a project takes its drafts with it and leaves the others alone. A removed ID is never reused.
            long gone = reopened.create("QA Removed");
            reopened.saveDraft(gone, "Synthetic removed draft");
            reopened.remove(gone);
            assertThrows(IllegalArgumentException.class, () -> reopened.read(gone));
            assertThrows(IllegalArgumentException.class, () -> reopened.remove(gone));
            assertEquals("Synthetic Beta draft", reopened.drafts(beta).get(0).text);
            long later = reopened.create("QA Later");
            assertTrue(later > gone && reopened.drafts(later).isEmpty());
            reopened.remove(later);
            assertEquals("Synthetic Beta draft", reopened.drafts(beta).get(0).text);
        }
        assertEncryptedTranscript(context);
        OpenRouterKeyVault vault = new OpenRouterKeyVault(context);
        assertFalse(vault.configured(0));
        assertFalse(vault.configured(alpha));
        byte[] fixture = "gcai-test-SyntheticFixtureOne".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] replacement = "gcai-test-SyntheticFixtureTwo".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        try {
            assertThrows(IllegalArgumentException.class, () -> vault.saveFixture(0, "not-a-real-provider-key".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            vault.saveFixture(0, fixture);
            assertTrue(vault.configured(0));
            assertFalse(vault.configured(alpha));
            vault.saveFixture(alpha, replacement);
            assertTrue(vault.configured(alpha));
            vault.saveFixture(0, replacement);
            assertTrue(new OpenRouterKeyVault(context).configured(0));
            java.io.File encrypted = new java.io.File(context.getNoBackupFilesDir(), "gcai.preview.openrouter.fixture.v1.0.bin");
            try {
                byte[] raw = java.nio.file.Files.readAllBytes(encrypted.toPath());
                assertFalse(new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1).contains("SyntheticFixture"));
            } catch (java.io.IOException e) { throw new AssertionError("Encrypted fixture readback failed"); }
            vault.remove(0);
            assertFalse(vault.configured(0));
            assertTrue(vault.configured(alpha));
            vault.remove(alpha);
            assertFalse(vault.configured(alpha));
        } finally {
            java.util.Arrays.fill(fixture, (byte) 0);
            java.util.Arrays.fill(replacement, (byte) 0);
        }
        // Live custody round trip with a synthetic value. The offline build's own entry point refuses it.
        assertThrows(IllegalStateException.class, () -> OpenRouterKeyVault.live(context));
        OpenRouterKeyVault live = new OpenRouterKeyVault(context, true);
        byte[] synthetic = "sk-or-v1-SyntheticOnlyNotARealKey0123".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertFalse(live.configured(0));
        assertThrows(IllegalStateException.class, () -> live.open(0));
        assertThrows(IllegalArgumentException.class, () -> live.save(0, "gcai-test-SyntheticFixtureOne".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> vault.saveFixture(0, synthetic));
        live.save(0, synthetic);
        assertTrue(new OpenRouterKeyVault(context, true).configured(0));
        assertFalse(vault.configured(0));
        assertEquals("sk-or-v1-SyntheticOnlyNotARealKey0123", new String(live.open(0)));
        try {
            byte[] raw = java.nio.file.Files.readAllBytes(new java.io.File(context.getNoBackupFilesDir(),
                    "gcai.connected.openrouter.key.v1.0.bin").toPath());
            assertFalse(new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1).contains("SyntheticOnly"));
        } catch (java.io.IOException e) { throw new AssertionError("Encrypted key readback failed"); }
        live.remove(0);
        assertFalse(live.configured(0));
        assertThrows(IllegalStateException.class, () -> live.open(0));
        assertFalse(context.getDatabasePath(McpDefinitionStore.DATABASE).exists());
        long mcpId;
        try (WorkspaceStore projects = new WorkspaceStore(context);
             McpDefinitionStore mcp = new McpDefinitionStore(context, projects)) {
            mcp.add(McpDefinitionStore.PERSONAL, 0, "Personal synthetic", "https://example.invalid/mcp", "general");
            mcp.add(alpha, 0, "Alpha synthetic", "https://example.invalid/alpha", "search");
            mcpId = mcp.list(alpha).definitions.get(0).id;
            assertTrue(mcp.list(beta).definitions.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> mcp.remove(beta, 0, mcpId));
            assertThrows(IllegalArgumentException.class, () -> mcp.add(alpha, 0, "Stale", "https://example.invalid", "general"));
            assertThrows(IllegalArgumentException.class, () -> mcp.add(alpha, 1, "Alpha synthetic", "https://example.invalid", "general"));
            assertThrows(IllegalArgumentException.class, () -> mcp.list(Long.MAX_VALUE));
            assertEquals(1L, mcp.list(alpha).revision);
            assertEquals(0L, mcp.list(beta).revision);
        }
        try (WorkspaceStore projects = new WorkspaceStore(context);
             McpDefinitionStore mcp = new McpDefinitionStore(context, projects)) {
            assertEquals("Alpha synthetic", mcp.list(alpha).definitions.get(0).label);
            assertEquals("Personal synthetic", mcp.list(0).definitions.get(0).label);
            mcp.remove(alpha, 1, mcpId);
            assertTrue(mcp.list(alpha).definitions.isEmpty());
            assertEquals(2L, mcp.list(alpha).revision);
            assertEquals(1, mcp.list(0).definitions.size());
        }
        assertFalse(context.getDatabasePath(PersonalDraftStore.DATABASE).exists());
        long personal;
        try (PersonalDraftStore store = new PersonalDraftStore(context)) {
            assertTrue(store.drafts().isEmpty());
            personal = store.save("Independent synthetic draft");
            assertEquals(0L, store.drafts().get(0).revision);
            assertThrows(IllegalArgumentException.class, () -> store.save(" "));
            store.update(personal, 0L, "Updated independent draft");
            assertThrows(IllegalArgumentException.class, () -> store.update(personal, 0L, "Stale write"));
            assertThrows(IllegalArgumentException.class, () -> store.remove(personal, 0L));
            assertThrows(IllegalArgumentException.class, () -> store.remove(Long.MAX_VALUE, 1L));
        }
        try (PersonalDraftStore reopened = new PersonalDraftStore(context);
             WorkspaceStore projects = new WorkspaceStore(context)) {
            assertEquals(1, reopened.drafts().size());
            assertEquals("Updated independent draft", reopened.drafts().get(0).text);
            assertEquals(1L, reopened.drafts().get(0).revision);
            assertTrue(projects.drafts(alpha).isEmpty());
            assertEquals("Synthetic Beta draft", projects.drafts(beta).get(0).text);
            reopened.remove(personal, 1L);
            assertTrue(reopened.drafts().isEmpty());
            assertEquals("Synthetic Beta draft", projects.drafts(beta).get(0).text);
        }
    }

    private static void assertEncryptedTranscript(Context context) {
        OpenRouterArchiveStore store = new OpenRouterArchiveStore(context);
        try {
            assertNull("Fresh disposable archive required", store.revision());
            OpenRouterHistory first = OpenRouterHistory.empty().append(
                    new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE,
                            "Synthetic Archive Prompt", "Synthetic Archive Reply", null));
            store.save(first, null);
            String revision = store.revision();
            assertNotNull(revision);
            OpenRouterArchiveStore reopened = new OpenRouterArchiveStore(context);
            assertEquals("Synthetic Archive Reply", reopened.load(revision).exchanges().get(0).reply);
            assertThrows(java.io.IOException.class, () -> reopened.save(first, null));
            assertThrows(java.io.IOException.class, () -> reopened.remove("stale"));
            java.io.File encrypted = new java.io.File(context.getNoBackupFilesDir(),
                    "gcai.connected.personal.transcript.v1.bin");
            byte[] bytes = java.nio.file.Files.readAllBytes(encrypted.toPath());
            assertFalse(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("Synthetic Archive"));
            OpenRouterHistory second = first.appendNext(new LocalTurnController.Snapshot(1,
                    LocalTurnController.Phase.COMPLETE, "Follow-up", "New reply", null));
            reopened.save(second, revision);
            String updated = reopened.revision();
            assertNotEquals(revision, updated);
            assertThrows(java.io.IOException.class, () -> reopened.load(revision));
            assertEquals(2, reopened.load(updated).exchanges().size());
            bytes = java.nio.file.Files.readAllBytes(encrypted.toPath());
            bytes[bytes.length - 1] ^= 1;
            java.nio.file.Files.write(encrypted.toPath(), bytes);
            String corrupt = reopened.revision();
            assertThrows(java.io.IOException.class, () -> reopened.load(corrupt));
            assertThrows(java.io.IOException.class, () -> reopened.save(first, corrupt));
            assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(encrypted.toPath()));
            reopened.remove(corrupt);
            assertNull(reopened.revision());
        } catch (java.io.IOException error) {
            throw new AssertionError("Encrypted transcript fixture failed");
        }
    }

    private static void assertLocalGatewayFrames() {
        String chunk = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hello\"},\"finish_reason\":null}]}\n\n";
        String stop = "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
        String done = "data: [DONE]\n\n";
        StringBuilder text = new StringBuilder();
        assertEquals(LocalGatewayReply.Result.COMPLETE, LocalGatewayReply.read(
                new java.io.StringReader(chunk + stop + done), () -> false, delta -> {
                    text.append(delta);
                    return true;
                }));
        assertEquals("hello", text.toString());
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, LocalGatewayReply.read(
                new java.io.StringReader(chunk + done), () -> false, delta -> true));
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, LocalGatewayReply.read(
                new java.io.StringReader(chunk + stop), () -> false, delta -> true));
        assertEquals(LocalGatewayReply.Result.INVALID_REPLY, LocalGatewayReply.read(
                new java.io.StringReader(stop + chunk + done), () -> false, delta -> {
                    fail("No text may follow stop");
                    return true;
                }));
        for (String malformed : new String[]{
                chunk.replace("\"index\":0", "\"index\":0,\"index\":0"),
                chunk.replace("\"index\":0", "\"index\":\"0\""),
                chunk.replace("\"content\":\"hello\"", "\"content\":null"),
                chunk.replace("\"finish_reason\":null", "\"finish_reason\":\"length\""),
                chunk.replace("\"hello\"", "\"hello\",\"content\":\"duplicate\"")}) {
            assertEquals(LocalGatewayReply.Result.INVALID_REPLY, LocalGatewayReply.read(
                    new java.io.StringReader(malformed + stop + done), () -> false, delta -> {
                        fail("Malformed frames must not emit text");
                        return true;
                    }));
        }
        String supplementary = chunk.replace("hello", "Hello \\uD83D\\uDE00");
        text.setLength(0);
        assertEquals(LocalGatewayReply.Result.COMPLETE, LocalGatewayReply.read(
                new java.io.StringReader(supplementary + stop + done), () -> false, delta -> {
                    text.append(delta);
                    return true;
                }));
        assertEquals("Hello \uD83D\uDE00", text.toString());
        for (String invalid : new String[]{"\\uD83D", "\\uDE00", "\\uDE00\\uD83D", "\\uD83Dhello"}) {
            assertEquals(LocalGatewayReply.Result.INVALID_REPLY, LocalGatewayReply.read(
                    new java.io.StringReader(chunk.replace("hello", invalid) + stop + done), () -> false, delta -> {
                        fail("Malformed Unicode must not emit text");
                        return true;
                    }));
        }
        assertEquals(LocalGatewayReply.Result.STOPPED, LocalGatewayReply.read(
                new java.io.StringReader(chunk + stop + done), () -> false, delta -> false));
    }

    private static void assertBoundGatewayTurn() {
        String chunk = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"answer\"},\"finish_reason\":null}]}\n\n";
        String stop = "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
        String[] streams = {chunk + stop + "data: [DONE]\n\n", chunk + stop, chunk};
        java.util.ArrayDeque<Runnable> queue = new java.util.ArrayDeque<>();
        LocalTurnSession session = new LocalTurnSession();
        for (int i = 0; i < streams.length; i++) {
            String stream = streams[i];
            boolean[] opened = {false};
            boolean[] closed = {false};
            int[] stopRequests = {0};
            LocalGatewayTurnCall source = new LocalGatewayTurnCall(queue::addLast,
                    new LocalGatewayTurnCall.StreamSource() {
                        @Override public java.io.Reader open(String prompt) {
                            assertEquals("Synthetic question", prompt);
                            assertFalse(opened[0]);
                            opened[0] = true;
                            return new java.io.StringReader(stream) {
                                @Override public void close() {
                                    closed[0] = true;
                                    super.close();
                                }
                            };
                        }

                        @Override public void requestStop() { stopRequests[0]++; }
                    });
            long id = session.start("Synthetic question", source);
            assertEquals(LocalTurnController.Phase.RUNNING, session.snapshot().phase);
            assertFalse(opened[0]);
            if (i == 2) {
                assertEquals(LocalTurnSession.Cancellation.REQUESTED, session.cancel(id));
                assertEquals(LocalTurnSession.Cancellation.NOT_RUNNING, session.cancel(id));
            }
            queue.removeFirst().run();
            assertTrue(queue.isEmpty());
            LocalTurnController.Snapshot turn = session.snapshot();
            if (i == 0) {
                assertEquals(LocalTurnController.Phase.COMPLETE, turn.phase);
                assertEquals("answer", turn.reply);
            } else if (i == 1) {
                assertEquals(LocalTurnController.Phase.FAILED, turn.phase);
                assertEquals(LocalTurnController.Failure.INCOMPLETE_REPLY, turn.failure);
            } else {
                assertEquals(LocalTurnController.Phase.CANCELLED, turn.phase);
                assertEquals("", turn.reply);
            }
            assertEquals(i != 2, opened[0]);
            assertEquals(opened[0], closed[0]);
            assertEquals(i == 2 ? 1 : 0, stopRequests[0]);
        }
    }


    private static void assertCancelDuringGatewayRead() {
        java.util.ArrayDeque<Runnable> queue = new java.util.ArrayDeque<>();
        LocalTurnSession session = new LocalTurnSession();
        long[] id = {0};
        boolean[] stopped = {false};
        boolean[] closed = {false};
        id[0] = session.start("Synthetic question", new LocalGatewayTurnCall(queue::addLast,
                new LocalGatewayTurnCall.StreamSource() {
                    @Override public java.io.Reader open(String prompt) {
                        return new java.io.Reader() {
                            @Override public int read(char[] buffer, int offset, int length) {
                                assertEquals(LocalTurnSession.Cancellation.REQUESTED, session.cancel(id[0]));
                                assertTrue(stopped[0]);
                                buffer[offset] = 'x';
                                return 1;
                            }

                            @Override public void close() { closed[0] = true; }
                        };
                    }

                    @Override public void requestStop() { stopped[0] = true; }
                }));
        queue.removeFirst().run();
        assertTrue(closed[0]);
        assertEquals(LocalTurnController.Phase.CANCELLED, session.snapshot().phase);
        assertEquals("", session.snapshot().reply);
    }


    private static void assertQualificationRequest() {
        String token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        LocalQualificationRequest request = LocalQualificationRequest.create(32123, token, "test \u00e9\"\\\n\t");
        assertEquals("http://127.0.0.1:32123/v1/chat/completions", request.endpoint.toString());
        assertEquals("application/json", LocalQualificationRequest.CONTENT_TYPE);
        assertEquals("Bearer " + token, request.authorization());
        String expected = "{\"model\":\"qualification-qwen\",\"messages\":[{\"role\":\"user\",\"content\":\""
                + "test \u00e9" + "\\\"" + "\\\\" + "\\n" + "\\t" + "\"}],\"stream\":true}";
        byte[] copy = request.body();
        assertEquals(expected, new String(copy, java.nio.charset.StandardCharsets.UTF_8));
        copy[0] = 0;
        assertEquals(expected, new String(request.body(), java.nio.charset.StandardCharsets.UTF_8));
        String boundary = new String(new char[256]).replace('\0', '\u00e9');
        LocalQualificationRequest.create(1, token, boundary);
        for (String invalid : new String[]{boundary + "a", "\rtext", "\u007ftext", "\ud800", "\u0085\t"}) {
            assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest.create(1, token, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest.create(0, token, "test"));
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest.create(65_536, token, "test"));
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest.create(1, token + "\n", "test"));
    }


    private static void assertExplicitQualificationHistory() {
        String token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        LocalTurnController turns = new LocalTurnController();
        long id = turns.begin("fixture topic");
        LocalTurnController.Snapshot unfinished = turns.snapshot();
        assertTrue(turns.append(id, "blue"));
        assertTrue(turns.complete(id));
        LocalTurnController.Snapshot completed = turns.snapshot();
        String noHistory = new String(LocalQualificationRequest.create(1, token, "follow-up").body(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(noHistory.contains("fixture topic"));
        String withHistory = new String(LocalQualificationRequest.createWithSelectedHistory(
                1, token, "follow-up", completed).body(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("{\"model\":\"qualification-qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"fixture topic\"},"
                + "{\"role\":\"assistant\",\"content\":\"blue\"},{\"role\":\"user\",\"content\":\"follow-up\"}],"
                + "\"stream\":true}", withHistory);
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest
                .createWithSelectedHistory(1, token, "follow-up", unfinished));
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest
                .createWithSelectedHistory(1, token, "follow-up", completed, completed, completed));
        String boundary = new String(new char[256]).replace('\0', '\u00e9');
        LocalTurnController.Snapshot large = new LocalTurnController.Snapshot(2,
                LocalTurnController.Phase.COMPLETE, boundary, boundary, null);
        assertThrows(IllegalArgumentException.class, () -> LocalQualificationRequest
                .createWithSelectedHistory(1, token, "follow-up", large));
    }

}
