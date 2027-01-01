package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ChatRoomTest {
    private static final int LIMIT = OpenRouterHistory.SHORT_CONTEXT_BYTES;
    private static OpenRouterHistory chat(int... replies) {
        OpenRouterHistory chat = OpenRouterHistory.empty();
        for (int i = 0; i < replies.length; i++) chat = chat.append(new LocalTurnController.Snapshot(i + 1,
                LocalTurnController.Phase.COMPLETE, "Why?", "é".repeat(replies[i] / 2), null));
        return chat;
    }
    private static ChatRoom room(OpenRouterHistory chat, String prompt, int limit) { return ChatRoom.of(ChatRoom.sizes(chat), prompt, limit); }

    @Test public void saysWhenThereIsRoomWhenItIsAlmostGoneAndWhenItIsFull() {
        ChatRoom open = room(chat(4_000, 4_000), "", LIMIT);
        assertEquals(ChatRoom.State.OPEN, open.state);
        assertEquals(8_008, open.used);
        assertEquals(24, open.percent);
        assertEquals(0, open.left);
        // Nothing is left out yet, so it warns and never says full.
        assertEquals(ChatRoom.State.OPEN, room(chat(LIMIT * 79 / 100 / 2 * 2), "", LIMIT).state);
        assertEquals(ChatRoom.State.ALMOST, room(chat(26_300), "", LIMIT).state);
        ChatRoom brim = room(chat(LIMIT - 4), "", LIMIT);
        assertEquals(ChatRoom.State.ALMOST, brim.state);
        assertEquals(99, brim.percent);
        assertEquals(0, brim.left);
        ChatRoom full = room(chat(20_000, 20_000, 2_000), "", LIMIT);
        assertEquals(ChatRoom.State.FULL, full.state);
        assertEquals(100, full.percent);
        assertEquals(1, full.left);
        assertEquals(1, room(chat(2), "", LIMIT).percent);
    }
    @Test public void whatIsBeingTypedTakesRoomToo() {
        OpenRouterHistory chat = chat(LIMIT - 4);
        assertEquals(0, room(chat, "", LIMIT).left);
        assertEquals(1, room(chat, "x", LIMIT).left);
        assertEquals(ChatRoom.State.FULL, room(chat, "x", LIMIT).state);
    }
    @Test public void agreesWithWhatIsReallySent() {
        java.util.Random random = new java.util.Random(7);
        for (int round = 0; round < 300; round++) {
            int[] replies = new int[1 + random.nextInt(12)];
            for (int i = 0; i < replies.length; i++) replies[i] = 2 + random.nextInt(round % 3 == 0 ? 40_000 : 6_000);
            OpenRouterHistory chat = chat(replies);
            String prompt = "x".repeat(random.nextInt(8_000));
            for (int limit : new int[]{LIMIT, OpenRouterHistory.AUTOMATIC_CONTEXT_BYTES, OpenRouterHistory.MAX_CONTEXT_BYTES})
                assertEquals(chat.recentFor(prompt, limit).exchanges().size(), replies.length - room(chat, prompt, limit).left);
        }
    }
    @Test public void aChatWithOneAnswerTooLongToSendHasNothingInView() {
        ChatRoom room = room(chat(2_000, 60_000), "", LIMIT);
        assertEquals(2, room.left);
        assertEquals(0, room.used);
        assertEquals(ChatRoom.State.FULL, room.state);
    }
    @Test public void pagesAndCodeKeepMoreInView() {
        for (SmartRouter.Kind kind : SmartRouter.Kind.values()) {
            boolean more = kind == SmartRouter.Kind.BUILD || kind == SmartRouter.Kind.CODE || kind == SmartRouter.Kind.FILES;
            assertEquals(more ? 393_216 : 262_144, ChatRoom.limit(ChatRoom.Reach.NORMAL, kind, false));
            assertEquals(393_216, ChatRoom.limit(ChatRoom.Reach.NORMAL, kind, true));
            assertEquals(more ? 65_536 : 32_768, ChatRoom.limit(ChatRoom.Reach.SHORT, kind, false));
        }
    }
    @Test public void aReachThatNobodyKnowsIsTheNormalOne() {
        for (String name : new String[]{null, "", "short", "LONGER"}) assertEquals(ChatRoom.Reach.NORMAL, ChatRoom.Reach.named(name));
        assertEquals(ChatRoom.Reach.SHORT, ChatRoom.Reach.named("SHORT"));
        for (ChatRoom.Reach one : ChatRoom.Reach.values()) assertTrue(one.building <= OpenRouterHistory.MAX_CONTEXT_BYTES && one.usual <= one.building);
    }
    @Test public void tokensAreRoundedBecauseTheyAreEstimated() {
        assertEquals("0", ChatRoom.tokens(0));
        assertEquals("1", ChatRoom.tokens(1));
        assertEquals("99", ChatRoom.tokens(396));
        assertEquals("8,200", ChatRoom.tokens(32_768));
        assertEquals("16,400", ChatRoom.tokens(65_536));
    }
}
