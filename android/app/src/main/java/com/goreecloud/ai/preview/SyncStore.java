package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * What this phone knows about the server's copy of one account: revisions, marks and places, and never a text. A text
 * that has to wait for something else, such as a chat whose messages have not come yet, is locked with a key of the account.
 * If this is ever lost, everything is compared again and nothing else happens.
 */
final class SyncStore extends SQLiteOpenHelper implements AccountSync.Memory {
    static final String DATABASE = "account-sync.db", ALIAS = "gcai.sync.v1";
    private static final int IV = 12, TAG = 16;
    private final String alias;
    private Map<String, AccountSync.Known> known;
    /** Told after each step that is safely remembered. */
    Runnable learned;

    SyncStore(Context context) { super(context, DATABASE, null, 1); alias = AccountSpace.alias(context, ALIAS); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE state (name TEXT PRIMARY KEY, value TEXT NOT NULL)");
        db.execSQL("CREATE TABLE known (name TEXT PRIMARY KEY, revision INTEGER NOT NULL, mark TEXT NOT NULL)");
        // By chat and picture, or by project file: the SHA-256 of what it holds.
        db.execSQL("CREATE TABLE shas (thing TEXT PRIMARY KEY, sha TEXT NOT NULL)");
        db.execSQL("CREATE INDEX by_sha ON shas(sha)");
        db.execSQL("CREATE TABLE places (chat TEXT NOT NULL, message TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (chat, message))");
        // Chats whose project has not come yet.
        db.execSQL("CREATE TABLE belongs (chat TEXT PRIMARY KEY, project TEXT NOT NULL)");
        db.execSQL("CREATE TABLE waiting (name TEXT PRIMARY KEY, sealed BLOB NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { throw new IllegalStateException("Unsupported version; data preserved"); }

    private static String[] args(String... all) { return all; }

    String state(String name) { try (Cursor c = getReadableDatabase().rawQuery("SELECT value FROM state WHERE name=?", args(name))) { return c.moveToFirst() ? c.getString(0) : null; } }
    void state(String name, String value) { ContentValues v = new ContentValues(); v.put("name", name); v.put("value", value); getWritableDatabase().insertWithOnConflict("state", null, v, SQLiteDatabase.CONFLICT_REPLACE); }

    @Override public long after() { String after = state("after"); return after == null ? 0 : Long.parseLong(after); }
    @Override public String epoch() { String epoch = state("epoch"); return epoch == null ? "" : epoch; }
    @Override public Map<String, AccountSync.Known> known() {
        if (known == null) {
            known = new HashMap<>();
            try (Cursor c = getReadableDatabase().rawQuery("SELECT name,revision,mark FROM known", null)) { while (c.moveToNext()) known.put(c.getString(0), new AccountSync.Known(c.getLong(1), c.getString(2))); }
        }
        return known;
    }
    @Override public void learn(Map<String, AccountSync.Known> changed) {
        if (changed.isEmpty()) return;
        known();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Map.Entry<String, AccountSync.Known> one : changed.entrySet()) {
                ContentValues v = new ContentValues(); v.put("name", one.getKey()); v.put("revision", one.getValue().revision); v.put("mark", one.getValue().mark);
                db.insertWithOnConflict("known", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        known.putAll(changed);
        if (learned != null) learned.run();
    }
    @Override public void read(long after, String epoch) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try { state("after", Long.toString(after)); state("epoch", epoch); db.setTransactionSuccessful(); } finally { db.endTransaction(); }
    }
    @Override public void forget() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try { db.delete("known", null, null); db.delete("state", "name IN ('after','epoch')", null); db.setTransactionSuccessful(); } finally { db.endTransaction(); }
        known = new HashMap<>();
    }

    /** A newer app may understand what the one before left alone, so that is asked for once more. */
    void app(int version) {
        String before = state("app");
        if (Integer.toString(version).equals(before)) return;
        Map<String, AccountSync.Known> again = new HashMap<>();
        for (Map.Entry<String, AccountSync.Known> one : known().entrySet()) if (one.getValue().mark.equals(AccountSync.Known.ODD)) again.put(one.getKey(), new AccountSync.Known(0, AccountSync.Known.GONE));
        if (!again.isEmpty()) { learn(again); read(0, epoch()); }
        state("app", Integer.toString(version));
    }

    String sha(String thing) { try (Cursor c = getReadableDatabase().rawQuery("SELECT sha FROM shas WHERE thing=?", args(thing))) { return c.moveToFirst() ? c.getString(0) : null; } }
    void sha(String thing, String sha) { ContentValues v = new ContentValues(); v.put("thing", thing); v.put("sha", sha); getWritableDatabase().insertWithOnConflict("shas", null, v, SQLiteDatabase.CONFLICT_REPLACE); }
    List<String> holding(String sha) { List<String> all = new java.util.ArrayList<>(); try (Cursor c = getReadableDatabase().rawQuery("SELECT thing FROM shas WHERE sha=?", args(sha))) { while (c.moveToNext()) all.add(c.getString(0)); } return all; }

    Map<String, Long> places(String chat) { Map<String, Long> all = new HashMap<>(); try (Cursor c = getReadableDatabase().rawQuery("SELECT message,n FROM places WHERE chat=?", args(chat))) { while (c.moveToNext()) all.put(c.getString(0), c.getLong(1)); } return all; }
    void places(String chat, List<String> ids, List<Long> n) {
        Map<String, Long> before = places(chat);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < ids.size(); i++) if (!n.get(i).equals(before.remove(ids.get(i)))) {
                ContentValues v = new ContentValues(); v.put("chat", chat); v.put("message", ids.get(i)); v.put("n", n.get(i));
                db.insertWithOnConflict("places", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            for (String gone : before.keySet()) if (!ids.contains(gone)) db.delete("places", "chat=? AND message=?", args(chat, gone));
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    String belongs(String chat) { try (Cursor c = getReadableDatabase().rawQuery("SELECT project FROM belongs WHERE chat=?", args(chat))) { return c.moveToFirst() ? c.getString(0) : ""; } }
    void belongs(String chat, String project) {
        if (project.isEmpty()) { getWritableDatabase().delete("belongs", "chat=?", args(chat)); return; }
        ContentValues v = new ContentValues(); v.put("chat", chat); v.put("project", project); getWritableDatabase().insertWithOnConflict("belongs", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }
    List<String> longingFor(String project) { List<String> all = new java.util.ArrayList<>(); try (Cursor c = getReadableDatabase().rawQuery("SELECT chat FROM belongs WHERE project=?", args(project))) { while (c.moveToNext()) all.add(c.getString(0)); } return all; }

    // What waits, locked

    private SecretKey key(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        SecretKey key = (SecretKey) keys.getKey(alias, null);
        if (key != null || !create) return key;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
    void waits(String name, String text) throws IOException {
        if (text == null) { getWritableDatabase().delete("waiting", "name=?", args(name)); return; }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD((ALIAS + "|" + name).getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)), all = Arrays.copyOf(cipher.getIV(), IV + sealed.length);
            if (cipher.getIV().length != IV) throw new IOException();
            System.arraycopy(sealed, 0, all, IV, sealed.length);
            ContentValues v = new ContentValues(); v.put("name", name); v.put("sealed", all);
            getWritableDatabase().insertWithOnConflict("waiting", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception failed) { throw new IOException("This phone could not keep what is waiting"); }
    }
    /** What cannot be opened any more is dropped. The server still has it. */
    Map<String, String> waiting() {
        Map<String, String> all = new LinkedHashMap<>();
        List<String> bad = new java.util.ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT name,sealed FROM waiting", null)) {
            while (c.moveToNext()) {
                String name = c.getString(0); byte[] sealed = c.getBlob(1);
                try {
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG * 8, sealed, 0, IV));
                    cipher.updateAAD((ALIAS + "|" + name).getBytes(StandardCharsets.UTF_8));
                    all.put(name, new String(cipher.doFinal(sealed, IV, sealed.length - IV), StandardCharsets.UTF_8));
                } catch (Exception damaged) { bad.add(name); }
            }
        }
        for (String name : bad) getWritableDatabase().delete("waiting", "name=?", args(name));
        return all;
    }
}
