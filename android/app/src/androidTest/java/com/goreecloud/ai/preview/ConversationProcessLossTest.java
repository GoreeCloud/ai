package com.goreecloud.ai.preview;

import android.content.Context;
import android.database.DatabaseUtils;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** Two invocations on the guarded disposable emulator; never opens the app's normal database. */
public final class ConversationProcessLossTest {
    private static final String DB="gcai-process-loss-fixture.db";

    @Test public void runPhase() {
        Bundle args=InstrumentationRegistry.getArguments();
        assertEquals("fresh-hosted-emulator",args.getString("gcLossFixture"));
        String nonce=args.getString("gcLossNonce","");
        assertTrue(nonce.matches("[a-f0-9]{16}"));
        var boundary=PersonalConversationStore.SaveBoundary.valueOf(args.getString("gcLossBoundary",""));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(context.getDatabasePath(PersonalConversationStore.DATABASE).exists());
        String role=args.getString("gcLossPhase","");
        if ("writer".equals(role)) {
            assertFalse(context.getDatabasePath(DB).exists());
            write(context,nonce,boundary);
        } else if ("verify".equals(role)) {
            assertTrue(context.getDatabasePath(DB).isFile());
            int writerPid=Integer.parseInt(args.getString("gcLossWriterPid",""));
            assertTrue(writerPid>0 && writerPid!=Process.myPid());
            verify(context,nonce,boundary);
            assertTrue(context.deleteDatabase(DB));
        } else {
            fail("Unknown process-loss phase");
        }
    }

    private void write(Context context,String nonce,PersonalConversationStore.SaveBoundary requested) {
        try(PersonalConversationStore store=new PersonalConversationStore(context,true)) {
            long target=store.create("Target "+nonce), other=store.create("Unrelated "+nonce);
            assertEquals(1L,target);
            assertEquals(2L,other);
            store.appendCompleted(other,0,"Other question","Other answer");
            String[] settings={null};
            store.appendRecoverable(target,0,"Synthetic question","Synthetic answer",(boundary,writer)-> {
                if (settings[0]==null || writer.inTransaction()) {
                    String journal=DatabaseUtils.stringForQuery(writer,"PRAGMA journal_mode",null);
                    long synchronous=DatabaseUtils.longForQuery(writer,"PRAGMA synchronous",null);
                    assertTrue(journal.matches("[a-z]+") && synchronous>=0 && synchronous<=3);
                    settings[0]=writer.getVersion()+":"+journal+":"+synchronous;
                }
                if (boundary!=requested) return;
                Bundle marker=new Bundle();
                marker.putString("gcai_loss",nonce+":"+boundary.name()+":"+Process.myPid()+":"+settings[0]);
                InstrumentationRegistry.getInstrumentation().sendStatus(9,marker);
                SystemClock.sleep(75_000L);
                fail("Outer process stop did not occur");
            });
            fail("Expected to pause at requested save boundary");
        }
    }

    private void verify(Context context,String nonce,PersonalConversationStore.SaveBoundary boundary) {
        boolean committed=boundary==PersonalConversationStore.SaveBoundary.TURN_COMMITTED;
        long revision=committed?1:0;
        for(int reopen=0;reopen<2;reopen++) {
            try(PersonalConversationStore store=new PersonalConversationStore(context,true)) {
                assertEquals(2,store.getReadableDatabase().getVersion());
                assertEquals("Target "+nonce,store.read(1).title);
                assertEquals(revision,store.read(1).revision);
                var records=store.recoveryAttempts(1);
                assertEquals(1,records.size());
                assertEquals(0,records.get(0).expectedRevision);
                var turns=store.turns(1,revision);
                if(committed) {
                    assertEquals(1,turns.size());
                    assertEquals("Synthetic question",turns.get(0).prompt);
                    assertEquals("Synthetic answer",turns.get(0).reply);
                    assertNotNull(records.get(0).saved);
                    assertEquals(turns.get(0).id,records.get(0).saved.turnId);
                    assertEquals(1,records.get(0).saved.savedRevision);
                } else {
                    assertTrue(turns.isEmpty());
                    assertNull(records.get(0).saved);
                }
                assertEquals("Unrelated "+nonce,store.read(2).title);
                assertEquals(1,store.turns(2,1).size());
                assertEquals("Other answer",store.turns(2,1).get(0).reply);
                assertTrue(store.recoveryAttempts(2).isEmpty());
            }
        }
    }
}
