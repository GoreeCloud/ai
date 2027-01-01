package com.goreecloud.ai.preview;

import static com.goreecloud.ai.preview.LocalTurnController.Failure.*;
import static com.goreecloud.ai.preview.LocalTurnController.Phase.*;
import static com.goreecloud.ai.preview.LocalTurnSession.Cancellation.*;
import static org.junit.Assert.*;
import org.junit.Test;

public final class LocalTurnSessionTest {
    private static final class Fake implements LocalTurnSession.ProviderCall {
        LocalTurnSession.Listener listener;
        int stopped;
        boolean failStart;
        boolean failStop;
        String sent;

        @Override public void start(String prompt, LocalTurnSession.Listener receiver) {
            sent = prompt;
            listener = receiver;
            if (failStart) throw new IllegalStateException("synthetic detail");
        }

        @Override public void requestStop() {
            stopped++;
            listener.onText("late from stop");
            listener.onComplete();
            if (failStop) throw new IllegalStateException("synthetic stop detail");
        }
    }

    @Test public void explicitCancelReachesExactlyOneProviderAndDropsLateText() {
        LocalTurnSession session = new LocalTurnSession();
        Fake one = new Fake();
        long id = session.start("only this prompt", one);
        one.listener.onText("partial");
        assertEquals("only this prompt", one.sent);
        assertEquals(REQUESTED, session.cancel(id));
        assertEquals(NOT_RUNNING, session.cancel(id));
        assertEquals(1, one.stopped);
        assertEquals(CANCELLED, session.snapshot().phase);
        assertEquals("partial", session.snapshot().reply);
        Fake two = new Fake();
        long next = session.start("fresh", two);
        one.listener.onFailure();
        assertEquals(NOT_RUNNING, session.cancel(id));
        two.listener.onText("clean");
        two.listener.onComplete();
        assertEquals(next, session.snapshot().id);
        assertEquals("clean", session.snapshot().reply);
        assertEquals(COMPLETE, session.snapshot().phase);
        assertEquals(0, two.stopped);
    }

    @Test public void localCancelDoesNotClaimProviderStoppedOnException() {
        LocalTurnSession session = new LocalTurnSession();
        Fake provider = new Fake();
        provider.failStop = true;
        long id = session.start("local only", provider);
        assertEquals(PROVIDER_STOP_FAILED, session.cancel(id));
        assertEquals(CANCELLED, session.snapshot().phase);
        assertEquals("", session.snapshot().reply);
        assertEquals(1, provider.stopped);
    }

    @Test public void overflowRequestsStopWithoutAnUnboundedReply() {
        LocalTurnSession session = new LocalTurnSession();
        Fake provider = new Fake();
        session.start("bounded", provider);
        provider.listener.onText("a".repeat(LocalTurnController.MAX_REPLY_CHARS + 1));
        provider.listener.onText("after stop");
        assertEquals(1, provider.stopped);
        assertEquals(FAILED, session.snapshot().phase);
        assertEquals(REPLY_LIMIT, session.snapshot().failure);
        assertEquals("", session.snapshot().reply);
    }

    @Test public void startFailureIsSanitizedAndNeverFallsBack() {
        LocalTurnSession session = new LocalTurnSession();
        Fake provider = new Fake();
        provider.failStart = true;
        session.start("one provider", provider);
        assertEquals(1, provider.stopped);
        assertEquals(TRANSPORT, session.snapshot().failure);
        assertEquals("", session.snapshot().reply);
        assertTrue(session.clear());
        assertEquals(IDLE, session.snapshot().phase);
    }

    @Test public void concurrentStartCannotOverwriteTheSuppliedProvider() {
        LocalTurnSession session = new LocalTurnSession();
        Fake one = new Fake();
        Fake two = new Fake();
        session.start("one", one);
        assertThrows(IllegalStateException.class, () -> session.start("two", two));
        assertEquals(null, two.sent);
        one.listener.onText("done");
        one.listener.onComplete();
        assertEquals(COMPLETE, session.snapshot().phase);
        assertEquals("done", session.snapshot().reply);
    }
    @Test public void preservesProtocolFailureAndRejectsLateFailureAfterCancellation() {
        for (LocalGatewayReply.Result result : new LocalGatewayReply.Result[] {
                LocalGatewayReply.Result.INVALID_REPLY, LocalGatewayReply.Result.INCOMPLETE,
                LocalGatewayReply.Result.LIMIT, LocalGatewayReply.Result.READ_FAILED}) {
            LocalTurnController.Failure expected;
            switch (result) {
                case INVALID_REPLY: expected = LocalTurnController.Failure.INVALID_REPLY; break;
                case INCOMPLETE: expected = LocalTurnController.Failure.INCOMPLETE_REPLY; break;
                case LIMIT: expected = LocalTurnController.Failure.REPLY_LIMIT; break;
                default: expected = LocalTurnController.Failure.TRANSPORT;
            }
            LocalTurnSession session = new LocalTurnSession();
            LocalTurnSession.Listener[] captured = {null};
            LocalTurnSession.ProviderCall provider = new LocalTurnSession.ProviderCall() {
                @Override public void start(String prompt, LocalTurnSession.Listener listener) {
                    captured[0] = listener;
                }
                @Override public void requestStop() {}
            };
            session.start("fixture", provider);
            captured[0].onFailure(LocalGatewayTurnCall.failureFor(result));
            assertEquals(LocalTurnController.Phase.FAILED, session.snapshot().phase);
            assertEquals(expected, session.snapshot().failure);
            long next = session.start("next fixture", provider);
            assertEquals(LocalTurnSession.Cancellation.REQUESTED, session.cancel(next));
            captured[0].onFailure(expected);
            assertEquals(LocalTurnController.Phase.CANCELLED, session.snapshot().phase);
            assertNull(session.snapshot().failure);
        }
    }

    @Test public void socketTimeoutBeforeOrDuringStreamingIsNotATruncatedReply() {
        for (boolean failAtOpen : new boolean[]{true, false}) {
            LocalTurnSession session = new LocalTurnSession();
            java.util.ArrayDeque<Runnable> worker = new java.util.ArrayDeque<>();
            session.start("fixture", new LocalGatewayTurnCall(worker::add,
                    new LocalGatewayTurnCall.StreamSource() {
                        @Override public java.io.Reader open(String prompt) throws java.io.IOException {
                            if (failAtOpen) throw new java.net.SocketTimeoutException("synthetic open");
                            return new java.io.Reader() {
                                @Override public int read(char[] buffer, int offset, int length)
                                        throws java.io.IOException {
                                    throw new java.net.SocketTimeoutException("synthetic read");
                                }

                                @Override public void close() {}
                            };
                        }

                        @Override public void requestStop() {}
                    }));
            worker.removeFirst().run();
            assertEquals(LocalTurnController.Phase.FAILED, session.snapshot().phase);
            assertEquals(LocalTurnController.Failure.TIMEOUT, session.snapshot().failure);
            assertEquals("", session.snapshot().reply);
        }
    }

}
