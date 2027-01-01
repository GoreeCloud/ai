package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class DebugQualificationTurnTest {
    @Test public void leavingDropsPartialTurnAndIgnoresLateCallbacks() {
        Fixture provider = new Fixture();
        DebugQualificationTurn turn = new DebugQualificationTurn("Synthetic question", provider);
        provider.listener.onText("partial reply");
        assertEquals("partial reply", turn.snapshot().reply);
        assertEquals(LocalTurnSession.Cancellation.REQUESTED, turn.abandon());
        provider.listener.onText("must not appear");
        provider.listener.onComplete();
        turn.close();
        assertEquals(1, provider.stopRequests);
        assertEmpty(turn);
    }

    @Test public void stopFailureDoesNotRetainThePromptOrReply() {
        Fixture provider = new Fixture();
        provider.failStop = true;
        DebugQualificationTurn turn = new DebugQualificationTurn("Synthetic question", provider);
        provider.listener.onText("partial reply");
        assertEquals(LocalTurnSession.Cancellation.PROVIDER_STOP_FAILED, turn.abandon());
        provider.listener.onFailure();
        assertEmpty(turn);
        assertEquals(1, provider.stopRequests);
    }

    @Test public void closingCompletedTurnClearsWithoutStoppingProvider() {
        Fixture provider = new Fixture();
        DebugQualificationTurn turn = new DebugQualificationTurn("Synthetic question", provider);
        provider.listener.onText("answer");
        provider.listener.onComplete();
        assertEquals(LocalTurnController.Phase.COMPLETE, turn.snapshot().phase);
        turn.close();
        assertEmpty(turn);
        assertEquals(0, provider.stopRequests);
    }

    @Test public void refusalDoesNotEnqueueNetworkOrStopWork() {
        assertThrows(IllegalArgumentException.class, () -> DebugQualificationTurn.begin(
                32123, "invalid", "Synthetic question",
                ignored -> fail("Read enqueued"), ignored -> fail("Stop enqueued")));
    }

    @Test public void preparedCallOnlyQueuesOnExplicitStartAndCanCancelBeforeOpen() {
        String token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        java.util.ArrayDeque<Runnable> queued = new java.util.ArrayDeque<>();
        LocalTurnSession session = new LocalTurnSession();
        LocalTurnSession.ProviderCall call = DebugQualificationTurn.prepareCall(
                32123, token, "Synthetic question", queued::addLast,
                ignored -> fail("No active connection to stop"));
        assertTrue(queued.isEmpty());
        long id = session.start("Synthetic question", call);
        assertEquals(1, queued.size());
        assertEquals(LocalTurnSession.Cancellation.REQUESTED, session.cancel(id));
        queued.removeFirst().run();
        assertEquals(LocalTurnController.Phase.CANCELLED, session.snapshot().phase);
        assertEquals("", session.snapshot().reply);
    }

    @Test public void historySelectionRejectsAnIncompleteTurnBeforeEnqueue() {
        String token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        LocalTurnController turns = new LocalTurnController();
        turns.begin("unfinished");
        assertThrows(IllegalArgumentException.class, () -> DebugQualificationTurn.beginWithSelectedHistory(
                32123, token, "follow-up",
                ignored -> fail("Read enqueued"), ignored -> fail("Stop enqueued"), turns.snapshot()));
    }

    private static void assertEmpty(DebugQualificationTurn turn) {
        assertEquals("", turn.snapshot().prompt);
        assertEquals("", turn.snapshot().reply);
        assertEquals(LocalTurnController.Phase.IDLE, turn.snapshot().phase);
    }

    private static final class Fixture implements LocalTurnSession.ProviderCall {
        LocalTurnSession.Listener listener;
        int stopRequests;
        boolean failStop;

        @Override public void start(String prompt, LocalTurnSession.Listener receiver) {
            assertEquals("Synthetic question", prompt);
            listener = receiver;
        }

        @Override public void requestStop() {
            stopRequests++;
            if (failStop) throw new IllegalStateException("Synthetic stop failure");
        }
    }
}
