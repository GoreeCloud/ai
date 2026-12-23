package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

/** Seeds synthetic chats for the disposable connected screen test. Refuses any other target. */
public final class ConnectedChatSeedTest {
    // Synthetic text that exercises every kind of formatting the reply view supports.
    private static final String FORMATTED = "## Short answer\nPick **LiFePO4** unless weight matters more than *lifespan*. "
            + "The rest depends on `daily_kwh` and how many days you want covered.\n\n"
            + "| Type | Cycles | Weight | Best for |\n|---|---|---|---|\n| LiFePO4 | 3,000 or more | Medium | Daily use at home |\n"
            + "| Lead acid | 300 to 500 | Heavy | Rare outages |\n| NMC | 800 to 1,500 | Light | Moving it around |\n\n"
            + "### Size it\n1. Add up what you run each day.\n2. Multiply by the days you want covered.\n"
            + "   - Leave 20% unused\n   - Round up, not down\n3. Check the inverter limit.\n\n"
            + "```python\ndef battery_kwh(daily_kwh, days=1, reserve=0.2):\n    # Keep some charge unused\n"
            + "    return daily_kwh * days / (1 - reserve)\n\nprint(\"Buy at least\", battery_kwh(2.4), \"kWh\")\n```\n\n"
            + "> These are typical ranges. Check the maker's data sheet before you buy.";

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
        OpenRouterHistory formatted = OpenRouterHistory.empty()
                .append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE,
                        "Which battery should I put in a small home backup?", "**LiFePO4** is the better fit. It costs more to "
                        + "buy, but it lasts far longer and tolerates daily use.", null),
                        new OpenRouterRun("synthetic/example-model", 24, 31, 0.00004, 1300))
                .append(new LocalTurnController.Snapshot(2, LocalTurnController.Phase.COMPLETE,
                        "Compare the types and show me how to size it in Python", FORMATTED, null),
                        new OpenRouterRun("synthetic/example-model", 1412, 388, 0.00031, 6240));
        library.save(ChatLibrary.newId(), "Compare battery types", now - 30_000, formatted);
        library.save(ChatLibrary.newId(), "Weekend garden plan", now - 90_000_000L,
                ChatLibraryRuntimeTest.history("Plan a garden weekend", "Synthetic plan"));
        try (WorkspaceStore projects = new WorkspaceStore(context)) {
            long id = projects.create("Kitchen remodel");
            projects.update(id, 0, "Kitchen remodel", "Synthetic project", "Answer in short steps. Use metric units.",
                    "", "house", "#2F54D6", "system");
            library.save(ChatLibrary.newId(), "Counter height", now - 100_000_000L, id,
                    ChatLibraryRuntimeTest.history("How high should the counter be?", "Synthetic height answer"));
        }
        // Left in the older format so the app itself must move it.
        new OpenRouterArchiveStore(context).save(
                ChatLibraryRuntimeTest.history("Legacy synthetic question", "Legacy synthetic answer"), null);
    }
}
