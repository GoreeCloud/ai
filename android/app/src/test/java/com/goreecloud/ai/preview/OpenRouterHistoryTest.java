package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;

public final class OpenRouterHistoryTest {
    private static LocalTurnController.Snapshot complete(long id, String prompt, String reply) {
        return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, reply, null);
    }
    @Test public void projectInstructionsGoFirstWordForWordOrNotAtAll() {
        OpenRouterHistory one = OpenRouterHistory.empty().append(complete(1, "First", "Reply"));
        String text = "Be \"brief\".\nUse metric\tunits. 😀";
        String expected = "\"messages\":[{\"role\":\"system\",\"content\":\"Be \\\"brief\\\".\\nUse metric\\tunits. 😀\"},{\"role\":\"user\",\"content\":\"First\"}";
        OpenRouterRequest automatic = OpenRouterRequest.automatic("Next", one, text, true);
        assertTrue(new String(automatic.body(), StandardCharsets.UTF_8).contains(expected));
        assertEquals(text, automatic.instructions);
        assertTrue(new String(OpenRouterRequest.approvedWithHistory("example/test-model", "example-provider", 512,
            "Next", one, text, true).body(), StandardCharsets.UTF_8).contains(expected));
        for (String none : new String[]{"", " \n\t "})
            assertArrayEquals(OpenRouterRequest.automatic("Next", one, true).body(), OpenRouterRequest.automatic("Next", one, none, true).body());
        assertFalse(new String(OpenRouterRequest.automatic("Next", one, true).body(), StandardCharsets.UTF_8).contains("system"));
        // Too long or invalid text is refused, never cut short or sent without it.
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Next", one, "x".repeat(16_385), true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Next", one, "bad\u0000", true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Next", one, null, true));
        assertEquals(16_384, OpenRouterRequest.automatic("Next", one, "x".repeat(16_384), true).instructions.length());
    }
    @Test public void reviewedHistorySerializesInOrderAndRemainsImmutable() {
        OpenRouterHistory empty = OpenRouterHistory.empty();
        OpenRouterHistory one = empty.append(complete(1, "First", "A \"reply\""));
        OpenRouterHistory two = one.append(complete(3, "Second", "Another reply"));
        OpenRouterRequest request = OpenRouterRequest.approvedWithHistory(
            "example/test-model", "example-provider", 512, "Follow up", two, true);
        String body = new String(request.body(), StandardCharsets.UTF_8);
        assertTrue(body.contains("\"messages\":[{\"role\":\"user\",\"content\":\"First\"},{\"role\":\"assistant\",\"content\":\"A \\\"reply\\\"\"},{\"role\":\"user\",\"content\":\"Second\"},{\"role\":\"assistant\",\"content\":\"Another reply\"},{\"role\":\"user\",\"content\":\"Follow up\"}]"));
        assertEquals(0, empty.exchanges().size());
        assertEquals(1, one.exchanges().size());
        assertEquals(2, request.history.exchanges().size());
        assertThrows(UnsupportedOperationException.class, () -> two.exchanges().clear());
        assertThrows(IllegalArgumentException.class, () -> request.requirePrompt("Different"));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approvedWithHistory(
            "example/test-model", "example-provider", 512, "Follow up", two, false));
        String single = new String(OpenRouterRequest.approved(
            "example/test-model", "example-provider", 512, "Follow up", true).body(), StandardCharsets.UTF_8);
        assertFalse(single.contains("First"));
        assertFalse(single.contains("Another reply"));
    }
    @Test public void automaticContextKeepsOnlyRecentWholeExchanges() {
        OpenRouterHistory h = OpenRouterHistory.empty();
        for (int i=1;i<=5;i++) h = h.append(complete(i,"q"+i,"x".repeat(9_998)));
        OpenRouterHistory recent = h.recentFor("Next");
        assertEquals(3,recent.exchanges().size());
        assertEquals("q3",recent.exchanges().get(0).prompt);
        assertEquals("q5",recent.exchanges().get(2).prompt);
        assertEquals(5,h.exchanges().size());
        assertEquals(0,OpenRouterHistory.empty().recentFor("Next").exchanges().size());
        OpenRouterHistory large = OpenRouterHistory.empty().append(complete(1,"q","x".repeat(60_000)));
        assertEquals(0,large.recentFor("Next").exchanges().size());
        // Storage holds far more than one request may resend.
        OpenRouterHistory stored = OpenRouterHistory.empty();
        while (!stored.full()) stored = stored.appendNext(complete(1,"q","x".repeat(60_000)));
        assertTrue(stored.exchanges().size() >= 7);
        final OpenRouterHistory many = stored;
        assertThrows(IllegalArgumentException.class, () -> many.checkNextPrompt("Next"));
        assertEquals("Next", new String(OpenRouterRequest.automatic("Next", many.recentFor("Next"), true).body(),
                StandardCharsets.UTF_8).replaceAll(".*\"content\":\"(Next)\".*", "$1"));
    }
    @Test public void repliesWithControlCharactersStayStorable() {
        assertEquals("a\nb\nc\td", OpenRouterHistory.storable("a\r\nb\rc\td\u0007"));
        OpenRouterHistory h = OpenRouterHistory.empty().appendNext(complete(1,"q","one\r\ntwo"));
        assertEquals("one\ntwo", h.exchanges().get(0).reply);
        assertFalse(h.full());
    }
    @Test public void chatTitlesAreShortSingleLines() {
        assertEquals("what's four plus four", ChatLibrary.title("  what's four\n plus\tfour "));
        assertEquals("Chat", ChatLibrary.title(" \n "));
        String title = ChatLibrary.title("\ud83d\ude00".repeat(100));
        assertEquals(61, title.codePointCount(0, title.length()));
        assertTrue(title.getBytes(StandardCharsets.UTF_8).length <= ChatLibrary.MAX_TITLE_BYTES);
        assertEquals(ChatLibrary.IMPORTED.length(), ChatLibrary.newId().length());
    }
    @Test public void rejectsIncompleteAndDuplicateExchanges() {
        OpenRouterHistory h = OpenRouterHistory.empty().append(complete(2,"Prompt","Reply"));
        for (LocalTurnController.Phase phase : new LocalTurnController.Phase[]{
                LocalTurnController.Phase.RUNNING, LocalTurnController.Phase.CANCELLED,
                LocalTurnController.Phase.FAILED, LocalTurnController.Phase.IDLE}) {
            assertThrows(IllegalArgumentException.class, () -> h.append(
                new LocalTurnController.Snapshot(3,phase,"Prompt","Partial",null)));
        }
        assertThrows(IllegalArgumentException.class, () -> h.append(complete(2,"Duplicate","Reply")));
        assertThrows(IllegalArgumentException.class, () -> h.append(complete(1,"Old","Reply")));
        assertThrows(IllegalArgumentException.class, () -> h.append(complete(3,"Prompt","Invalid\u0000")));
    }
    @Test public void rejectsOverLimitWithoutTruncationOrMutation() {
        OpenRouterHistory h = OpenRouterHistory.empty();
        for (int i=1;i<=OpenRouterHistory.MAX_EXCHANGES;i++) h = h.append(complete(i,"Question","Answer"));
        final OpenRouterHistory full = h;
        assertThrows(IllegalArgumentException.class, () -> full.append(complete(OpenRouterHistory.MAX_EXCHANGES + 1,"Question","Answer")));
        assertEquals(OpenRouterHistory.MAX_EXCHANGES,full.exchanges().size());
        assertTrue(full.full());
        assertFalse(OpenRouterHistory.empty().full());
        OpenRouterHistory large = OpenRouterHistory.empty().append(complete(1,"q","x".repeat(65_534)));
        assertThrows(IllegalArgumentException.class, () -> large.checkNextPrompt("😀"));
        assertEquals(2,large.append(complete(2,"q","x")).exchanges().size());
        assertEquals(1,large.exchanges().size());
        assertThrows(IllegalArgumentException.class, () -> OpenRouterHistory.empty().append(complete(1,"q","x".repeat(65_537))));
    }
}
