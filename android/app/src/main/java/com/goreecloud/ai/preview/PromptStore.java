package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/** Saved prompts. It starts with a few examples, which are ordinary prompts: they can be changed or deleted. */
final class PromptStore extends SQLiteOpenHelper {
    static final String DATABASE = "prompts.db";
    static final int MAX = 200, MAX_TITLE = 120, MAX_WORDS = 8_192;
    static final String[] SHELVES = {"Writing", "Family", "Home", "Work", "Code"};
    private static final String[][] FIRST = {
        {"Explain it simply", "Explain [topic] so a ten-year-old would understand it. Use one everyday example.", "Family", "1"},
        {"Plan the week's dinners", "Plan five dinners for [number of people]. Avoid [foods]. End with one shopping list, sorted by store section.", "Family", "1"},
    };
    /** Examples of earlier versions, with the numbers after the ones above. They go away when nobody changed them (founder decision, 2026-12-27: two to start with). */
    private static final String[][] FORMER = {
        {"Kind reply", "Write a warm reply to this message in two or three sentences:\n[message]", "Writing", "0"},
        {"Make it clearer", "Rewrite this so it is shorter and easier to understand. Keep every fact:\n[text]", "Writing", "0"},
        {"Homework helper", "Help me understand this problem without giving the answer first. Ask me one question at a time:\n[problem]", "Family", "0"},
        {"Fix it safely", "Walk me through fixing [thing] step by step. Start with safety, and tell me when to call a professional.", "Home", "0"},
        {"Compare two choices", "Compare [first choice] and [second choice] for [purpose] in a short table. Then say which one you would pick and why.", "Home", "0"},
        {"Trip checklist", "Make a packing list for [place] in [month] for [number of days] days with [who is going].", "Family", "0"},
        {"Meeting notes", "Turn these notes into decisions, tasks with names, and open questions:\n[notes]", "Work", "0"},
        {"Find the bug", "Find what is wrong in this code, fix it, and explain in one sentence why it broke:\n[code]", "Code", "0"},
        {"One-page website", "Build a one-page website for [event or business] in a single HTML file. Include [details]. It must work well on a phone.", "Code", "0"},
    };

    static final class Prompt {
        final String uid, title, words, shelf; final boolean pinned;
        Prompt(String uid, String title, String words, String shelf, boolean pinned) {
            if (uid == null || !uid.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid prompt");
            String name = WorkspaceRules.text(title, MAX_TITLE, true).trim();
            if (name.indexOf('\n') >= 0 || name.indexOf('\t') >= 0) throw new IllegalArgumentException("Use a one-line name");
            boolean known = false;
            for (String one : SHELVES) known |= one.equals(shelf);
            this.uid = uid; this.title = name; this.words = WorkspaceRules.text(words, MAX_WORDS, true);
            this.shelf = known ? shelf : SHELVES[0]; this.pinned = pinned;
        }
    }

    /** One of the examples, exactly as the app made it. */
    static boolean original(Prompt one) {
        for (int i = 0; i < FIRST.length + FORMER.length; i++) if (one.uid.equals(uid(i))) {
            String[] made = i < FIRST.length ? FIRST[i] : FORMER[i - FIRST.length];
            return one.title.equals(made[0]) && one.words.equals(made[1]) && one.shelf.equals(made[2]) && one.pinned == made[3].equals("1");
        }
        return false;
    }

    /** Fixed IDs, so the examples are the same prompts on every phone and a restore cannot double them. */
    private static String uid(int i) { return String.format(java.util.Locale.ROOT, "%032x", i + 1); }

    PromptStore(Context context) { super(context, DATABASE, null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE prompts (uid TEXT PRIMARY KEY, title TEXT NOT NULL, words TEXT NOT NULL, shelf TEXT NOT NULL, pinned INTEGER NOT NULL DEFAULT 0)");
        for (int i = 0; i < FIRST.length; i++) {
            put(db, new Prompt(uid(i), FIRST[i][0], FIRST[i][1], FIRST[i][2], FIRST[i][3].equals("1")));
        }
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported prompt database version; existing data preserved");
    }

    /** Takes away the examples of earlier versions that nobody changed or pinned. */
    @Override public void onOpen(SQLiteDatabase db) {
        if (db.isReadOnly()) return;
        for (int i = 0; i < FORMER.length; i++)
            db.delete("prompts", "uid=? AND title=? AND words=? AND shelf=? AND pinned=0", new String[]{uid(FIRST.length + i), FORMER[i][0], FORMER[i][1], FORMER[i][2]});
    }

    private static void put(SQLiteDatabase db, Prompt prompt) {
        ContentValues v = new ContentValues();
        v.put("uid", prompt.uid); v.put("title", prompt.title); v.put("words", prompt.words); v.put("shelf", prompt.shelf);
        v.put("pinned", prompt.pinned ? 1 : 0);
        db.insertWithOnConflict("prompts", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Pinned first, then by name. */
    List<Prompt> list() {
        List<Prompt> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT uid,title,words,shelf,pinned FROM prompts ORDER BY pinned DESC, title COLLATE NOCASE LIMIT " + MAX, null)) {
            while (c.moveToNext()) result.add(new Prompt(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1));
        }
        return result;
    }

    private boolean has(String uid) {
        return DatabaseUtils.longForQuery(getReadableDatabase(), "SELECT count(*) FROM prompts WHERE uid=?", new String[]{uid}) > 0;
    }

    void save(Prompt prompt) {
        SQLiteDatabase db = getWritableDatabase();
        if (!has(prompt.uid) && DatabaseUtils.longForQuery(db, "SELECT count(*) FROM prompts", null) >= MAX)
            throw new IllegalArgumentException("Prompt capacity reached");
        put(db, prompt);
    }

    /** From a backup. False when this phone already has it; that one is left alone. */
    boolean restore(Prompt prompt) {
        if (has(prompt.uid)) return false;
        save(prompt);
        return true;
    }

    void remove(String uid) { getWritableDatabase().delete("prompts", "uid=?", new String[]{uid}); }

    /** Where the first blank to fill in starts and ends, or null when there is none. */
    static int[] blank(String words) {
        int start = words.indexOf('['), end = start < 0 ? -1 : words.indexOf(']', start);
        return end < 0 ? null : new int[]{start, end + 1};
    }
}
