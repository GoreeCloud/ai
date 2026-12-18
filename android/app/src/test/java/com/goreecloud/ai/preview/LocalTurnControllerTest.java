package com.goreecloud.ai.preview;

import static com.goreecloud.ai.preview.LocalTurnController.Failure.*;
import static com.goreecloud.ai.preview.LocalTurnController.Phase.*;
import static org.junit.Assert.*;
import org.junit.Test;

public final class LocalTurnControllerTest {
    @Test public void completesOnlyAfterOrderedResponseText() {
        LocalTurnController c = new LocalTurnController();
        long id = c.begin("  synthetic prompt  ");
        assertTrue(c.append(id, "synthetic "));
        LocalTurnController.Snapshot first = c.snapshot();
        assertTrue(c.append(id, "reply"));
        assertTrue(c.complete(id));
        assertFalse(c.append(id, " late"));
        assertEquals("synthetic ", first.reply);
        assertEquals("synthetic reply", c.snapshot().reply);
        assertEquals("  synthetic prompt  ", c.snapshot().prompt);
        assertEquals(COMPLETE, c.snapshot().phase);
    }

    @Test public void cancelRejectsOldCallbacksAndRestartDoesNotMixReplies() {
        LocalTurnController c = new LocalTurnController();
        long one = c.begin("one");
        assertTrue(c.append(one, "partial"));
        assertTrue(c.cancel(one));
        assertEquals(CANCELLED, c.snapshot().phase);
        assertEquals("partial", c.snapshot().reply);
        long two = c.begin("two");
        assertTrue(two > one);
        assertFalse(c.append(one, "late"));
        assertFalse(c.complete(one));
        assertFalse(c.cancel(one));
        assertFalse(c.fail(one));
        assertEquals("", c.snapshot().reply);
        assertEquals(RUNNING, c.snapshot().phase);
    }

    @Test public void boundsReplyBeforeAppendingAndBlocksFurtherCallbacks() {
        LocalTurnController c = new LocalTurnController();
        long id = c.begin("bound");
        assertTrue(c.append(id, "a".repeat(LocalTurnController.MAX_REPLY_CHARS)));
        assertFalse(c.append(id, "overflow"));
        assertEquals(FAILED, c.snapshot().phase);
        assertEquals(REPLY_LIMIT, c.snapshot().failure);
        assertEquals(LocalTurnController.MAX_REPLY_CHARS, c.snapshot().reply.length());
        assertFalse(c.complete(id));
    }

    @Test public void emptyCompletionAndTransportFailureAreDistinctAndSanitized() {
        LocalTurnController c = new LocalTurnController();
        long id = c.begin("empty");
        assertFalse(c.append(id, null));
        assertTrue(c.append(id, " \t"));
        assertFalse(c.complete(id));
        assertEquals(EMPTY_REPLY, c.snapshot().failure);
        long next = c.begin("failed");
        assertTrue(c.fail(next));
        assertEquals(TRANSPORT, c.snapshot().failure);
        assertEquals("", c.snapshot().reply);
        assertFalse(c.complete(next));
    }

    @Test public void invalidRequestsCannotReplaceActiveOrPreviousState() {
        LocalTurnController c = new LocalTurnController();
        assertThrows(IllegalArgumentException.class, () -> c.begin(" \u00a0"));
        assertThrows(IllegalArgumentException.class, () -> c.begin("x".repeat(LocalTurnController.MAX_PROMPT_CHARS + 1)));
        assertEquals(IDLE, c.snapshot().phase);
        long id = c.begin("valid");
        assertThrows(IllegalStateException.class, () -> c.begin("competing"));
        assertFalse(c.clear());
        assertEquals(id, c.snapshot().id);
        assertEquals("valid", c.snapshot().prompt);
        assertTrue(c.cancel(id));
        assertTrue(c.clear());
        assertEquals(IDLE, c.snapshot().phase);
        assertEquals("", c.snapshot().prompt);
        assertFalse(c.append(id, "late"));
    }
}
