package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Explicit owner-local completed conversations. No implicit persistence or project linkage. */
final class PersonalConversationStore extends SQLiteOpenHelper {
    static final String DATABASE = "personal-conversations.db";
    static final int MAX_CONVERSATIONS = 32;
    static final int MAX_TURNS = 64;
    static final int MAX_RECOVERY_ATTEMPTS = 8;
    static final int MAX_PROMPT_BYTES = 4096;
    static final int MAX_REPLY_BYTES = 16384;

    static final class Conversation {
        final long id, revision;
        final String title;
        Conversation(long id, long revision, String title) {
            this.id=id; this.revision=revision; this.title=title;
        }
    }

    static final class Turn {
        final long id;
        final String prompt, reply;
        Turn(long id, String prompt, String reply) {
            this.id=id; this.prompt=prompt; this.reply=reply;
        }
    }

    /** Positive commit evidence only; absence does not prove that a write never occurred. */
    static final class SavedReceipt {
        final long turnId, savedRevision;
        SavedReceipt(long turnId, long savedRevision) {
            this.turnId=turnId; this.savedRevision=savedRevision;
        }
    }

    /** Minimal metadata for an approved attempt; a null saved field means unknown, not failed. */
    static final class RecoveryAttempt {
        final String receipt;
        final long expectedRevision;
        final SavedReceipt saved;
        RecoveryAttempt(String receipt,long expectedRevision,SavedReceipt saved) {
            this.receipt=receipt; this.expectedRevision=expectedRevision; this.saved=saved;
        }
    }

    PersonalConversationStore(Context context) { this(context,false); }

    // The process-loss instrumentation uses a fixed, separate disposable database.
    PersonalConversationStore(Context context,boolean processLossFixture) {
        super(context,processLossFixture ? "gcai-process-loss-fixture.db" : DATABASE,null,2);
    }

    static String newReceiptId() { return UUID.randomUUID().toString(); }

    static String validateReceiptId(String value) {
        if(value==null || value.length()!=36) throw new IllegalArgumentException("Invalid save receipt");
        UUID id=UUID.fromString(value);
        if(id.version()!=4 || id.variant()!=2 || !id.toString().equals(value))
            throw new IllegalArgumentException("Invalid save receipt");
        return value;
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE conversations (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, title TEXT NOT NULL)");
        db.execSQL("CREATE TABLE turns (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id INTEGER NOT NULL REFERENCES conversations(id) ON DELETE CASCADE, prompt TEXT NOT NULL, reply TEXT NOT NULL)");
        db.execSQL("CREATE INDEX conversation_turns ON turns(conversation_id,id)");
        createReceiptTable(db);
    }

    private static void createReceiptTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE save_receipts (receipt TEXT PRIMARY KEY NOT NULL, turn_id INTEGER NOT NULL UNIQUE REFERENCES turns(id) ON DELETE CASCADE, saved_revision INTEGER NOT NULL CHECK(saved_revision > 0))");
        db.execSQL("CREATE TABLE save_attempts (receipt TEXT PRIMARY KEY NOT NULL, conversation_id INTEGER NOT NULL REFERENCES conversations(id) ON DELETE CASCADE, expected_revision INTEGER NOT NULL CHECK(expected_revision >= 0))");
        db.execSQL("CREATE INDEX conversation_save_attempts ON save_attempts(conversation_id)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // SQLiteOpenHelper wraps this additive migration in its schema transaction.
        if(oldVersion==1 && newVersion==2) {
            createReceiptTable(db);
            return;
        }
        throw new IllegalStateException("Unsupported conversation schema; existing data preserved");
    }

    @Override public void onDowngrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported conversation downgrade; existing data preserved");
    }

    private static String title(String value) {
        String t=WorkspaceRules.text(value,128,true).trim();
        if(t.contains("\n") || t.contains("\t")) throw new IllegalArgumentException("Use a single-line title");
        return t;
    }

    private static String[] scope(long id) {
        if(id<=0) throw new IllegalArgumentException("Invalid conversation");
        return new String[]{Long.toString(id)};
    }

    private static String[] scope(long id,long revision) {
        scope(id);
        if(revision<0 || revision==Long.MAX_VALUE) throw new IllegalArgumentException("Invalid revision");
        return new String[]{Long.toString(id),Long.toString(revision)};
    }

    private static Conversation read(SQLiteDatabase db,long id) {
        try(Cursor c=db.rawQuery("SELECT id,revision,title FROM conversations WHERE id=?",scope(id))) {
            if(!c.moveToFirst()) throw new IllegalArgumentException("Conversation unavailable");
            return new Conversation(c.getLong(0),c.getLong(1),c.getString(2));
        }
    }

    long create(String name) {
        String t=title(name);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM conversations",null)>=MAX_CONVERSATIONS)
                throw new IllegalArgumentException("Conversation capacity reached");
            ContentValues v=new ContentValues(); v.put("title",t);
            long id=db.insertOrThrow("conversations",null,v);
            db.setTransactionSuccessful(); return id;
        } finally { db.endTransaction(); }
    }

    List<Conversation> conversations() {
        List<Conversation> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,revision,title FROM conversations ORDER BY id DESC LIMIT 32",null)) {
            while(c.moveToNext()) result.add(new Conversation(c.getLong(0),c.getLong(1),c.getString(2)));
        }
        return result;
    }

    Conversation read(long id) { return read(getReadableDatabase(),id); }

    /** A consistent revision-scoped history; stale selections must be reopened. */
    List<Turn> turns(long id,long revision) {
        String[] args=scope(id,revision);
        SQLiteDatabase db=getReadableDatabase();
        db.beginTransaction();
        try {
            if(read(db,id).revision!=revision) throw new IllegalArgumentException("Conversation changed; reopen");
            List<Turn> result=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT id,prompt,reply FROM turns WHERE conversation_id=? ORDER BY id LIMIT 64",new String[]{args[0]})) {
                while(c.moveToNext()) result.add(new Turn(c.getLong(0),c.getString(1),c.getString(2)));
            }
            db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }

    private static void bump(SQLiteDatabase db,long id,long revision,ContentValues values) {
        values.put("revision",revision+1);
        if(db.update("conversations",values,"id=? AND revision=?",scope(id,revision))!=1)
            throw new IllegalArgumentException("Conversation changed; reopen");
    }

    /** Caller must deliberately select a completed user/assistant pair. */
    void appendCompleted(long id,long revision,String prompt,String reply) {
        append(id,revision,prompt,reply,null);
    }

    /** One explicit attempt with a caller-retained receipt. Never retries a write. */
    SavedReceipt appendCompletedWithReceipt(long id,long revision,String prompt,String reply,String receipt) {
        return append(id,revision,prompt,reply,validateReceiptId(receipt));
    }

    /**
     * Called only after explicit confirmation. Retain metadata before the one write attempt.
     * No unsaved text in the journal, no replay API, no automatic cleanup of unknown attempts.
     */
    SavedReceipt appendRecoverable(long id,long revision,String prompt,String reply) {
        return appendRecoverable(id,revision,prompt,reply,null);
    }

    enum SaveBoundary { JOURNAL_COMMITTED, TURN_WRITTEN, TURN_COMMITTED }

    /** Disposable instrumentation only. Reports boundaries, not receipt or message data. */
    interface SaveBoundaryObserver {
        void reached(SaveBoundary boundary, SQLiteDatabase writer);
    }

    SavedReceipt appendRecoverable(long id,long revision,String prompt,String reply,
            SaveBoundaryObserver observer) {
        String p=WorkspaceRules.text(prompt,MAX_PROMPT_BYTES,true);
        String r=WorkspaceRules.text(reply,MAX_REPLY_BYTES,true);
        String[] args=scope(id,revision);
        String receipt=newReceiptId();
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            if(read(db,id).revision!=revision)
                throw new IllegalArgumentException("Conversation changed; reopen");
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM save_attempts WHERE conversation_id=?",new String[]{args[0]})>=MAX_RECOVERY_ATTEMPTS)
                throw new IllegalStateException("Recovery records require attention");
            ContentValues attempt=new ContentValues();
            attempt.put("receipt",receipt); attempt.put("conversation_id",id); attempt.put("expected_revision",revision);
            db.insertOrThrow("save_attempts",null,attempt);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        // If interrupted between transactions, metadata remains and outcome stays unknown.
        // Revision CAS still applies to the actual write. Do not retry.
        if(observer!=null) observer.reached(SaveBoundary.JOURNAL_COMMITTED,db);
        return append(id,revision,p,r,receipt,observer);
    }

    /** Scoped read-only metadata lookup; no prompt, reply, or global enumeration. */
    List<RecoveryAttempt> recoveryAttempts(long id) {
        List<RecoveryAttempt> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT a.receipt,a.expected_revision,r.turn_id,r.saved_revision FROM save_attempts a LEFT JOIN save_receipts r ON a.receipt=r.receipt AND EXISTS (SELECT 1 FROM turns t WHERE t.id=r.turn_id AND t.conversation_id=a.conversation_id) WHERE a.conversation_id=? ORDER BY a.expected_revision,a.receipt LIMIT 8",
                scope(id))) {
            while(c.moveToNext()) {
                SavedReceipt saved=c.isNull(2)?null:new SavedReceipt(c.getLong(2),c.getLong(3));
                result.add(new RecoveryAttempt(c.getString(0),c.getLong(1),saved));
            }
        }
        return result;
    }

    /** Explicit acknowledgment only of positive evidence. Does not delete the saved exchange. */
    boolean acknowledgeCommittedRecovery(long id,String receipt) {
        scope(id);
        String token=validateReceiptId(receipt);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            boolean removed=false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM save_receipts r JOIN turns t ON t.id=r.turn_id WHERE t.conversation_id=? AND r.receipt=?",
                    new String[]{Long.toString(id),token})) {
                if(c.moveToFirst())
                    removed=db.delete("save_attempts","conversation_id=? AND receipt=?",new String[]{Long.toString(id),token})==1;
            }
            db.setTransactionSuccessful();
            return removed;
        } finally { db.endTransaction(); }
    }

    /** Read-only, scoped positive commit evidence. Missing/deleted/in-flight are not distinguished. */
    SavedReceipt lookupReceipt(long id,String receipt) {
        scope(id);
        String token=validateReceiptId(receipt);
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT r.turn_id,r.saved_revision FROM save_receipts r JOIN turns t ON t.id=r.turn_id WHERE t.conversation_id=? AND r.receipt=?",
                new String[]{Long.toString(id),token})) {
            return c.moveToFirst() ? new SavedReceipt(c.getLong(0),c.getLong(1)) : null;
        }
    }

    private SavedReceipt append(long id,long revision,String prompt,String reply,String receipt) {
        return append(id,revision,prompt,reply,receipt,null);
    }

    private SavedReceipt append(long id,long revision,String prompt,String reply,String receipt,
            SaveBoundaryObserver observer) {
        String p=WorkspaceRules.text(prompt,MAX_PROMPT_BYTES,true);
        String r=WorkspaceRules.text(reply,MAX_REPLY_BYTES,true);
        String[] args=scope(id,revision);
        SQLiteDatabase db=getWritableDatabase();
        final SavedReceipt result;
        db.beginTransaction();
        try {
            bump(db,id,revision,new ContentValues());
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM turns WHERE conversation_id=?",new String[]{args[0]})>=MAX_TURNS)
                throw new IllegalArgumentException("Conversation turn capacity reached");
            ContentValues v=new ContentValues(); v.put("conversation_id",id); v.put("prompt",p); v.put("reply",r);
            long turnId=db.insertOrThrow("turns",null,v);
            if(receipt!=null) {
                ContentValues evidence=new ContentValues();
                evidence.put("receipt",receipt); evidence.put("turn_id",turnId); evidence.put("saved_revision",revision+1);
                db.insertOrThrow("save_receipts",null,evidence);
            }
            if(observer!=null) observer.reached(SaveBoundary.TURN_WRITTEN,db);
            db.setTransactionSuccessful();
            result=new SavedReceipt(turnId,revision+1);
        } finally { db.endTransaction(); }
        if(observer!=null) observer.reached(SaveBoundary.TURN_COMMITTED,db);
        return result;
    }

    void rename(long id,long revision,String name) {
        ContentValues v=new ContentValues(); v.put("title",title(name));
        bump(getWritableDatabase(),id,revision,v);
    }

    /** Explicit caller-confirmed deletion; foreign key cascades within this conversation only. */
    void remove(long id,long revision) {
        if(getWritableDatabase().delete("conversations","id=? AND revision=?",scope(id,revision))!=1)
            throw new IllegalArgumentException("Conversation changed or unavailable");
    }
}
