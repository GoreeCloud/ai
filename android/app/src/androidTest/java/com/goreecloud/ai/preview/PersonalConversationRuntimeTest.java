package com.goreecloud.ai.preview;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteConstraintException;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** Disposable installation only; no existing user database may be touched. */
public final class PersonalConversationRuntimeTest {
    @Test public void explicitHistoryPersistsAndStaysScoped() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse("Requires a fresh disposable installation",context.getDatabasePath(PersonalConversationStore.DATABASE).exists());
        // Create the exact historical v1 schema only after the fresh-install guard.
        // Exercise SQLiteOpenHelper's real on-disk upgrade, not a simulated migration.
        try(SQLiteDatabase legacy=context.openOrCreateDatabase(PersonalConversationStore.DATABASE,Context.MODE_PRIVATE,null)) {
            legacy.setForeignKeyConstraintsEnabled(true);
            legacy.beginTransaction();
            try {
                legacy.execSQL("CREATE TABLE conversations (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, title TEXT NOT NULL)");
                legacy.execSQL("CREATE TABLE turns (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id INTEGER NOT NULL REFERENCES conversations(id) ON DELETE CASCADE, prompt TEXT NOT NULL, reply TEXT NOT NULL)");
                legacy.execSQL("CREATE INDEX conversation_turns ON turns(conversation_id,id)");
                legacy.execSQL("INSERT INTO conversations(id,revision,title) VALUES(1,1,'Legacy synthetic')");
                legacy.execSQL("INSERT INTO turns(conversation_id,prompt,reply) VALUES(1,'Legacy prompt','Legacy reply')");
                legacy.setVersion(1);
                legacy.setTransactionSuccessful();
            } finally { legacy.endTransaction(); }
        }
        long a,b;
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            assertEquals(2,store.getReadableDatabase().getVersion());
            assertEquals("Legacy synthetic",store.read(1).title);
            assertEquals(1,store.read(1).revision);
            assertEquals("Legacy prompt",store.turns(1,1).get(0).prompt);
            assertEquals("Legacy reply",store.turns(1,1).get(0).reply);
            assertNull(store.lookupReceipt(1,PersonalConversationStore.newReceiptId()));
            store.remove(1,1);
            a=store.create("Synthetic A"); b=store.create("Synthetic B");
            assertEquals(0,store.turns(a,0).size());
            store.appendCompleted(a,0,"First A","Reply A");
            LocalTurnSession session=new LocalTurnSession();
            session.start("First B",new LocalTurnSession.ProviderCall() {
                @Override public void start(String prompt,LocalTurnSession.Listener listener) {
                    listener.onText("Reply B"); listener.onComplete();
                }
                @Override public void requestStop() {}
            });
            CompletedTurnSave gate=new CompletedTurnSave(session,store::appendCompleted);
            CompletedTurnSave.Review review=gate.prepare(b,0);
            assertEquals(0,store.turns(b,0).size());
            gate.confirm(review);
            assertThrows(IllegalStateException.class,()->gate.confirm(review));
            assertEquals(1,store.turns(b,1).size());
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,0,"Stale","Rejected"));
            assertThrows(IllegalArgumentException.class,()->store.turns(a,0));
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,1," ","Rejected"));
            assertEquals(1,store.read(a).revision);
            store.rename(a,1,"Renamed A");
            assertThrows(IllegalArgumentException.class,()->store.remove(a,1));
            assertEquals(2,store.read(a).revision);
        }
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            assertEquals(2,store.conversations().size());
            assertEquals("Renamed A",store.read(a).title);
            assertEquals("Reply A",store.turns(a,2).get(0).reply);
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            for(int i=1;i<PersonalConversationStore.MAX_TURNS;i++)
                store.appendCompleted(a,1+i,"Synthetic prompt "+i,"Synthetic reply "+i);
            long rev=store.read(a).revision;
            assertEquals(64,store.turns(a,rev).size());
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,rev,"Overflow","Rejected"));
            assertEquals(rev,store.read(a).revision);
            // A valid approved attempt can fail after journaling; no text or duplicate pair is retained.
            for(int i=0;i<PersonalConversationStore.MAX_RECOVERY_ATTEMPTS;i++)
                assertThrows(IllegalArgumentException.class,()->store.appendRecoverable(a,rev,"Unwritten prompt","Unwritten reply"));
            assertThrows(IllegalStateException.class,()->store.appendRecoverable(a,rev,"Blocked","Rejected"));
            try(PersonalConversationStore reopened=new PersonalConversationStore(context)) {
                assertEquals(PersonalConversationStore.MAX_RECOVERY_ATTEMPTS,reopened.recoveryAttempts(a).size());
                for(PersonalConversationStore.RecoveryAttempt attempt:reopened.recoveryAttempts(a)) {
                    assertEquals(rev,attempt.expectedRevision);
                    assertNull(attempt.saved);
                    assertFalse(reopened.acknowledgeCommittedRecovery(a,attempt.receipt));
                }
                assertTrue(reopened.recoveryAttempts(b).isEmpty());
                assertEquals(rev,reopened.read(a).revision);
                assertEquals(64,reopened.turns(a,rev).size());
            }
            store.remove(a,rev);
            assertTrue(store.recoveryAttempts(a).isEmpty());
            assertThrows(IllegalArgumentException.class,()->store.read(a));
            assertThrows(IllegalArgumentException.class,()->store.turns(a,rev));
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            assertEquals(1,store.conversations().size());
        }
        final String receipt=PersonalConversationStore.newReceiptId();
        final String missing=PersonalConversationStore.newReceiptId();
        long c,turnId;
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            c=store.create("Receipt synthetic");
            assertNull(store.lookupReceipt(c,receipt));
            assertThrows(IllegalArgumentException.class,()->store.appendCompletedWithReceipt(c,0,"Prompt","Reply","bad"));
            assertThrows(IllegalArgumentException.class,()->store.appendCompletedWithReceipt(c,1,"Prompt","Reply",receipt));
            assertEquals(0,store.read(c).revision);
            assertTrue(store.turns(c,0).isEmpty());
            PersonalConversationStore.SavedReceipt saved=store.appendCompletedWithReceipt(c,0,"Receipt prompt","Receipt reply",receipt);
            turnId=saved.turnId;
            assertEquals(1,saved.savedRevision);
            assertNull(store.lookupReceipt(b,receipt));
            assertNull(store.lookupReceipt(c,missing));
            // Same receipt cannot create another pair, even at a newer revision or in another conversation.
            assertThrows(SQLiteConstraintException.class,()->store.appendCompletedWithReceipt(c,1,"Duplicate","Rejected",receipt));
            assertThrows(SQLiteConstraintException.class,()->store.appendCompletedWithReceipt(b,1,"Duplicate","Rejected",receipt));
            assertEquals(1,store.read(c).revision);
            assertEquals(1,store.read(b).revision);
            assertEquals(1,store.turns(c,1).size());
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            store.rename(c,1,"Receipt renamed");
        }
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            PersonalConversationStore.SavedReceipt found=store.lookupReceipt(c,receipt);
            assertNotNull(found);
            assertEquals(turnId,found.turnId);
            assertEquals(1,found.savedRevision);
            assertEquals(2,store.read(c).revision);
            assertEquals("Receipt reply",store.turns(c,2).get(0).reply);
            assertThrows(IllegalArgumentException.class,()->store.appendRecoverable(c,1,"Stale","Rejected"));
            assertTrue(store.recoveryAttempts(c).isEmpty());
            java.util.List<PersonalConversationStore.SaveBoundary> boundaries=new java.util.ArrayList<>();
            PersonalConversationStore.SavedReceipt committed=store.appendRecoverable(c,2,
                    "Recovered prompt","Recovered reply",(boundary,writer) -> {
                        boundaries.add(boundary);
                        assertEquals(boundary==PersonalConversationStore.SaveBoundary.TURN_WRITTEN,
                                writer.inTransaction());
                        if(boundary==PersonalConversationStore.SaveBoundary.TURN_WRITTEN) {
                            String journal=android.database.DatabaseUtils.stringForQuery(writer,
                                    "PRAGMA journal_mode",null);
                            long synchronous=android.database.DatabaseUtils.longForQuery(writer,
                                    "PRAGMA synchronous",null);
                            assertNotNull(journal);
                            assertTrue(synchronous>=0 && synchronous<=3);
                            System.out.println("Recovery SQLite: API="+android.os.Build.VERSION.SDK_INT+
                                    ", schema="+writer.getVersion()+", journal="+journal+", sync="+synchronous);
                        }
                    });
            assertEquals(java.util.Arrays.asList(PersonalConversationStore.SaveBoundary.JOURNAL_COMMITTED,
                    PersonalConversationStore.SaveBoundary.TURN_WRITTEN,
                    PersonalConversationStore.SaveBoundary.TURN_COMMITTED),boundaries);
            try(PersonalConversationStore reopened=new PersonalConversationStore(context)) {
                PersonalConversationStore.RecoveryAttempt attempt=reopened.recoveryAttempts(c).get(0);
                assertEquals(1,reopened.recoveryAttempts(c).size());
                assertEquals(2,attempt.expectedRevision);
                assertNotNull(attempt.saved);
                assertEquals(committed.turnId,attempt.saved.turnId);
                assertEquals(3,attempt.saved.savedRevision);
                assertTrue(reopened.recoveryAttempts(b).isEmpty());
                assertFalse(reopened.acknowledgeCommittedRecovery(b,attempt.receipt));
                assertTrue(reopened.acknowledgeCommittedRecovery(c,attempt.receipt));
                assertFalse(reopened.acknowledgeCommittedRecovery(c,attempt.receipt));
                assertTrue(reopened.recoveryAttempts(c).isEmpty());
                assertEquals(2,reopened.turns(c,3).size());
                assertEquals(committed.turnId,reopened.lookupReceipt(c,attempt.receipt).turnId);
            }
            store.remove(c,3);
            assertNull(store.lookupReceipt(c,receipt));
            assertEquals(0,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),"SELECT count(*) FROM save_receipts",null));
            assertEquals(0,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),"SELECT count(*) FROM save_attempts",null));
            assertEquals(1,store.conversations().size());
            // Leave one synthetic unknown attempt for the read-only conversation status UI.
            assertThrows(IllegalStateException.class,()->store.appendRecoverable(b,1,
                    "Unwritten fixture prompt","Unwritten fixture reply",(boundary,writer) -> {
                        if(boundary==PersonalConversationStore.SaveBoundary.JOURNAL_COMMITTED)
                            throw new IllegalStateException("Synthetic interruption");
                    }));
            assertEquals(1,store.recoveryAttempts(b).size());
            assertNull(store.recoveryAttempts(b).get(0).saved);
            assertEquals(1,store.turns(b,1).size());
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            // Pair the unknown with a confirmed save in the same conversation.
            store.appendRecoverable(b,1,"Confirmed fixture prompt","Confirmed fixture reply");
            assertEquals(2,store.recoveryAttempts(b).size());
            assertEquals(2,store.turns(b,2).size());
        }
    }
}
