package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class RouterModeTest {
    private static String body(OpenRouterRequest request) { return new String(request.body(), StandardCharsets.UTF_8); }
    private static OpenRouterRequest plain() { return OpenRouterRequest.automatic("Hi", OpenRouterHistory.empty(), true); }

    @Test public void theAppPicksAModeAndAChoiceAlwaysWins() {
        assertEquals(RouterMode.SMART, RouterMode.PICK.forMessage(SmartRouter.Kind.WRITING, false, false));
        assertEquals(RouterMode.CODE, RouterMode.PICK.forMessage(SmartRouter.Kind.BUILD, false, false));
        assertEquals(RouterMode.CODE, RouterMode.PICK.forMessage(SmartRouter.Kind.CODE, false, false));
        assertEquals(RouterMode.IMAGE, RouterMode.PICK.forMessage(SmartRouter.Kind.QUICK, true, false));
        for (SmartRouter.Kind kind : SmartRouter.Kind.values()) for (boolean picture : new boolean[]{true, false}) {
            assertEquals(RouterMode.FREE, RouterMode.PICK.forMessage(kind, picture, true));
            for (RouterMode mode : RouterMode.values()) if (mode != RouterMode.PICK)
                for (boolean over : new boolean[]{true, false}) assertEquals(mode, mode.forMessage(kind, picture, over));
        }
        assertEquals(RouterMode.PICK, RouterMode.named("nonsense"));
        assertEquals(RouterMode.PICK, RouterMode.named(null));
        assertEquals(RouterMode.FREE, RouterMode.named("FREE"));
        // Someone who asked for free only is never moved to a paid model.
        assertNull(RouterMode.FREE.instead(RouterMode.FREE));
        assertEquals(RouterMode.SMART, RouterMode.FREE.instead(RouterMode.PICK));
        assertNull(RouterMode.CODE.instead(RouterMode.PICK));
    }

    @Test public void everyModeKeepsThePriceAndPrivacyLimits() {
        String session = RouterMode.session("chat");
        assertTrue(session.matches("gcai-[0-9a-f]{32}"));
        assertNotEquals(session, RouterMode.session("other"));
        String smart = body(plain().routedBy(RouterMode.SMART, "", false));
        assertEquals(body(plain()), smart);
        String code = body(plain().routedBy(RouterMode.CODE, session, true));
        assertTrue(code, code.startsWith("{\"model\":\"openrouter/auto-code\","));
        assertTrue(code, code.contains(",\"session_id\":\"" + session + "\",\"plugins\":[{\"id\":\"auto-router\",\"cost_tier\":\"low\"}]"));
        for (String one : Arrays.asList(smart, code)) assertTrue(one, one.endsWith("\"provider\":{\"data_collection\":\"deny\",\"zdr\":true,\"max_price\":{\"prompt\":3,\"completion\":15}}}"));
        String free = body(plain().routedBy(RouterMode.FREE, "", false));
        assertTrue(free, free.startsWith("{\"model\":\"openrouter/free\","));
        assertTrue(free, free.endsWith("\"provider\":{\"data_collection\":\"deny\",\"zdr\":true,\"max_price\":{\"prompt\":0,\"completion\":0}}}"));
        String open = body(plain().routedBy(RouterMode.FREE, "", true));
        assertTrue(open, open.endsWith("\"provider\":{\"max_price\":{\"prompt\":0,\"completion\":0}}}"));
        for (String one : Arrays.asList(smart, code, free, open)) Json.object(one);
        for (RouterMode none : new RouterMode[]{RouterMode.PICK, RouterMode.IMAGE}) assertThrows(IllegalArgumentException.class, () -> plain().routedBy(none, "", false));
        assertThrows(IllegalArgumentException.class, () -> plain().routedBy(RouterMode.CODE, "my chat", false));
        for (RouterMode mode : new RouterMode[]{RouterMode.SMART, RouterMode.CODE, RouterMode.FREE}) assertTrue(plain().routedBy(mode, "", false).isAutomatic());
    }

    @Test public void aFreeMessageStaysFreeThroughEveryToolStep() {
        ToolOffer offer = new ToolOffer(Collections.singletonList(new ToolOffer.Item(1, 7, "Family calendar", McpToolTest.tool("add.event", "Adds"))));
        ToolCalls.Round round = new ToolCalls.Round("", "", Collections.singletonList(new ToolCalls.Call("c", "s1_add_event", "{}")), Collections.singletonList("ok"));
        OpenRouterRequest free = plain().routedBy(RouterMode.FREE, "", false).offering(offer).after(round, "z-ai/glm-5.3");
        assertTrue(body(free), body(free).startsWith("{\"model\":\"openrouter/free\","));
        assertTrue(body(free), body(free).contains("\"max_price\":{\"prompt\":0,\"completion\":0}"));
        OpenRouterRequest code = plain().routedBy(RouterMode.CODE, "", false).offering(offer);
        assertTrue(body(code).startsWith("{\"model\":\"openrouter/auto-code\","));
        assertTrue(body(code.after(round, "a/b")).startsWith("{\"model\":\"a/b\","));
        assertTrue(body(code.after(round, null)).startsWith("{\"model\":\"openrouter/auto-code\","));
        assertTrue(code.after(round, "a/b").isAutomatic());
        assertThrows(IllegalArgumentException.class, () -> code.routedBy(RouterMode.FREE, "", false));
    }

    @Test public void addedWordsCarryOnFromAWholeWord() {
        assertEquals("Start at the zoo. The desert dome and the", AddedWords.settled("Start at the zoo. The desert dome and the jun"));
        assertEquals("Start at the zoo.", AddedWords.settled("Start at the zoo."));
        assertEquals("Start at the", AddedWords.settled("Start at the \n"));
        assertEquals("", AddedWords.settled("Sta"));
        assertEquals(AddedWords.Way.AGAIN, AddedWords.way(""));
        assertEquals(AddedWords.Way.AGAIN, AddedWords.way("Sure. Here"));
        assertEquals(AddedWords.Way.CONTINUE, AddedWords.way("Friday evening. Check in downtown, then walk"));
        assertEquals(AddedWords.Way.AGAIN, AddedWords.way("Here is the page you asked for:\n\n```html\n<h1>Bake sale</h1>\n<p>Come"));
        assertEquals(AddedWords.Way.CONTINUE, AddedWords.way("Here is the page you asked for:\n\n```html\n<h1>Bake sale</h1>\n```\n\nIt has one"));
        assertTrue(AddedWords.openBlock("~~~\ncode\n```"));
        assertFalse(AddedWords.openBlock("use ``` inside a line"));
        assertEquals("Plan a trip\n\nGrandma comes too", AddedWords.together("Plan a trip \n", " Grandma comes too\n"));
        assertEquals("One\n\n" + AddedWords.GUIDE, AddedWords.guide("One"));
        OpenRouterHistory written = OpenRouterHistory.empty().appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Plan a trip", "Start at the zoo.", null));
        String sent = body(OpenRouterRequest.automatic("Grandma comes too", written, "", Collections.<OpenRouterRequest.Source>emptyList(), SmartRouter.Level.LOW,
                Collections.<String>emptyList(), OpenRouterRequest.MAX_BUILD_TOKENS, AddedWords.guide(""), true));
        assertTrue(sent, sent.contains("\"assistant\",\"content\":\"Start at the zoo.\"},{\"role\":\"user\",\"content\":\"Grandma comes too\"}]"));
        assertTrue(sent, sent.contains("Carry on with the same answer"));
    }

    @Test public void aCarriedOnAnswerIsKeptAndReadAsOne() throws Exception {
        OpenRouterHistory first = OpenRouterHistory.empty().appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Plan a trip", "Start at the zoo. The desert dome and the", null));
        assertEquals(2, OpenRouterArchiveCodec.encode(first)[3]);
        assertFalse(first.carriesOn());
        OpenRouterHistory cut = first.cut();
        assertTrue(cut.carriesOn());
        OpenRouterHistory both = cut.appendNext(new LocalTurnController.Snapshot(2, LocalTurnController.Phase.COMPLETE, "Grandma comes too", "jungle are close together.", null));
        assertFalse(both.carriesOn());
        assertEquals("Start at the zoo. The desert dome and the jungle are close together.", both.whole(1));
        assertEquals("Start at the zoo. The desert dome and the", both.whole(0));
        byte[] stored = OpenRouterArchiveCodec.encode(both);
        assertEquals(6, stored[3]);
        OpenRouterHistory back = OpenRouterArchiveCodec.decode(stored);
        assertTrue(back.exchanges().get(0).cut); assertFalse(back.exchanges().get(1).cut);
        assertTrue(back.withoutLatest().carriesOn());
        assertEquals("Two", AddedWords.fresh("One.", "Two"));
        assertEquals("and take the tram.", AddedWords.fresh("Borrow a wheelchair at the entrance", "wheelchair at the entrance and take the tram."));
        assertEquals("", AddedWords.fresh("Borrow a wheelchair", "Borrow a wheelchair"));
        assertEquals("One.\n\nTwo", AddedWords.joined("One.", "Two"));
        assertEquals("One, two", AddedWords.joined("One", ", two"));
        assertThrows(java.io.IOException.class, () -> OpenRouterArchiveCodec.decode(Arrays.copyOf(stored, stored.length + 1)));
    }

    @Test public void pinnedProjectsStayInOrderAndWithinTheLimit() {
        String[] id = new String[12];
        for (int i = 0; i < 12; i++) id[i] = String.format("%032x", i + 1);
        List<String> pins = Collections.emptyList();
        for (int i = 0; i < PinnedProjects.USUAL; i++) pins = PinnedProjects.toggled(pins, id[i], PinnedProjects.USUAL);
        assertEquals(6, pins.size());
        assertNull(PinnedProjects.toggled(pins, id[6], PinnedProjects.USUAL));
        for (int i = 6; i < 10; i++) pins = PinnedProjects.toggled(pins, id[i], 10);
        assertNull(PinnedProjects.toggled(pins, id[10], 99));
        assertEquals(pins, PinnedProjects.read(PinnedProjects.write(pins)));
        // A lower limit hides the last ones and brings them back when it is raised.
        assertEquals(Arrays.asList(id).subList(0, 6), PinnedProjects.shown(pins, Arrays.asList(id), 6));
        assertEquals(10, PinnedProjects.shown(pins, Arrays.asList(id), 10).size());
        assertEquals(Collections.singletonList(id[3]), PinnedProjects.shown(pins, Collections.singleton(id[3]), 6));
        assertEquals(9, PinnedProjects.toggled(pins, id[0], 1).size());
        assertEquals(8, PinnedProjects.without(pins, id[1], id[2]).size());
        assertEquals(Collections.emptyList(), PinnedProjects.read("nonsense ../x"));
        assertEquals(1, PinnedProjects.limit(-4));
    }

    @Test public void anyColorCanBeMixed() {
        for (int h = 0; h <= 20; h++) for (int l = 0; l <= 20; l++) {
            String color = RoomColors.mixed(h / 20.0, l / 20.0);
            assertEquals(color, WorkspaceRules.color(color));
            double[] back = RoomColors.sliders(color);
            assertEquals(l / 20.0, back[1], 0.02);
            assertEquals(0, Math.min(Math.abs(back[0] - h / 20.0), 1 - Math.abs(back[0] - h / 20.0)), 0.03);
            RoomColors room = new RoomColors(RoomColors.parse(color), h % 2 == 0);
            assertTrue(RoomColors.contrast(room.onField, room.field) >= 4.5);
        }
    }
}
