package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.security.KeyStore;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Two more accounts beside the first, with Android's real storage and key store. It leaves what other tests keep in the first one. Disposable installation only. */
public final class AccountSpaceRuntimeTest {
    private static final String P = "00000000000000aa", T = "00000000000000bb";
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Context personal = AccountSpace.of(app, P), trying = AccountSpace.of(app, T);

    @Before @After public void empty() throws Exception {
        AccountSpace.remove(app, P);
        AccountSpace.remove(app, T);
        for (WorkspaceStore.Project one : projects(app)) if (one.name.equals("First project")) try (WorkspaceStore store = new WorkspaceStore(app)) { store.remove(one.id); }
        new ProjectFiles(app).removeAll(7);
        app.deleteSharedPreferences("gcai.account.test");
    }

    private static java.util.List<WorkspaceStore.Project> projects(Context context) { try (WorkspaceStore store = new WorkspaceStore(context)) { return store.projects(); } }
    private void fill(Context context, String words) throws Exception {
        try (WorkspaceStore store = new WorkspaceStore(context)) { store.create(words + " project"); }
        new ProjectFiles(context).add(7, words + ".txt", "txt", words + " secret words", true);
        context.getSharedPreferences("gcai.account.test", Context.MODE_PRIVATE).edit().putString("who", words).commit();
        assertTrue(new File(context.getFilesDir(), "note.txt").createNewFile() || context.getApplicationContext() == app.getApplicationContext());
    }
    private static void holds(Context context, String words) throws Exception {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (WorkspaceStore.Project one : projects(context)) if (one.name.matches("(First|Personal|Trying) project")) names.add(one.name);
        assertEquals(java.util.Arrays.asList(words + " project"), names);
        ProjectFiles files = new ProjectFiles(context);
        assertEquals(1, files.list(7).items.size());
        assertEquals(0, files.list(7).unreadable);
        assertEquals(words + " secret words", files.text(files.list(7).items.get(0)));
        assertEquals(words, context.getSharedPreferences("gcai.account.test", Context.MODE_PRIVATE).getString("who", null));
    }
    private static long keys(String part) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return Collections.list(keys.aliases()).stream().filter(name -> name.contains(part)).count();
    }

    @Test public void theFirstAccountIsTheAppAsItWas() {
        assertSame(app.getApplicationContext(), AccountSpace.of(app, AccountSpace.FIRST));
        assertEquals(AccountSpace.FIRST, AccountSpace.id(app));
        assertEquals("a.key", AccountSpace.alias(app, "a.key"));
        assertEquals("a.key@" + P, AccountSpace.alias(personal, "a.key"));
        assertSame(app.getApplicationContext(), AccountSpace.app(personal));
        // Asked in another account's place, it is still the account that was asked for.
        assertEquals(T, AccountSpace.id(AccountSpace.of(personal, T)));
        for (String bad : new String[] {"..", "A000000000000000", P + "0", null})
            assertThrows(RuntimeException.class, () -> AccountSpace.of(app, bad));
    }

    @Test public void nothingIsMixedAndRemovingOneKeepsTheOthers() throws Exception {
        int before = projects(app).size();
        fill(app, "First");
        assertTrue(projects(personal).isEmpty());
        assertTrue(new ProjectFiles(personal).list(7).items.isEmpty());
        fill(personal, "Personal");
        fill(trying, "Trying");
        holds(app, "First"); holds(personal, "Personal"); holds(trying, "Trying");
        assertEquals(1, keys(P));

        // A file moved into another account does not open there: it was sealed with a key that account does not have.
        File from = new File(personal.getNoBackupFilesDir(), ProjectFiles.ALIAS), to = new File(trying.getNoBackupFilesDir(), ProjectFiles.ALIAS);
        File stolen = new File(to, from.list()[0]);
        java.nio.file.Files.copy(new File(from, from.list()[0]).toPath(), stolen.toPath());
        assertEquals(1, new ProjectFiles(trying).list(7).unreadable);
        assertTrue(stolen.delete());

        // Emptying the files of one account destroys only its own key.
        new ProjectFiles(personal).removeAll(7);
        holds(app, "First"); holds(trying, "Trying");

        AccountSpace.remove(app, P);
        assertEquals(0, keys(P));
        assertTrue(projects(personal).isEmpty());
        assertNull(personal.getSharedPreferences("gcai.account.test", Context.MODE_PRIVATE).getString("who", null));
        for (File place : new File[] {app.getNoBackupFilesDir(), app.getFilesDir(), new File(app.getDataDir(), "shared_prefs")}) nothingOf(P, place);
        holds(app, "First"); holds(trying, "Trying");
        assertEquals("What was there before is still there", before + 1, projects(app).size());
        assertThrows(IllegalArgumentException.class, () -> AccountSpace.remove(app, AccountSpace.FIRST));
    }

    /** Asking for a place makes its folder again, so only files count. */
    private static void nothingOf(String account, File place) {
        File[] inside = place.listFiles();
        if (inside == null) return;
        for (File one : inside) {
            if (one.isDirectory()) nothingOf(account, one);
            else assertFalse(one.getPath(), one.getPath().contains(account));
        }
    }
}
