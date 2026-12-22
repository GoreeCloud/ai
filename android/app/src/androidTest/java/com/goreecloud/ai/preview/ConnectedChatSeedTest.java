package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

/** Seeds synthetic chats for the disposable connected screen test. Refuses any other target. */
public final class ConnectedChatSeedTest {
    @Test public void seed() throws Exception {
        assertEquals("disposable-connected-chats",
                InstrumentationRegistry.getArguments().getString("gcConnectedFixture"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.goreecloud.ai.preview.connected", context.getPackageName());
        ChatLibrary library = new ChatLibrary(context);
        assertTrue("Refuse to seed existing chats", library.list().chats.isEmpty());
        long now = System.currentTimeMillis();
        library.save(ChatLibrary.newId(), "Alpha plan", now - 120_000,
                ChatLibraryRuntimeTest.history("Alpha synthetic question", "Alpha synthetic answer"));
        library.save(ChatLibrary.newId(), "Beta notes", now - 60_000,
                ChatLibraryRuntimeTest.history("Beta synthetic question", "Beta synthetic answer"));
        // Left in the older format so the app itself must move it.
        new OpenRouterArchiveStore(context).save(
                ChatLibraryRuntimeTest.history("Legacy synthetic question", "Legacy synthetic answer"), null);
    }
}
