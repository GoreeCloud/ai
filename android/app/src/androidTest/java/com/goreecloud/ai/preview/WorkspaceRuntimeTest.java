package com.goreecloud.ai.preview;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real SQLite fixture. Never run against an existing workspace database. */
public final class WorkspaceRuntimeTest {
    @Test public void freshWorkspacePersistsAndRejectsCrossProjectChanges() {
        assertLocalGatewayFrames();
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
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
            assertEquals("Synthetic Beta draft", reopened.drafts(beta).get(0).text);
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
        assertEquals(LocalGatewayReply.Result.STOPPED, LocalGatewayReply.read(
                new java.io.StringReader(chunk + stop + done), () -> false, delta -> false));
    }
}
