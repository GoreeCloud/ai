package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Questions that are asked at a set time, and how each time went. App-private, like saved prompts, and never in a backup. */
final class TaskStore extends SQLiteOpenHelper {
    static final String DATABASE = "tasks.db";
    static final int MAX = 50, MAX_TITLE = 80, MAX_WORDS = 8_192, KEPT = 20;

    /** How one time went. Only the first one cost anything worth keeping a chat for. */
    enum State {
        ANSWERED("Answered"), LIMIT("Skipped: today’s limit was reached"), MISSED("Missed: the phone was off or had no connection"), NO_KEY("Skipped: AI was off"),
        NOT_SAVING("Skipped: saving chats is off"), STOPPED("Stopped before it was finished"), PROJECT("Skipped: its project could not be read"), FULL("Skipped: chat storage is full"), FAILED("No answer came back");
        final String said;
        State(String said) { this.said = said; }
    }
    static final class Result {
        final long at; final State state; final String chat; final double cost;
        /** What the network said, for a failed one. */
        final LocalTurnController.Failure why;
        Result(long at, State state, String chat, double cost, LocalTurnController.Failure why) { this.at = at; this.state = state; this.chat = chat == null ? "" : chat; this.cost = cost; this.why = why; }
    }
    static final class Task {
        final String uid, title, words; final Schedule schedule; final long project;
        /** A new chat for every answer instead of one that grows. */
        final boolean fresh;
        final boolean tell, on;
        /** Asked for by hand and not started yet. */
        final boolean asked;
        /** The chat the answers go to, once there is one. */
        final String chat;
        /** Times up to this moment are dealt with. */
        final long looked;
        final List<Result> results;
        Task(String uid, String title, String words, Schedule schedule, long project, boolean fresh, boolean tell, boolean on, boolean asked, String chat, long looked, List<Result> results) {
            if (uid == null || !uid.matches("[0-9a-f]{32}") || schedule == null || project < 0) throw new IllegalArgumentException("Invalid task");
            String name = WorkspaceRules.text(title, MAX_TITLE * 4, true).trim();
            if (name.isEmpty() || name.indexOf('\n') >= 0 || name.indexOf('\t') >= 0) throw new IllegalArgumentException("Use a one-line name");
            this.uid = uid; this.title = name; this.words = WorkspaceRules.text(words, MAX_WORDS, true); this.schedule = schedule; this.project = project;
            this.fresh = fresh; this.tell = tell; this.on = on; this.asked = asked; this.chat = chat == null ? "" : chat; this.looked = looked; this.results = results;
        }
    }

    TaskStore(Context context) { super(context, DATABASE, null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tasks (uid TEXT PRIMARY KEY, title TEXT NOT NULL, words TEXT NOT NULL, repeat TEXT NOT NULL, days INTEGER NOT NULL, day INTEGER NOT NULL, date TEXT, time INTEGER NOT NULL, "
                + "project INTEGER NOT NULL, fresh INTEGER NOT NULL, tell INTEGER NOT NULL, running INTEGER NOT NULL, asked INTEGER NOT NULL DEFAULT 0, chat TEXT NOT NULL DEFAULT '', looked INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE results (id INTEGER PRIMARY KEY AUTOINCREMENT, task TEXT NOT NULL, at INTEGER NOT NULL, state TEXT NOT NULL, chat TEXT NOT NULL, cost REAL NOT NULL, why TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported task database version; existing data preserved");
    }

    /** Oldest first, so nothing jumps around in the list. */
    List<Task> list() {
        List<Task> tasks = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT uid,title,words,repeat,days,day,date,time,project,fresh,tell,running,asked,chat,looked FROM tasks ORDER BY rowid LIMIT " + MAX, null)) {
            while (c.moveToNext()) {
                List<Result> results = new ArrayList<>();
                try (Cursor r = db.rawQuery("SELECT at,state,chat,cost,why FROM results WHERE task=? ORDER BY id DESC LIMIT " + KEPT, new String[]{c.getString(0)})) {
                    while (r.moveToNext()) results.add(new Result(r.getLong(0), State.valueOf(r.getString(1)), r.getString(2), r.getDouble(3), r.getString(4).isEmpty() ? null : LocalTurnController.Failure.valueOf(r.getString(4))));
                }
                Schedule schedule = new Schedule(Schedule.Repeat.valueOf(c.getString(3)), c.getInt(4), c.getInt(5), c.isNull(6) ? null : LocalDate.parse(c.getString(6)), LocalTime.ofSecondOfDay(c.getInt(7) * 60L));
                tasks.add(new Task(c.getString(0), c.getString(1), c.getString(2), schedule, c.getLong(8), c.getInt(9) == 1, c.getInt(10) == 1, c.getInt(11) == 1, c.getInt(12) == 1, c.getString(13), c.getLong(14), results));
            }
        }
        return tasks;
    }

    Task find(String uid) { for (Task one : list()) if (one.uid.equals(uid)) return one; return null; }

    /** Saves what the person wrote. Times before now are not made up for. */
    void save(String uid, String title, String words, Schedule schedule, long project, boolean fresh, boolean tell, boolean on, long now) {
        Task checked = new Task(uid, title, words, schedule, project, fresh, tell, on, false, "", now, new ArrayList<Result>());
        ContentValues v = new ContentValues();
        v.put("title", checked.title); v.put("words", checked.words); v.put("repeat", schedule.repeat.name()); v.put("days", schedule.days); v.put("day", schedule.day);
        v.put("date", schedule.date == null ? null : schedule.date.toString()); v.put("time", schedule.time.toSecondOfDay() / 60);
        v.put("project", project); v.put("fresh", fresh ? 1 : 0); v.put("tell", tell ? 1 : 0); v.put("running", on ? 1 : 0); v.put("looked", now);
        SQLiteDatabase db = getWritableDatabase();
        if (db.update("tasks", v, "uid=?", new String[]{uid}) == 1) return;
        if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tasks", null) >= MAX) throw new IllegalArgumentException("Task capacity reached");
        v.put("uid", uid);
        db.insertOrThrow("tasks", null, v);
    }

    /** What the server has for this task. A new one is off here until the person turns it on, so that two phones never ask the same. */
    void keep(String uid, AccountThings.Job job, long project, long now) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Task here = find(uid);
            boolean moved = here == null || !AccountThings.job(here, "").value().equals(new AccountThings.Job(here.title, here.words, job.schedule, "", here.fresh, here.tell, here.chat).value());
            save(uid, job.title, job.words, job.schedule, project, job.fresh, job.tell, here != null && here.on, moved ? now : here.looked);
            ContentValues v = new ContentValues(); v.put("chat", job.chat); db.update("tasks", v, "uid=?", new String[]{uid});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    /** Puts a task of a backup back, turned off: this phone asks and pays only for what its person turns on. False when it is here already. */
    boolean restore(String uid, AccountThings.Job job, long project, long now) {
        if (find(uid) != null) return false;
        keep(uid, job, project, now);
        return true;
    }

    void turn(String uid, boolean on, long now) {
        ContentValues v = new ContentValues();
        v.put("running", on ? 1 : 0); v.put("looked", now);
        if (!on) v.put("asked", 0);
        getWritableDatabase().update("tasks", v, "uid=?", new String[]{uid});
    }

    void ask(String uid, boolean asked) {
        ContentValues v = new ContentValues(); v.put("asked", asked ? 1 : 0);
        getWritableDatabase().update("tasks", v, "uid=?", new String[]{uid});
    }

    void remove(String uid) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try { db.delete("results", "task=?", new String[]{uid}); db.delete("tasks", "uid=?", new String[]{uid}); db.setTransactionSuccessful(); } finally { db.endTransaction(); }
    }

    /** The project is gone. Its tasks go on without it. */
    void leave(long project) {
        ContentValues v = new ContentValues(); v.put("project", 0);
        getWritableDatabase().update("tasks", v, "project=?", new String[]{Long.toString(project)});
    }

    /**
     * Takes one time before anything is sent, so the same time is never paid for twice, whatever happens next. False when it
     * was taken, changed or turned off in the meantime. A task for one time only is turned off here. Until its result
     * is known it is listed as stopped, so a phone that dies in the middle leaves a trace.
     */
    boolean take(Task task, long now, ZoneId zone) {
        ContentValues v = new ContentValues();
        v.put("asked", 0); v.put("looked", now);
        if (task.schedule.after(Instant.ofEpochMilli(now), zone) == null) v.put("running", 0);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (db.update("tasks", v, "uid=? AND looked=? AND (running=1 OR asked=1)", new String[]{task.uid, Long.toString(task.looked)}) != 1) return false;
            insert(db, task.uid, new Result(now, State.STOPPED, "", 0, null));
            db.setTransactionSuccessful();
            return true;
        } finally { db.endTransaction(); }
    }

    private static void insert(SQLiteDatabase db, String uid, Result result) {
        ContentValues v = new ContentValues();
        v.put("task", uid); v.put("at", result.at); v.put("state", result.state.name()); v.put("chat", result.chat); v.put("cost", result.cost); v.put("why", result.why == null ? "" : result.why.name());
        db.insertOrThrow("results", null, v);
    }

    /** How the time taken at that moment went. */
    void record(String uid, long taken, Result result) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("results", "task=? AND at=? AND state=?", new String[]{uid, Long.toString(taken), State.STOPPED.name()});
            // Nothing is left behind for a task that was deleted while it ran.
            if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tasks WHERE uid=?", new String[]{uid}) == 1) {
                insert(db, uid, result);
                db.execSQL("DELETE FROM results WHERE task=? AND id NOT IN (SELECT id FROM results WHERE task=? ORDER BY id DESC LIMIT " + KEPT + ")", new Object[]{uid, uid});
                if (!result.chat.isEmpty()) { ContentValues chat = new ContentValues(); chat.put("chat", result.chat); db.update("tasks", chat, "uid=?", new String[]{uid}); }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    /** The next moment any task that is on should be looked at, or null. */
    static Instant next(List<Task> tasks, Instant now, ZoneId zone) {
        Instant first = null;
        for (Task one : tasks) {
            Instant at = one.on ? one.schedule.after(now, zone) : null;
            if (at != null && (first == null || at.isBefore(first))) first = at;
        }
        return first;
    }
}
