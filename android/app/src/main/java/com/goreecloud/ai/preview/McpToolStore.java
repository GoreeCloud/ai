package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What each server offers and what the person allows. A server's number is never used again, so nothing is inherited. */
final class McpToolStore extends SQLiteOpenHelper {
    static final String DATABASE = "mcp-tools.db";

    static final class Server {
        final long id, checkedAt; final boolean on, legacy; final McpTool.Permission start; final int left; final String problem; final List<McpTool.Saved> tools;
        Server(long id, boolean on, boolean legacy, McpTool.Permission start, long checkedAt, int left, String problem, List<McpTool.Saved> tools) {
            this.id = id; this.on = on; this.legacy = legacy; this.start = start; this.checkedAt = checkedAt; this.left = left; this.problem = problem; this.tools = Collections.unmodifiableList(tools);
        }
        McpTool.Saved find(String name) { for (McpTool.Saved one : tools) if (one.tool.name.equals(name)) return one; return null; }
    }

    McpToolStore(Context context) { super(context, DATABASE, null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE servers (id INTEGER PRIMARY KEY, turned INTEGER NOT NULL, legacy INTEGER NOT NULL, start TEXT NOT NULL, checked INTEGER NOT NULL, unusable INTEGER NOT NULL, problem TEXT)");
        db.execSQL("CREATE TABLE tools (server INTEGER NOT NULL, place INTEGER NOT NULL, name TEXT NOT NULL, title TEXT NOT NULL, about TEXT NOT NULL, input TEXT NOT NULL, reads INTEGER NOT NULL, print TEXT NOT NULL, permission TEXT NOT NULL, changed INTEGER NOT NULL, PRIMARY KEY(server,name))");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) { throw new IllegalStateException("Unsupported tool database version; data preserved"); }

    private static String[] args(Object... values) { String[] all = new String[values.length]; for (int i = 0; i < all.length; i++) all[i] = String.valueOf(values[i]); return all; }

    /** A server that was never set up here is off and has no tools. */
    Server read(long id) {
        SQLiteDatabase db = getReadableDatabase();
        db.beginTransaction();
        try {
            List<McpTool.Saved> tools = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT name,title,about,input,reads,print,permission,changed FROM tools WHERE server=? ORDER BY place", args(id))) {
                while (c.moveToNext()) {
                    McpTool tool = new McpTool(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1);
                    McpTool.Permission allowed = McpTool.Permission.valueOf(c.getString(6));
                    // A stored tool that no longer matches its own print is treated as changed.
                    boolean same = tool.print.equals(c.getString(5));
                    tools.add(new McpTool.Saved(tool, same || allowed == McpTool.Permission.NEVER ? allowed : McpTool.Permission.ASK, !same || c.getInt(7) == 1));
                }
            }
            try (Cursor c = db.rawQuery("SELECT turned,legacy,start,checked,unusable,problem FROM servers WHERE id=?", args(id))) {
                Server server = c.moveToFirst() ? new Server(id, c.getInt(0) == 1, c.getInt(1) == 1, McpTool.Permission.valueOf(c.getString(2)), c.getLong(3), c.getInt(4), c.isNull(5) ? null : c.getString(5), tools)
                        : new Server(id, false, false, McpTool.Permission.ASK, 0, 0, null, new ArrayList<McpTool.Saved>());
                db.setTransactionSuccessful();
                return server;
            }
        } finally { db.endTransaction(); }
    }

    private static void write(SQLiteDatabase db, Server server) {
        ContentValues v = new ContentValues();
        v.put("id", server.id); v.put("turned", server.on ? 1 : 0); v.put("legacy", server.legacy ? 1 : 0); v.put("start", server.start.name());
        v.put("checked", server.checkedAt); v.put("unusable", server.left); v.put("problem", server.problem);
        db.insertWithOnConflict("servers", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private synchronized void change(Server server) { write(getWritableDatabase(), server); }
    void turn(long id, boolean on) { Server s = read(id); change(new Server(id, on, s.legacy, s.start, s.checkedAt, s.left, s.problem, s.tools)); }
    void problem(long id, String problem) { Server s = read(id); change(new Server(id, s.on, s.legacy, s.start, s.checkedAt, s.left, problem, s.tools)); }
    void start(long id, McpTool.Permission start) {
        if (start == McpTool.Permission.ALWAYS) throw new IllegalArgumentException("New tools cannot start as always allowed");
        Server s = read(id); change(new Server(id, s.on, s.legacy, start, s.checkedAt, s.left, s.problem, s.tools));
    }

    /** Saves what the server offers now, joined with earlier decisions. */
    synchronized Server offered(long id, McpClient.Listing now, long at) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Server before = read(id);
            List<McpTool.Saved> tools = McpTool.merge(before.tools, now.tools, before.start);
            Server next = new Server(id, before.on, now.legacy, before.start, at, now.left, null, tools);
            write(db, next);
            db.delete("tools", "server=?", args(id));
            int place = 0;
            for (McpTool.Saved one : tools) {
                ContentValues v = new ContentValues();
                v.put("server", id); v.put("place", place++); v.put("name", one.tool.name); v.put("title", one.tool.title); v.put("about", one.tool.description);
                v.put("input", one.tool.schema); v.put("reads", one.tool.saysReads ? 1 : 0); v.put("print", one.tool.print); v.put("permission", one.permission.name()); v.put("changed", one.changed ? 1 : 0);
                db.insertOrThrow("tools", null, v);
            }
            db.setTransactionSuccessful();
            return next;
        } finally { db.endTransaction(); }
    }

    /** Only for the tool exactly as the person saw it. False when it changed in the meantime. */
    synchronized boolean allow(long id, McpTool tool, McpTool.Permission permission) {
        ContentValues v = new ContentValues();
        v.put("permission", permission.name()); v.put("changed", 0);
        return getWritableDatabase().update("tools", v, "server=? AND name=? AND print=?", args(id, tool.name, tool.print)) == 1;
    }

    /** One choice for many tools, all or none. Each is changed only when it is still exactly as the person saw it, and Never stays. */
    synchronized void allow(long id, java.util.Map<McpTool, McpTool.Permission> all) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (java.util.Map.Entry<McpTool, McpTool.Permission> one : all.entrySet()) {
                if (one.getValue() == McpTool.Permission.NEVER) throw new IllegalArgumentException("Never is chosen for one tool at a time");
                ContentValues v = new ContentValues(); v.put("permission", one.getValue().name()); v.put("changed", 0);
                db.update("tools", v, "server=? AND name=? AND print=? AND permission<>'NEVER'", args(id, one.getKey().name, one.getKey().print));
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void remove(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("tools", "server=?", args(id)); db.delete("servers", "id=?", args(id));
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
