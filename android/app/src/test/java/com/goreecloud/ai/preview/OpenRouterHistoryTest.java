package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;

public final class OpenRouterHistoryTest {
    private static LocalTurnController.Snapshot complete(long id, String prompt, String reply) {
        return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, reply, null);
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
        assertThrows(IllegalArgumentException.class, () -> full.append(complete(9,"Question","Answer")));
        assertEquals(8,full.exchanges().size());
        OpenRouterHistory large = OpenRouterHistory.empty().append(complete(1,"q","x".repeat(65_534)));
        assertThrows(IllegalArgumentException.class, () -> large.checkNextPrompt("😀"));
        assertThrows(IllegalArgumentException.class, () -> large.append(complete(2,"q","x")));
        assertEquals(1,large.exchanges().size());
        assertThrows(IllegalArgumentException.class, () -> OpenRouterHistory.empty().append(complete(1,"q","x".repeat(65_536))));
    }
}
