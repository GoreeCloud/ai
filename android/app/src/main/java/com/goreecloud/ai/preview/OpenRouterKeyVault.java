package com.goreecloud.ai.preview;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * App-private key custody: AES-256-GCM under a non-exportable Android Keystore key, no backup.
 * The offline build accepts synthetic fixtures only. The connected build stores one provider key.
 */
final class OpenRouterKeyVault {
    private static final int IV_BYTES = 12, MAX_BYTES = 512, TAG_BYTES = 16;
    private static final int VERSION = 1, MAX_BLOB = 1 + IV_BYTES + MAX_BYTES + TAG_BYTES;
    private static final Object LOCK = new Object();
    private final Context context;
    private final boolean live;

    OpenRouterKeyVault(Context context) { this(context, false); }
    // Direct live construction is for synthetic instrumentation; the app must use live().
    OpenRouterKeyVault(Context context, boolean live) {
        this.context = context.getApplicationContext();
        this.live = live;
    }
    static OpenRouterKeyVault live(Context context) {
        if (!BuildConfig.CONNECTED_CANDIDATE) throw new IllegalStateException("Offline build cannot store provider keys");
        return new OpenRouterKeyVault(context, true);
    }
    private String alias(long scope) {
        if (scope < 0) throw new IllegalArgumentException("Invalid credential scope");
        return AccountSpace.alias(context, (live ? "gcai.connected.openrouter.key.v1." : "gcai.preview.openrouter.fixture.v1.") + scope);
    }
    private void validate(byte[] value) {
        if (!live) { validateFixture(value); return; }
        if (value == null || value.length > MAX_BYTES) throw new IllegalArgumentException("Invalid provider key");
        char[] copy = chars(value);
        try { EphemeralOpenRouterCredential.validate(copy); }
        finally { Arrays.fill(copy, '\0'); }
    }
    private static char[] chars(byte[] ascii) {
        char[] copy = new char[ascii.length];
        for (int i = 0; i < ascii.length; i++) copy[i] = (char) (ascii[i] & 0xff);
        return copy;
    }
    /** A caller-owned copy for one request. */
    char[] open(long scope) {
        if (!live) throw new IllegalStateException("Fixtures are never opened for requests");
        synchronized (LOCK) {
            byte[] value = null;
            try { value = decrypt(scope, file(scope)); return chars(value); }
            catch (Exception ignored) { throw unavailable(); }
            finally { if (value != null) Arrays.fill(value, (byte) 0); }
        }
    }
    void saveFixture(long scope, byte[] value) {
        if (live) throw new IllegalStateException("Fixture storage only");
        save(scope, value);
    }
    private AtomicFile file(long scope) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), alias(scope) + ".bin"));
    }
    private static KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); return ks;
    }
    private byte[] aad(long scope) { return alias(scope).getBytes(StandardCharsets.US_ASCII); }
    static void validateFixture(byte[] value) {
        if (value == null || value.length < 20 || value.length > MAX_BYTES)
            throw new IllegalArgumentException("Use a synthetic key beginning gcai-test-");
        byte[] prefix = "gcai-test-".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < prefix.length; i++) {
            if (value[i] != prefix[i]) throw new IllegalArgumentException("Real provider keys are not accepted in this preview");
        }
        for (byte b : value) if (!((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z')
                || (b >= '0' && b <= '9') || b == '-' || b == '_'))
            throw new IllegalArgumentException("Use a synthetic key containing letters, digits, hyphens or underscores");
    }
    private static IllegalStateException unavailable() {
        return new IllegalStateException("Credential storage unavailable; do not retry until reviewed");
    }
    private static byte[] blob(AtomicFile file) throws IOException {
        byte[] buffer = new byte[MAX_BLOB + 1];
        int count = 0;
        try (FileInputStream in = file.openRead()) {
            while (count < buffer.length) {
                int n = in.read(buffer, count, buffer.length - count);
                if (n < 0) break;
                if (n == 0) throw new IOException();
                count += n;
            }
        }
        if (count <= 1 + IV_BYTES + TAG_BYTES || count > MAX_BLOB || buffer[0] != VERSION)
            throw new IOException();
        return Arrays.copyOf(buffer, count);
    }
    private static boolean exists(AtomicFile f) {
        File base = f.getBaseFile();
        return base.exists() || new File(base.getPath() + ".bak").exists()
                || new File(base.getPath() + ".new").exists();
    }
    boolean configured(long scope) {
        synchronized (LOCK) {
            try {
                AtomicFile f = file(scope);
                if (!exists(f)) return false;
                byte[] value = decrypt(scope, f);
                Arrays.fill(value, (byte) 0);
                return true;
            } catch (Exception ignored) { throw unavailable(); }
        }
    }
    private byte[] decrypt(long scope, AtomicFile f) throws Exception {
        byte[] encoded = blob(f);
        SecretKey key = (SecretKey) store().getKey(alias(scope), null);
        if (key == null) throw new IOException();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encoded, 1, IV_BYTES));
        c.updateAAD(aad(scope));
        byte[] value = c.doFinal(encoded, 1 + IV_BYTES, encoded.length - 1 - IV_BYTES);
        try { validate(value); return value; }
        catch (IllegalArgumentException invalid) { Arrays.fill(value, (byte) 0); throw invalid; }
    }
    void save(long scope, byte[] value) {
        validate(value);
        synchronized (LOCK) {
            AtomicFile f = file(scope);
            FileOutputStream out = null;
            try {
                KeyStore ks = store();
                String name = alias(scope);
                SecretKey key = (SecretKey) ks.getKey(name, null);
                if (exists(f)) {
                    byte[] old = decrypt(scope, f);
                    Arrays.fill(old, (byte) 0);
                }
                if (key == null) {
                    KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                    generator.init(new KeyGenParameterSpec.Builder(name,
                            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256).setRandomizedEncryptionRequired(true).build());
                    key = generator.generateKey();
                }
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, key);
                c.updateAAD(aad(scope));
                byte[] iv = c.getIV();
                if (iv.length != IV_BYTES) throw new IOException();
                byte[] ciphertext = c.doFinal(value);
                out = f.startWrite();
                out.write(VERSION); out.write(iv); out.write(ciphertext);
                f.finishWrite(out); out = null;
                byte[] check = decrypt(scope, f);
                try { if (!Arrays.equals(check, value)) throw new IOException(); }
                finally { Arrays.fill(check, (byte) 0); }
            } catch (Exception ignored) {
                if (out != null) f.failWrite(out);
                throw unavailable();
            }
        }
    }
    void remove(long scope) {
        synchronized (LOCK) {
            try {
                KeyStore ks = store();
                // Revoke key before removing ciphertext; an interrupted delete fails closed.
                ks.deleteEntry(alias(scope));
                AtomicFile f = file(scope); f.delete();
                if (ks.containsAlias(alias(scope)) || exists(f)) throw new IOException();
            } catch (Exception ignored) { throw unavailable(); }
        }
    }
}
