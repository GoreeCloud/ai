package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/** Independent owner-local drafts; no project context, network, or authentication. */
final class PersonalDraftStore extends SQLiteOpenHelper {
    static final String DATABASE = "personal-drafts.db";
    static final class Draft {
        final long id, revision;
        final String text;
        Draft(long id, long revision, String text) {
            this.id = id; this.revision = revision; this.text = text;
        }
    }

    PersonalDraftStore(Context context) { super(context, DATABASE, null, 1); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE personal_drafts (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, text TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported personal draft database version; existing data preserved");
    }

    List<Draft> drafts() {
        List<Draft> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id,revision,text FROM personal_drafts ORDER BY id DESC LIMIT 128", null)) {
            while (c.moveToNext()) result.add(new Draft(c.getLong(0), c.getLong(1), c.getString(2)));
        }
        return result;
    }
    long save(String text) {
        text = WorkspaceRules.text(text, 32768, true);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM personal_drafts", null) >= WorkspaceRules.MAX_DRAFTS)
                throw new IllegalArgumentException("Personal draft capacity reached");
            ContentValues v = new ContentValues(); v.put("text", text);
            long id = db.insertOrThrow("personal_drafts", null, v);
            db.setTransactionSuccessful();
            return id;
        } finally { db.endTransaction(); }
    }
    void update(long id, long revision, String text) {
        if (revision < 0 || revision == Long.MAX_VALUE) throw new IllegalArgumentException("Invalid draft revision");
        ContentValues v = new ContentValues();
        v.put("text", WorkspaceRules.text(text, 32768, true));
        v.put("revision", revision + 1);
        if (getWritableDatabase().update("personal_drafts", v, "id=? AND revision=?",
                new String[]{Long.toString(id), Long.toString(revision)}) != 1)
            throw new IllegalArgumentException("Personal draft changed or unavailable; reopen before editing");
    }
    void remove(long id, long revision) {
        if (getWritableDatabase().delete("personal_drafts", "id=? AND revision=?",
                new String[]{Long.toString(id), Long.toString(revision)}) != 1)
            throw new IllegalArgumentException("Personal draft changed or unavailable; reopen before removing");
    }
}
