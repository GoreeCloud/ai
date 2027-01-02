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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Facts and rules of projects on this phone. The words of a fact are locked with a key of the account that never leaves the phone. */
final class MemoryStore extends SQLiteOpenHelper {
    static final String DATABASE = "memory.db", ALIAS = "gcai.memory.v1";
    private static final int IV = 12, TAG = 16;
    private final String alias;

    MemoryStore(Context context) { super(context, DATABASE, null, 1); alias = AccountSpace.alias(context, ALIAS); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE facts (id TEXT PRIMARY KEY, project INTEGER NOT NULL, at INTEGER NOT NULL, sealed BLOB NOT NULL)");
        db.execSQL("CREATE TABLE rules (project INTEGER PRIMARY KEY, value TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { throw new IllegalStateException("Unsupported version; data preserved"); }

    /** Oldest first. */
    List<ProjectMemory.Fact> facts() throws IOException {
        List<ProjectMemory.Fact> all = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id,project,at,sealed FROM facts ORDER BY at,id", null)) {
            if (c.getCount() == 0) return all;
            SecretKey key = key(false);
            if (key == null) throw new IOException("The key is gone");
            while (c.moveToNext()) all.add(new ProjectMemory.Fact(c.getString(0), c.getLong(1), open(key, c.getString(0), c.getBlob(3)), c.getLong(2)));
        } catch (IOException told) { throw told; } catch (Exception failed) { throw new IOException("Memory cannot be read", failed); }
        return all;
    }

    /** Writes facts. The oldest of the same project go when there are too many. */
    void add(List<ProjectMemory.Fact> facts) throws IOException {
        if (facts.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            SecretKey key = key(true);
            for (ProjectMemory.Fact one : facts) {
                ContentValues v = new ContentValues(); v.put("id", one.id); v.put("project", one.project); v.put("at", one.at); v.put("sealed", seal(key, one.id, one.words));
                db.insertWithOnConflict("facts", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                db.execSQL("DELETE FROM facts WHERE project=? AND id NOT IN (SELECT id FROM facts WHERE project=? ORDER BY at DESC,id DESC LIMIT " + ProjectMemory.MOST + ")", new Object[]{one.project, one.project});
            }
            db.setTransactionSuccessful();
        } catch (Exception failed) { throw new IOException("Memory cannot be written", failed); }
        finally { db.endTransaction(); }
    }
    /** Puts a fact of a backup back. [here] is everything that is known so far, and learns it too. */
    ProjectMemory.Back restore(List<ProjectMemory.Fact> here, ProjectMemory.Fact one) throws IOException {
        ProjectMemory.Back back = ProjectMemory.back(here, one);
        if (back == ProjectMemory.Back.ADD) { add(java.util.Collections.singletonList(one)); here.add(one); }
        return back;
    }
    /** False when its project is full and this one is new. Nothing is pushed out for it. */
    boolean keep(ProjectMemory.Fact one) throws IOException {
        SQLiteDatabase db = getWritableDatabase();
        if (android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM facts WHERE project=? AND id<>?", new String[]{Long.toString(one.project), one.id}) >= ProjectMemory.MOST) return false;
        add(java.util.Collections.singletonList(one));
        return true;
    }
    /** The project is again as one for which nothing was decided. */
    void undecided(long project) { getWritableDatabase().delete("rules", "project=?", new String[]{Long.toString(project)}); }
    void remove(String id) { getWritableDatabase().delete("facts", "id=?", new String[]{id}); }
    void clear(long project) { getWritableDatabase().delete("facts", "project=?", new String[]{Long.toString(project)}); }

    Map<Long, ProjectMemory.Rules> rules() {
        Map<Long, ProjectMemory.Rules> all = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT project,value FROM rules", null)) { while (c.moveToNext()) all.put(c.getLong(0), ProjectMemory.Rules.read(c.getString(1))); }
        return all;
    }
    void rules(long project, ProjectMemory.Rules rules) {
        ContentValues v = new ContentValues(); v.put("project", project); v.put("value", rules.write());
        if (getWritableDatabase().insertWithOnConflict("rules", null, v, SQLiteDatabase.CONFLICT_REPLACE) < 0) throw new IllegalStateException("Not saved");
    }
    /** A deleted project takes its facts and rules along. */
    void leave(long project) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try { db.delete("facts", "project=?", new String[]{Long.toString(project)}); db.delete("rules", "project=?", new String[]{Long.toString(project)}); db.setTransactionSuccessful(); } finally { db.endTransaction(); }
    }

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
    private static byte[] seal(SecretKey key, String id, String words) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key); cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV(), body = cipher.doFinal(words.getBytes(StandardCharsets.UTF_8));
        byte[] all = Arrays.copyOf(iv, IV + body.length); System.arraycopy(body, 0, all, IV, body.length); return all;
    }
    private static String open(SecretKey key, String id, byte[] sealed) throws Exception {
        if (sealed.length < IV + TAG) throw new IOException("Too short");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG * 8, sealed, 0, IV)); cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(sealed, IV, sealed.length - IV), StandardCharsets.UTF_8);
    }
}
