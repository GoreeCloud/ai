package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Offline definitions only: never a network address admission, token or executable grant. */
final class McpDefinitionStore extends SQLiteOpenHelper {
    static final String DATABASE = "mcp-definitions.db";
    static final int MAX = 500;
    static final long PERSONAL = 0;
    private final WorkspaceStore projects;

    static final class Definition {
        final long id;
        final String label, endpoint, purpose;
        Definition(long id, String label, String endpoint, String purpose) {
            this.id = id; this.label = label; this.endpoint = endpoint; this.purpose = purpose;
        }
    }
    static final class Snapshot {
        final long revision;
        final List<Definition> definitions;
        Snapshot(long revision, List<Definition> definitions) {
            this.revision = revision;
            this.definitions = Collections.unmodifiableList(definitions);
        }
    }
    McpDefinitionStore(Context context, WorkspaceStore projects) {
        super(context, DATABASE, null, 1);
        this.projects = projects;
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE scope_revisions (scope INTEGER PRIMARY KEY, revision INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE definitions (id INTEGER PRIMARY KEY AUTOINCREMENT, scope INTEGER NOT NULL, label TEXT NOT NULL, endpoint TEXT NOT NULL, purpose TEXT NOT NULL, UNIQUE(scope,label))");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported MCP definition database version; data preserved");
    }
    static String label(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,63}") || !value.equals(value.trim()))
            throw new IllegalArgumentException("Use a short connection name");
        return value;
    }
    static String endpoint(String value) {
        if (value == null || value.length() > 512 || !value.matches("[!-~]+") || value.indexOf('\\') >= 0)
            throw new IllegalArgumentException("Use a credential-free HTTPS endpoint");
        try {
            URI u = new URI(value);
            String path = u.getRawPath();
            if (!"https".equals(u.getScheme()) || u.getHost() == null || !u.getHost().matches("[A-Za-z0-9.-]+")
                    || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null
                    || (u.getPort() != -1 && u.getPort() != 443)
                    || path == null || (!path.isEmpty() && !path.matches("/[A-Za-z0-9._~/-]*")))
                throw new IllegalArgumentException();
        } catch (java.net.URISyntaxException | IllegalArgumentException ignored) {
            throw new IllegalArgumentException("Use HTTPS without credentials, query, fragment or custom port");
        }
        return value;
    }
    static String purpose(String value) {
        if (!"general".equals(value) && !"search".equals(value))
            throw new IllegalArgumentException("Invalid connection purpose");
        return value;
    }
    private void scope(long scope) {
        if (scope < 0) throw new IllegalArgumentException("Invalid connection scope");
        if (scope != PERSONAL) projects.read(scope);
    }
    private static String[] args(long scope) { return new String[]{Long.toString(scope)}; }
    private static long revision(SQLiteDatabase db, long scope) {
        try (Cursor c = db.rawQuery("SELECT revision FROM scope_revisions WHERE scope=?", args(scope))) {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        }
    }
    private static void advance(SQLiteDatabase db, long scope, long expected) {
        if (expected < 0 || expected == Long.MAX_VALUE || revision(db, scope) != expected)
            throw new IllegalArgumentException("Connections changed; reload before editing");
        ContentValues v = new ContentValues();
        v.put("scope", scope); v.put("revision", expected + 1);
        if (db.insertWithOnConflict("scope_revisions", null, v, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            throw new IllegalStateException("Could not update connection revision");
    }
    Snapshot list(long scope) {
        scope(scope);
        SQLiteDatabase db = getReadableDatabase();
        db.beginTransaction();
        try {
            long revision = revision(db, scope);
            List<Definition> values = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT id,label,endpoint,purpose FROM definitions WHERE scope=? ORDER BY label,id LIMIT " + (MAX + 1), args(scope))) {
                while (c.moveToNext()) values.add(new Definition(c.getLong(0), c.getString(1), c.getString(2), c.getString(3)));
            }
            if (values.size() > MAX) throw new IllegalStateException("Connection inventory exceeds capacity");
            db.setTransactionSuccessful();
            return new Snapshot(revision, values);
        } finally { db.endTransaction(); }
    }
    void add(long scope, long expected, String label, String endpoint, String purpose) {
        scope(scope);
        label = label(label); endpoint = endpoint(endpoint); purpose = purpose(purpose);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            advance(db, scope, expected);
            if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM definitions WHERE scope=?", args(scope)) >= MAX)
                throw new IllegalArgumentException("Connection capacity reached");
            if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM definitions WHERE scope=? AND label=?",
                    new String[]{Long.toString(scope), label}) != 0)
                throw new IllegalArgumentException("Connection name already exists");
            ContentValues v = new ContentValues();
            v.put("scope", scope); v.put("label", label); v.put("endpoint", endpoint); v.put("purpose", purpose);
            db.insertOrThrow("definitions", null, v);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    private static void more(SQLiteDatabase db, long scope) { advance(db, scope, revision(db, scope)); }
    /** Servers that were saved inside a project become servers of the person. They keep their number. Returns the project of each. Only for projects that are still there. */
    java.util.Map<Long, Long> lift(java.util.Set<Long> known) {
        SQLiteDatabase db = getWritableDatabase();
        java.util.Map<Long, Long> lifted = new java.util.LinkedHashMap<>();
        db.beginTransaction();
        try {
            List<String> labels = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT id,scope,label FROM definitions WHERE scope<>0 ORDER BY id", null)) { while (c.moveToNext()) if (known.contains(c.getLong(1))) { lifted.put(c.getLong(0), c.getLong(1)); labels.add(c.getString(2)); } }
            int at = 0;
            for (long id : lifted.keySet()) {
                String label = labels.get(at++), free = label;
                for (int n = 2; DatabaseUtils.longForQuery(db, "SELECT count(*) FROM definitions WHERE scope=0 AND label=? COLLATE NOCASE", new String[]{free}) != 0; n++) { String end = " " + n; free = label.substring(0, Math.min(label.length(), 64 - end.length())).trim() + end; }
                ContentValues v = new ContentValues(); v.put("scope", PERSONAL); v.put("label", label(free));
                db.update("definitions", v, "id=?", args(id));
            }
            if (!lifted.isEmpty()) { more(db, PERSONAL); for (long scope : new java.util.TreeSet<>(lifted.values())) more(db, scope); }
            db.setTransactionSuccessful();
            return lifted;
        } finally { db.endTransaction(); }
    }
    /** The same server at a new address. Nothing that opened the old one goes along. */
    void move(long id, String endpoint) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues(); v.put("endpoint", endpoint(endpoint));
            if (db.update("definitions", v, "scope=0 AND id=?", args(id)) != 1) throw new IllegalArgumentException("Connection not available in this workspace");
            more(db, PERSONAL);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    void remove(long scope, long expected, long id) {
        scope(scope);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            advance(db, scope, expected);
            if (db.delete("definitions", "scope=? AND id=?", new String[]{Long.toString(scope), Long.toString(id)}) != 1)
                throw new IllegalArgumentException("Connection not available in this workspace");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
