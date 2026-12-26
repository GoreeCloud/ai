package com.goreecloud.ai.preview;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Documents written in the app, each sealed on this phone under its own number. */
final class DocStore {
    static final String ALIAS = "gcai.documents.v1";
    static final int MAX = 500;
    private static final int VERSION = 1, IV = 12, TAG = 16, MAX_FILE = 1 + IV + 8 + 8 + 4 * Doc.MAX_TITLE + Doc.MAX_BYTES + TAG;
    private static final Object LOCK = new Object();

    static final class Saved {
        final String id, title, body; final long updatedAt;
        Saved(String id, String title, String body, long updatedAt) {
            if (id == null || !id.matches("[0-9a-f]{32}") || updatedAt < 0) throw new IllegalArgumentException("Invalid document");
            this.id = id; this.title = Doc.title(title); this.body = WorkspaceRules.text(body, Doc.MAX_BYTES, false); this.updatedAt = updatedAt;
        }
    }
    static final class Listing { final List<Saved> documents; final int unreadable; Listing(List<Saved> documents, int unreadable) { this.documents = documents; this.unreadable = unreadable; } }

    private final File directory;
    /** Each account has a key of its own. */
    private final String alias;
    DocStore(Context context) { directory = new File(context.getNoBackupFilesDir(), ALIAS); alias = AccountSpace.alias(context, ALIAS); }

    private static IOException unavailable() { return new IOException("Document unavailable"); }
    private AtomicFile file(String id) {
        if (id == null || !id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid document");
        return new AtomicFile(new File(directory, id + ".bin"));
    }
    private static byte[] aad(String id) { return (ALIAS + "|" + id).getBytes(StandardCharsets.US_ASCII); }
    private SecretKey key(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        SecretKey key = (SecretKey) keys.getKey(alias, null);
        if (key != null) return key;
        if (!create) throw unavailable();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    static String newId() { return java.util.UUID.randomUUID().toString().replace("-", ""); }

    private List<String> ids() {
        List<String> ids = new ArrayList<>();
        File[] all = directory.listFiles();
        if (all != null) for (File one : all) {
            String name = one.getName().replaceAll("\\.bin(\\.bak|\\.new)?$", "");
            if (name.matches("[0-9a-f]{32}") && !ids.contains(name)) ids.add(name);
        }
        return ids;
    }
    boolean has(String id) { return ids().contains(id); }

    /** Newest first. */
    Listing list() {
        synchronized (LOCK) {
            List<Saved> found = new ArrayList<>();
            int unreadable = 0;
            for (String id : ids()) try { found.add(get(id)); } catch (IOException damaged) { unreadable++; }
            Collections.sort(found, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
            return new Listing(found, unreadable);
        }
    }

    Saved get(String id) throws IOException {
        synchronized (LOCK) {
            byte[] plain = null;
            try {
                byte[] all = file(id).readFully();
                if (all.length < 1 + IV + TAG || all.length > MAX_FILE || all[0] != VERSION) throw unavailable();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG * 8, all, 1, IV));
                cipher.updateAAD(aad(id));
                plain = cipher.doFinal(all, 1 + IV, all.length - 1 - IV);
                try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
                    long updatedAt = in.readLong();
                    byte[] title = new byte[in.readInt()]; in.readFully(title);
                    byte[] body = new byte[in.available()]; in.readFully(body);
                    return new Saved(id, new String(title, StandardCharsets.UTF_8), new String(body, StandardCharsets.UTF_8), updatedAt);
                }
            } catch (Exception | OutOfMemoryError damaged) { throw unavailable(); }
            finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
        }
    }

    /** Written whole or not at all, then read back before it counts as saved. */
    void put(Saved one) throws IOException {
        synchronized (LOCK) {
            if (!has(one.id) && ids().size() >= MAX) throw new IOException("Document storage is full");
            AtomicFile file = file(one.id);
            FileOutputStream raw = null;
            byte[] plain = null;
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw unavailable();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream out = new DataOutputStream(bytes)) {
                    byte[] title = one.title.getBytes(StandardCharsets.UTF_8);
                    out.writeLong(one.updatedAt); out.writeInt(title.length); out.write(title); out.write(one.body.getBytes(StandardCharsets.UTF_8));
                }
                plain = bytes.toByteArray();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                cipher.updateAAD(aad(one.id));
                byte[] sealed = cipher.doFinal(plain);
                if (cipher.getIV().length != IV) throw unavailable();
                raw = file.startWrite();
                raw.write(VERSION); raw.write(cipher.getIV()); raw.write(sealed);
                file.finishWrite(raw); raw = null;
                Saved back = get(one.id);
                if (!back.body.equals(one.body) || !back.title.equals(one.title)) throw unavailable();
            } catch (Exception failed) { if (raw != null) file.failWrite(raw); throw new IOException("Document could not be saved"); }
            finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
        }
    }

    /** From a backup. False when this phone already has it, whatever it says now; that one is left alone. */
    boolean restore(Saved one) throws IOException { if (has(one.id)) return false; put(one); return true; }

    void remove(String id) throws IOException {
        synchronized (LOCK) { AtomicFile file = file(id); file.delete(); if (file.getBaseFile().exists()) throw unavailable(); }
    }
}
