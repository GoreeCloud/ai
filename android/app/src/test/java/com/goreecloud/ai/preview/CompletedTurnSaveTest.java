package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class CompletedTurnSaveTest {
    private static final class Provider implements LocalTurnSession.ProviderCall {
        LocalTurnSession.Listener listener;
        @Override public void start(String prompt,LocalTurnSession.Listener listener) { this.listener=listener; }
        @Override public void requestStop() {}
    }
    private static final class Sink implements CompletedTurnSave.Destination {
        int attempts;
        long id,revision;
        String prompt,reply;
        boolean fail;
        @Override public void append(long id,long revision,String prompt,String reply) {
            attempts++; this.id=id; this.revision=revision; this.prompt=prompt; this.reply=reply;
            if(fail) throw new IllegalStateException("Synthetic persistence failure");
        }
    }
    private static Provider completed(LocalTurnSession session,String prompt,String reply) {
        Provider p=new Provider(); session.start(prompt,p); p.listener.onText(reply); p.listener.onComplete(); return p;
    }
    @Test public void explicitReviewOnlyThenOneWrite() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        completed(session,"Synthetic prompt","Synthetic reply");
        CompletedTurnSave.Review r=gate.prepare(17,3);
        assertEquals(0,sink.attempts);
        gate.confirm(r);
        assertEquals(1,sink.attempts); assertEquals(17,sink.id); assertEquals(3,sink.revision);
        assertEquals("Synthetic prompt",sink.prompt); assertEquals("Synthetic reply",sink.reply);
        assertThrows(IllegalStateException.class,()->gate.confirm(r));
        assertThrows(IllegalStateException.class,()->gate.prepare(18,0));
        assertEquals(1,sink.attempts);
    }
    @Test public void runningCancelledFailedAndIdleCannotBeSaved() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        assertThrows(IllegalStateException.class,()->gate.prepare(1,0));
        Provider p=new Provider(); long id=session.start("test",p); p.listener.onText("partial");
        assertThrows(IllegalStateException.class,()->gate.prepare(1,0));
        session.cancel(id); p.listener.onComplete();
        assertThrows(IllegalStateException.class,()->gate.prepare(1,0));
        Provider f=new Provider(); session.start("test",f); f.listener.onText("partial"); f.listener.onFailure();
        assertThrows(IllegalStateException.class,()->gate.prepare(1,0));
        assertEquals(0,sink.attempts);
    }
    @Test public void cancelledOrReplacedApprovalDoesNotWrite() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        completed(session,"test","reply");
        CompletedTurnSave.Review old=gate.prepare(1,0); gate.cancel();
        assertThrows(IllegalStateException.class,()->gate.confirm(old));
        CompletedTurnSave.Review a=gate.prepare(1,0), b=gate.prepare(2,5);
        gate.cancel(a); // A disposed old dialog must not revoke a newer review.
        assertThrows(IllegalStateException.class,()->gate.confirm(a));
        assertEquals(0,sink.attempts);
        gate.confirm(b); assertEquals(2,sink.id); assertEquals(5,sink.revision);
    }
    @Test public void newTurnInvalidatesPreviousReview() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        completed(session,"old","old reply"); CompletedTurnSave.Review old=gate.prepare(1,0);
        completed(session,"new","new reply");
        assertThrows(IllegalStateException.class,()->gate.confirm(old));
        assertEquals(0,sink.attempts);
        gate.confirm(gate.prepare(1,0)); assertEquals("new reply",sink.reply);
    }
    @Test public void storageFailureCannotBeBlindlyRetried() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink(); sink.fail=true;
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        completed(session,"test","reply"); CompletedTurnSave.Review r=gate.prepare(1,0);
        assertThrows(IllegalStateException.class,()->gate.confirm(r));
        assertThrows(IllegalStateException.class,()->gate.confirm(r));
        assertThrows(IllegalStateException.class,()->gate.prepare(1,1));
        assertEquals(1,sink.attempts);
    }
    @Test public void invalidDestinationAndOversizedUnicodeRejectedBeforeReview() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        completed(session,"test","reply");
        assertThrows(IllegalArgumentException.class,()->gate.prepare(0,0));
        assertThrows(IllegalArgumentException.class,()->gate.prepare(1,-1));
        completed(session,"é".repeat(2049),"reply");
        assertThrows(IllegalArgumentException.class,()->gate.prepare(1,0));
        assertEquals(0,sink.attempts);
    }
    @Test public void expiredReviewDistinguishesNoWriteFromUncertainWrite() {
        LocalTurnSession session = new LocalTurnSession();
        Sink sink = new Sink();
        CompletedTurnSave gate = new CompletedTurnSave(session, sink);
        completed(session, "test", "reply");
        CompletedTurnSave.Review stale = gate.prepare(1, 0);
        CompletedTurnSave.Review current = gate.prepare(2, 0);
        assertEquals(CompletedTurnSave.Outcome.REVIEW_EXPIRED, gate.confirmForReview(stale));
        assertEquals(0, sink.attempts);
        sink.fail = true;
        assertEquals(CompletedTurnSave.Outcome.SAVE_UNCONFIRMED, gate.confirmForReview(current));
        assertEquals(1, sink.attempts);
        assertEquals(CompletedTurnSave.Outcome.SAVE_UNCONFIRMED, gate.confirmForReview(current));
        assertEquals(1, sink.attempts);
        CompletedTurnSave other = new CompletedTurnSave(session, sink);
        assertEquals(CompletedTurnSave.Outcome.REVIEW_EXPIRED, other.confirmForReview(current));
        assertEquals(1, sink.attempts);
        sink.fail = false;
        completed(session, "next", "reply");
        assertEquals(CompletedTurnSave.Outcome.SAVED, gate.confirmForReview(gate.prepare(2, 1)));
        assertEquals(2, sink.attempts);
    }

    @Test public void visibleEligibilityNeverReadsOrWritesAndBlocksAttemptedTurn() {
        LocalTurnSession session=new LocalTurnSession(); Sink sink=new Sink();
        CompletedTurnSave gate=new CompletedTurnSave(session,sink);
        assertFalse(gate.canReview(session.snapshot().id));
        Provider p=new Provider(); long id=session.start("test",p);
        assertFalse(gate.canReview(id));
        p.listener.onText("reply"); p.listener.onComplete();
        assertTrue(gate.canReview(id)); assertFalse(gate.canReview(id+1));
        CompletedTurnSave.Review review=gate.prepare(17,3);
        assertNull(gate.outcomeOf(review)); assertEquals(0,sink.attempts);
        gate.cancel(review); assertTrue(gate.canReview(id));
        review=gate.prepare(17,3); sink.fail=true;
        assertEquals(CompletedTurnSave.Outcome.SAVE_UNCONFIRMED,gate.confirmForReview(review));
        assertEquals(CompletedTurnSave.Outcome.SAVE_UNCONFIRMED,gate.outcomeOf(review));
        assertFalse(gate.canReview(id)); assertEquals(1,sink.attempts);
        CompletedTurnSave other=new CompletedTurnSave(session,sink);
        assertNull(other.outcomeOf(review));
        completed(session,"next","reply"); assertTrue(gate.canReview(session.snapshot().id));
        assertFalse(gate.canReview(id)); assertEquals(1,sink.attempts);
    }

    @Test public void slowStorageDoesNotHoldGateOrSessionMonitor() throws Exception {
        LocalTurnSession session=new LocalTurnSession();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger attempts=new java.util.concurrent.atomic.AtomicInteger();
        CompletedTurnSave gate=new CompletedTurnSave(session,(id,rev,prompt,reply)->{
            attempts.incrementAndGet(); entered.countDown();
            try {
                if(!release.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Synthetic timeout");
            } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
        });
        completed(session,"test","reply");
        long id=session.snapshot().id;
        CompletedTurnSave.Review review=gate.prepare(1,0);
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<CompletedTurnSave.Outcome> save=pool.submit(()->gate.confirmForReview(review));
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS));
            pool.submit(()->{
                assertEquals(id,session.snapshot().id);
                assertFalse(gate.canReview(id));
                assertEquals(CompletedTurnSave.Outcome.SAVE_IN_PROGRESS,gate.confirmForReview(review));
                gate.cancel(review);
                assertThrows(IllegalStateException.class,()->gate.prepare(2,0));
                assertEquals(1,attempts.get());
            }).get(2,java.util.concurrent.TimeUnit.SECONDS);
            release.countDown();
            assertEquals(CompletedTurnSave.Outcome.SAVED,save.get(3,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(CompletedTurnSave.Outcome.SAVED,gate.confirmForReview(review));
            assertEquals(1,attempts.get());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

}
