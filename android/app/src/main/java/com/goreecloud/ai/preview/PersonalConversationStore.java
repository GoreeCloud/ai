package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/** Explicit owner-local completed conversations. No implicit persistence or project linkage. */
final class PersonalConversationStore extends SQLiteOpenHelper {
    static final String DATABASE = "personal-conversations.db";
    static final int MAX_CONVERSATIONS = 32;
    static final int MAX_TURNS = 64;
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

    PersonalConversationStore(Context context) { super(context, DATABASE, null, 1); }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE conversations (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, title TEXT NOT NULL)");
        db.execSQL("CREATE TABLE turns (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id INTEGER NOT NULL REFERENCES conversations(id) ON DELETE CASCADE, prompt TEXT NOT NULL, reply TEXT NOT NULL)");
        db.execSQL("CREATE INDEX conversation_turns ON turns(conversation_id,id)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported conversation schema; existing data preserved");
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
        String p=WorkspaceRules.text(prompt,MAX_PROMPT_BYTES,true);
        String r=WorkspaceRules.text(reply,MAX_REPLY_BYTES,true);
        String[] args=scope(id,revision);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            bump(db,id,revision,new ContentValues());
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM turns WHERE conversation_id=?",new String[]{args[0]})>=MAX_TURNS)
                throw new IllegalArgumentException("Conversation turn capacity reached");
            ContentValues v=new ContentValues(); v.put("conversation_id",id); v.put("prompt",p); v.put("reply",r);
            db.insertOrThrow("turns",null,v);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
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
