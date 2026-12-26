package com.goreecloud.ai.preview;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Run only on the explicitly admitted disposable hosted upgrade fixture. */
public final class WorkspaceUpgradeTest {
    private static Context target(int expectedVersion) throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.goreecloud.ai.preview", context.getPackageName());
        assertEquals("Unexpected installed application version", expectedVersion,
                context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode);
        assertEquals("disposable-build5-to-build25",
                InstrumentationRegistry.getArguments().getString("gcUpgradeFixture"));
        return context;
    }

    @Test public void seedBuild5() throws Exception {
        Context context = target(5);
        assertFalse("Refuse to seed an existing database",
                context.getDatabasePath("workspace.db").exists());
        try (WorkspaceStore store = new WorkspaceStore(context)) {
            assertTrue(store.projects().isEmpty());
            long first = store.create("Upgrade Alpha");
            long second = store.create("Upgrade Beta");
            assertEquals(1L, first);
            assertEquals(2L, second);
            store.update(first, 0, "Upgrade Alpha", "Alpha description",
                    "Alpha instructions", "alpha-local-model", "brain", "#224466", "dark");
            store.update(second, 0, "Upgrade Beta", "Beta description",
                    "Beta instructions", "beta-local-model", "book", "#668844", "light");
            store.saveDraft(first, "Alpha retained draft");
            store.saveDraft(second, "Beta retained draft");
            assertPreserved(store);
        }
    }

    @Test public void verifyCurrentBuild() throws Exception {
        Context context = target(27);
        assertTrue("Upgrade lost the existing database",
                context.getDatabasePath("workspace.db").isFile());
        String first, second;
        try (WorkspaceStore store = new WorkspaceStore(context)) {
            first = store.read(1L).uid; second = store.read(2L).uid;
            assertTrue(first.matches("[0-9a-f]{32}") && second.matches("[0-9a-f]{32}") && !first.equals(second));
        }
        try (WorkspaceStore store = new WorkspaceStore(context)) {
            assertEquals("A project keeps its ID", first, store.read(1L).uid);
            assertEquals(second, store.read(2L).uid);
            assertPreserved(store);
            assertThrows(IllegalArgumentException.class,
                    () -> store.removeDraft(2L, 1L));
            assertThrows(IllegalArgumentException.class,
                    () -> store.updateDraft(2L, 1L, "Alpha retained draft", "Wrong project"));
            assertPreserved(store);
        }
    }

    private static void assertPreserved(WorkspaceStore store) {
        List<WorkspaceStore.Project> projects = store.projects();
        assertEquals(2, projects.size());
        assertProject(store.read(1L), 1L, "Upgrade Alpha", "Alpha description",
                "Alpha instructions", "alpha-local-model", "brain", "#224466", "dark");
        assertProject(store.read(2L), 2L, "Upgrade Beta", "Beta description",
                "Beta instructions", "beta-local-model", "book", "#668844", "light");
        assertDraft(store.drafts(1L), 1L, "Alpha retained draft");
        assertDraft(store.drafts(2L), 2L, "Beta retained draft");
    }

    private static void assertProject(WorkspaceStore.Project project, long id, String name,
                                      String description, String instructions, String model,
                                      String glyph, String color, String theme) {
        assertEquals(id, project.id);
        assertEquals(1L, project.revision);
        assertEquals(name, project.name);
        assertEquals(description, project.description);
        assertEquals(instructions, project.instructions);
        assertEquals(model, project.model);
        assertEquals(glyph, project.glyph);
        assertEquals(color, project.color);
        assertEquals(theme, project.theme);
    }

    private static void assertDraft(List<WorkspaceStore.Draft> drafts, long id, String text) {
        assertEquals(1, drafts.size());
        assertEquals(id, drafts.get(0).id);
        assertEquals(text, drafts.get(0).text);
    }
}
