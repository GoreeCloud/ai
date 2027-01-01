package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Providers that keep data are asked only when the person decided so, for exactly the messages they decided about. */
public class DataRuleTest {
    private static OpenRouterRequest plain() { return OpenRouterRequest.automatic("Hello", OpenRouterHistory.empty(), true); }
    private static String body(OpenRouterRequest request) { return new String(request.body(), StandardCharsets.UTF_8); }
    private static boolean strict(String body) { Map<String, Object> provider = Json.object(Json.object(body).get("provider")); return "deny".equals(provider.get("data_collection")) && Boolean.TRUE.equals(provider.get("zdr")); }
    private static boolean open(String body) { Map<String, Object> all = Json.object(body); if (all.get("provider") == null) return true; Map<String, Object> provider = Json.object(all.get("provider")); return !provider.containsKey("data_collection") && !provider.containsKey("zdr"); }

    @Test public void itStartsAtNeverAndDoubtIsNever() {
        for (String kept : new String[]{null, "", "true", "all", "ALL ", "EVERY"}) assertEquals(kept, DataRule.NEVER, DataRule.read(kept));
        for (DataRule one : DataRule.values()) assertEquals(one, DataRule.read(one.name()));
    }

    @Test public void privateChatsNeverGoToThem() {
        for (DataRule rule : DataRule.values()) for (boolean free : new boolean[]{true, false}) assertFalse(rule + " " + free, rule.lets(true, free));
        assertFalse(DataRule.NEVER.lets(false, true)); assertFalse(DataRule.NEVER.lets(false, false));
        assertTrue(DataRule.FREE.lets(false, true)); assertFalse("paid models stay strict", DataRule.FREE.lets(false, false));
        assertTrue(DataRule.ALL.lets(false, true)); assertTrue(DataRule.ALL.lets(false, false));
    }

    @Test public void onlyLettingMoreInNeedsTheWarning() {
        assertTrue(DataRule.NEVER.warnsFor(DataRule.FREE)); assertTrue(DataRule.NEVER.warnsFor(DataRule.ALL)); assertTrue(DataRule.FREE.warnsFor(DataRule.ALL));
        assertFalse(DataRule.ALL.warnsFor(DataRule.FREE)); assertFalse(DataRule.ALL.warnsFor(DataRule.NEVER)); assertFalse(DataRule.FREE.warnsFor(DataRule.NEVER)); for (DataRule one : DataRule.values()) assertFalse(one.warnsFor(one));
    }

    @Test public void everyRequestIsStrictUntilItIsLetThrough() {
        OpenRouterRequest exact = OpenRouterRequest.approved("a/b", "example", 100, "Hello", true);
        for (OpenRouterRequest one : new OpenRouterRequest[]{plain(), plain().routedBy(RouterMode.SMART, ""), plain().routedBy(RouterMode.CODE, RouterMode.session("x")), plain().routedBy(RouterMode.FREE, ""), exact}) {
            assertTrue(strict(body(one))); assertFalse(one.mayKeep); assertSame("nothing changes without a yes", one, one.letKeep(false));
            OpenRouterRequest let = one.letKeep(true); assertTrue(body(let), open(body(let))); assertTrue(let.mayKeep);
            // Nothing else is different: the price limits and the rest of the message stay.
            assertEquals(body(one).replace("\"data_collection\":\"deny\",\"zdr\":true,", ""), body(let));
            assertThrows(IllegalArgumentException.class, () -> let.letKeep(true));
        }
        assertThrows("the mode comes first", IllegalArgumentException.class, () -> plain().letKeep(true).routedBy(RouterMode.CODE, ""));
        assertThrows("a person's own server has nothing to do with it", IllegalArgumentException.class, () -> OpenRouterRequest.forServer("", "Hello", OpenRouterHistory.empty(), "", Collections.<OpenRouterRequest.Source>emptyList(), OpenRouterRequest.Extras.NONE, "").letKeep(true));
    }

    @Test public void toolStepsFollowTheirMessage() {
        ToolOffer offer = new ToolOffer(Collections.singletonList(new ToolOffer.Item(1, 7, "Family calendar", McpToolTest.tool("add.event", "Adds"))));
        ToolCalls.Round round = new ToolCalls.Round("", "", Collections.singletonList(new ToolCalls.Call("c", "s1_add_event", "{}")), Collections.singletonList("\"data_collection\":\"deny\",\"zdr\":true,"));
        for (RouterMode mode : new RouterMode[]{RouterMode.SMART, RouterMode.CODE, RouterMode.FREE}) for (String answered : new String[]{"a/b", null}) {
            assertTrue(strict(body(plain().routedBy(mode, "").offering(offer).after(round, answered))));
            OpenRouterRequest let = plain().routedBy(mode, "").letKeep(true).offering(offer).after(round, answered);
            assertTrue(let.mayKeep); assertTrue(body(let), open(body(let))); assertTrue("prices stay limited", body(let).contains("\"max_price\"")); assertTrue("what a tool said is not touched", body(let).contains("\\\"zdr\\\":true"));
        }
    }

    @Test public void picturesFollowItToo() {
        String model = ImageRequest.Quality.LOW.models.get(0);
        assertTrue(strict(new String(new ImageRequest("A boat", ImageRequest.Quality.LOW, ImageRequest.Shape.SQUARE, Collections.<byte[]>emptyList()).body(model), StandardCharsets.UTF_8)));
        assertTrue(open(new String(new ImageRequest("A boat", ImageRequest.Quality.LOW, ImageRequest.Shape.SQUARE, Collections.<byte[]>emptyList(), true).body(model), StandardCharsets.UTF_8)));
    }

    @Test public void aReplyStillSaysItAfterItWasSaved() throws Exception {
        OpenRouterHistory chat = OpenRouterHistory.empty();
        for (int i = 0; i < 2; i++) chat = chat.appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "q" + i, "a" + i, null), new OpenRouterRun("a/b", 1, 2, 0.5, 9, i == 1));
        List<OpenRouterHistory.Exchange> back = OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(chat)).exchanges();
        assertFalse(back.get(0).run.mayKeep); assertTrue(back.get(1).run.mayKeep); assertEquals(9, back.get(1).run.millis); assertEquals(0.5, back.get(1).run.cost, 0);
        // A chat without such a reply is written as before, so an older app can still read it.
        OpenRouterHistory old = OpenRouterHistory.empty().appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "q", "a", null), new OpenRouterRun("a/b", 1, 2, 0.5, 9));
        assertEquals(2, OpenRouterArchiveCodec.encode(old)[3]); assertEquals(8, OpenRouterArchiveCodec.encode(chat)[3]);
    }

    @Test public void theChoiceStaysOnThisPhone() { for (String name : new String[]{DataRule.KEPT, "free_keeps_data"}) assertFalse(name, AccountThings.isSetting(name)); }
}
