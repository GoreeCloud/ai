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

    private static final String PAINT = "Set your room below. The answer changes as you move things.\n\n```iui\ninterface HallwayPaint version \"1.0\" {\n"
            + "  state { width: number = 13; length: number = 16; coats: integer = 2; ceiling: boolean = false }\n"
            + "  computed {\n    walls = 2 * (width + length) * 8\n    area = ceiling ? walls + width * length : walls\n    gallons = area * coats / 350\n  }\n"
            + "  view {\n    Heading(\"Paint for the hallway\")\n    Row {\n      Metric(\"Paint needed\", format(gallons, 1), unit: \"gallons\")\n      Metric(\"One-gallon cans\", ceil(gallons))\n    }\n"
            + "    Slider(\"Width\", bind: width, min: 4, max: 40, unit: \"ft\")\n    Slider(\"Length\", bind: length, min: 4, max: 60, unit: \"ft\")\n    Slider(\"Coats\", bind: coats, min: 1, max: 4)\n"
            + "    Switch(\"Paint the ceiling too\", bind: ceiling)\n    Button(\"Start over\", action: restart)\n  }\n  action restart { state.reset() }\n}\n```\n\n"
            + "This assumes 8 foot walls and 350 square feet from each gallon. Rough walls take a little more.";
    private static final String PAGE = "Here is the page.\n\n```html\n<!doctype html>\n<html>\n<head><title>Bake sale</title></head>\n<body><h1>Bake sale</h1></body>\n</html>\n```\n\nSave it as a file to open it.";

    /** A drawn wall of tiles, so no real photo is ever part of a test. */
    private static byte[] tiles(int width, int height) {
        android.graphics.Bitmap wall = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(wall);
        android.graphics.Paint paint = new android.graphics.Paint();
        canvas.drawColor(0xFFE9EDEA);
        int[] shades = {0xFF6E9DAA, 0xFF87B3BE, 0xFF5B8896, 0xFF9CC4CC};
        for (int row = 0; row * 60 < height; row++) for (int col = -1; col * 120 < width; col++) {
            paint.setColor(shades[Math.floorMod(row * 5 + col * 3, 4)]);
            int left = col * 120 + (row % 2) * 60;
            canvas.drawRect(left + 3, row * 60 + 3, left + 117, row * 60 + 57, paint);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        wall.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out);
        return out.toByteArray();
    }

    private static void give(Context context, ChatLibrary library, String title, long at, long project, String question, String answer,
            java.util.Map<Attachment, byte[]> given) throws Exception {
        String id = ChatLibrary.newId();
        ChatFiles files = new ChatFiles(context);
        for (java.util.Map.Entry<Attachment, byte[]> one : given.entrySet()) files.put(id, one.getKey(), one.getValue());
        library.save(id, title, at, project, OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, question, answer, null),
                new OpenRouterRun("synthetic/example-model", 640, 90, 0.002, 4200), new java.util.ArrayList<>(given.keySet())));
        for (Attachment one : given.keySet()) assertArrayEquals(given.get(one), files.get(id, one));
    }

    // A reply with a small tool in it, as a model writes one when interactive answers are on.
    private static final String TOOL = "Try your own numbers:\n\n```iui\ninterface Paint version \"1\" {\n"
            + "  state { width: number = 12; coats: integer = 2 }\n  computed { liters = ceil(width * 2.5 * coats / 10) }\n"
            + "  view {\n    Heading(\"Paint for a wall\")\n    NumberInput(\"Width\", bind: width, min: 0, max: 50, unit: \"m\")\n"
            + "    Slider(\"Coats\", bind: coats, min: 1, max: 4)\n    Metric(\"Paint to buy\", liters, unit: \"liters\")\n"
            + "    Button(\"One more coat\", action: more)\n  }\n  action more { coats = min(coats + 1, 4) }\n}\n```\n\n"
            + "This assumes a wall 2.5 m high.";

    /** A chat about a greenhouse. [early] is how long the answer before the last two is, so that the chat is nearly or completely full. */
    private static OpenRouterHistory greenhouse(int early, boolean more) {
        String[][] said = {
            {"Where should it stand?", "On the south side, away from the big maple."},
            {"Do I need a permit?", "Often not below 120 square feet. Ask your town first."},
            {"What should I plan for?", null},
            {"How big should a greenhouse be for four people?", "**About 8 by 12 feet.** That leaves room for two long beds, a path you can work from, and a shelf for seedlings."},
            {"What does it cost to heat in January?", "For a double-wall cover in Nebraska, plan on 40 to 70 dollars a month. A thermal curtain cuts that by about a third."}};
        String line = "Leave a hand of space between the cover and the leaves, so that nothing freezes to it at night. ";
        OpenRouterHistory chat = OpenRouterHistory.empty();
        for (int i = more ? 0 : 2; i < said.length; i++) chat = chat.append(new LocalTurnController.Snapshot(i + 1, LocalTurnController.Phase.COMPLETE, said[i][0],
                said[i][1] != null ? said[i][1] : line.repeat(early / line.length() + 1).substring(0, early - 1) + ".", null), new OpenRouterRun("synthetic/example-model", 1_200, 80, 0.001, 2_100));
        return chat;
    }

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
        library.save(ChatLibrary.newId(), "Paint for one wall", now - 80_000_000L,
                ChatLibraryRuntimeTest.history("How much paint do I need?", TOOL));
        library.save(ChatLibrary.newId(), "Weekend garden plan", now - 90_000_000L,
                ChatLibraryRuntimeTest.history("Plan a garden weekend", "Synthetic plan"));
        try (WorkspaceStore projects = new WorkspaceStore(context)) {
            long id = projects.create("Kitchen remodel");
            projects.update(id, 0, "Kitchen remodel", "Plans, measurements and what to buy next.", "Answer in short steps. Use metric units.",
                    "", "hammer", "#3C5FB0", "system");
            ProjectFiles files = new ProjectFiles(context);
            files.add(id, "Measurements.csv", "csv", "wall,length\nnorth,3.4 m\nsouth,2.9 m\n", true);
            files.add(id, "Cabinet manual.pdf", "pdf", "Synthetic manual page. ".repeat(4_000), false);
            library.save(ChatLibrary.newId(), "What to buy this week", now - 3_600_000L, id, true,
                    ChatLibraryRuntimeTest.history("What should I buy this week?", "Synthetic shopping answer"));
            byte[] wall = tiles(900, 660);
            String quote = "Tile quote\n14 boxes at 38 USD\n";
            java.util.Map<Attachment, byte[]> given = new java.util.LinkedHashMap<>();
            given.put(Attachment.picture("Wall.jpg", wall, 900, 660), wall);
            given.put(Attachment.words("Quote.pdf", "pdf", quote), quote.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            give(context, library, "Tile for the backsplash", now - 5_000, id, "How many boxes for this wall?",
                    "You need **14 boxes** with 10% spare. Still open: white or gray grout?", given);
            String[][] others = {{"Recipes", "cookingpot", "#D5502E"}, {"Garden", "plant", "#4C8C2B"},
                    {"Spring trip", "airplanetilt", "#F5B82E"}, {"Music", "guitar", "#5F7469"}};
            for (String[] each : others) {
                long other = projects.create(each[0]);
                projects.update(other, 0, each[0], "", "", "", each[1], each[2], "system");
                if (each[0].equals("Garden")) {
                    // A drawn clip and a tone, so no real recording is ever part of a test.
                    byte[] clip;
                    try (java.io.InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("synthetic-clip.mp4")) {
                        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream(); byte[] part = new byte[8_192];
                        for (int n; (n = in.read(part)) > 0; ) all.write(part, 0, n);
                        clip = all.toByteArray();
                    }
                    byte[] tone = new byte[Wav.RATE * 2 * 9];
                    for (int i = 0; i < tone.length / 2; i++) { short v = (short) (9_000 * Math.sin(i * 0.17) * Math.abs(Math.sin(i / 3_900.0) * Math.sin(i / 21_000.0 + 1))); tone[i * 2] = (byte) v; tone[i * 2 + 1] = (byte) (v >> 8); }
                    byte[] bark = Wav.of(tone, tone.length);
                    java.util.Map<Attachment, byte[]> heard = new java.util.LinkedHashMap<>();
                    heard.put(Attachment.video("Garden.mp4", clip, 4, 270, 480), clip);
                    heard.put(Attachment.sound("Barking.m4a", bark), bark);
                    give(context, library, "Noise in the garden", now - 210_000_000L, other, "What do you see and hear?",
                            "Moving colors on a plain ground. The sound is **not a dog**. It is a steady tone that grows and fades.\n\nAt 0:03 the picture ends.", heard);
                }
                if (each[0].equals("Garden")) library.save(ChatLibrary.newId(), "What to plant in January", now - 200_000_000L, other,
                        ChatLibraryRuntimeTest.history("What can I plant in January?", "Synthetic planting answer"));
            }
            library.save(ChatLibrary.newId(), "Counter height", now - 100_000_000L, id,
                    ChatLibraryRuntimeTest.history("How high should the counter be?", "Synthetic height answer"));
        }
        give(context, library, "Paint for the hallway", now - 45_000, 0, "How much paint do I need? Let me try different sizes.", PAINT, new java.util.LinkedHashMap<>());
        give(context, library, "Bake sale page", now - 172_800_000L, 0, "Make a page for our bake sale", PAGE, new java.util.LinkedHashMap<>());
        // A week of made-up results, so the router page and the week on Home have something to show.
        java.util.List<SmartRouter.Entry> log = new java.util.ArrayList<>();
        SmartRouter.Kind[] kinds = {SmartRouter.Kind.QUICK, SmartRouter.Kind.QUICK, SmartRouter.Kind.WRITING, SmartRouter.Kind.CODE, SmartRouter.Kind.QUICK, SmartRouter.Kind.BUILD};
        for (int i = 0; i < 42; i++) {
            SmartRouter.Kind kind = kinds[i % kinds.length];
            boolean poor = kind == SmartRouter.Kind.WRITING && i < 14;
            log.add(new SmartRouter.Entry(now - (43L - i) * 7_200_000L, kind, kind.start, "synthetic/example-model",
                    kind == SmartRouter.Kind.BUILD ? 0.03 : 0.0004, poor ? SmartRouter.Outcome.REPLACED : SmartRouter.Outcome.KEPT));
        }
        new RouterLog(context).write(log);
        // A made-up tool server at an address that can never exist, checked "later" so the app does not try to reach it.
        try (WorkspaceStore projects = new WorkspaceStore(context); McpDefinitionStore places = new McpDefinitionStore(context, projects); McpToolStore tools = new McpToolStore(context)) {
            places.add(McpDefinitionStore.PERSONAL, 0, "Family calendar", "https://calendar.example.invalid/mcp", "general");
            long server = places.list(McpDefinitionStore.PERSONAL).definitions.get(0).id;
            String when = "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"},\"start\":{\"type\":\"string\"},\"end\":{\"type\":\"string\"}}}";
            tools.turn(server, true);
            tools.offered(server, new McpClient.Listing(java.util.Arrays.asList(
                    new McpTool("list_events", "Look up events", "Shows what is planned between two days", when, true),
                    new McpTool("add_event", "Add an event", "Everyone who shares this calendar will see it", when, false),
                    new McpTool("change_event", "Change an event", "Moves or renames an event", when, false),
                    new McpTool("delete_event", "Delete an event", "Removes an event for everyone", when, false)), 1, false), now + 86_400_000L);
            tools.allow(server, tools.read(server).find("list_events").tool, McpTool.Permission.ALWAYS);
            tools.allow(server, tools.read(server).find("delete_event").tool, McpTool.Permission.NEVER);
        }
        library.save(ChatLibrary.newId(), "Tile delivery", now - 50_000, OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE,
                "When are we home next week? Put the tile delivery on a free morning.", "Tuesday morning is free, so the tile delivery is on your calendar for **8 to noon**.", null),
                new OpenRouterRun("synthetic/example-model", 900, 60, 0.003, 5200), java.util.Collections.<Attachment>emptyList(), java.util.Arrays.asList(
                new ToolUse("Family calendar", "Look up events", ToolUse.Outcome.ALWAYS, "Start: 2026-12-28\nEnd: 2027-01-03", "Monday 9 AM dentist. Tuesday nothing.", false, now - 52_000),
                new ToolUse("Family calendar", "Add an event", ToolUse.Outcome.ONCE, "Title: Tile delivery\nStart: 2026-12-29T08:00\nEnd: 2026-12-29T12:00", "Added.", false, now - 51_000))));
        // A picture that was "made", drawn here instead.
        byte[] drawn = tiles(1_000, 750);
        Attachment picture = Attachment.picture("Picture.jpg", drawn, 1_000, 750);
        String gallery = ChatLibrary.newId();
        new ChatFiles(context).put(gallery, picture, drawn);
        library.save(gallery, "Tile pattern", now - 55_000, OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Draw a blue tile pattern", ImageCall.SAID, null),
                new OpenRouterRun("synthetic/picture-model", -1, -1, 0.015, 8_200), java.util.Collections.<Attachment>emptyList(), java.util.Collections.<ToolUse>emptyList(), java.util.Collections.singletonList(picture)));
        // Chats of a length that can be scrolled through in a test. The model reads only a little of a chat here.
        context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE).edit().putString("chat_reach", "SHORT").commit();
        OpenRouterHistory nearly = greenhouse(27_250, false), over = greenhouse(32_600, true);
        assertEquals(84, ChatRoom.of(ChatRoom.sizes(nearly), "", OpenRouterHistory.SHORT_CONTEXT_BYTES).percent);
        assertEquals(3, ChatRoom.of(ChatRoom.sizes(over), "", OpenRouterHistory.SHORT_CONTEXT_BYTES).left);
        library.save(ChatLibrary.newId(), "Greenhouse plan", now - 260_000_000L, nearly);
        library.save(ChatLibrary.newId(), "Greenhouse from the start", now - 270_000_000L, over);
        // A made-up key where builds up to 22 kept it, so the app itself must move it to the shared AI settings.
        OpenRouterKeyVault.live(context).save(0, "sk-or-v1-SyntheticOnlyNotARealKey0123".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        // Left in the older format so the app itself must move it.
        new OpenRouterArchiveStore(context).save(
                ChatLibraryRuntimeTest.history("Legacy synthetic question", "Legacy synthetic answer"), null);
    }
}
