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
import java.security.MessageDigest;
import java.util.Objects;
import java.util.Base64;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One explicitly saved Personal test transcript, separate from keys and ordinary workspace storage. */
final class OpenRouterArchiveStore {
    private static final String ALIAS = "gcai.connected.personal.transcript.v1";
    private static final int IV = 12, TAG = 16, VERSION = 1;
    private static final int MAX_BLOB = 1 + IV + OpenRouterArchiveCodec.MAX_BYTES + TAG;
    private static final Object LOCK = new Object();
    private final AtomicFile file;
    private final String alias;

    OpenRouterArchiveStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), ALIAS + ".bin"));
        alias = AccountSpace.alias(context, ALIAS);
    }
    private static KeyStore keys() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); return ks;
    }
    private static byte[] aad() { return ALIAS.getBytes(StandardCharsets.US_ASCII); }
    private boolean exists() {
        File base = file.getBaseFile();
        return base.exists() || new File(base.getPath() + ".bak").exists()
                || new File(base.getPath() + ".new").exists();
    }
    private static IOException unavailable() { return new IOException("Saved conversation unavailable"); }

    String revision() throws IOException {
        synchronized (LOCK) {
            try {
                return exists() ? Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(readBlob())) : null;
            } catch (Exception rejected) { throw unavailable(); }
        }
    }

    private void checkRevision(String expected) throws IOException {
        if (!Objects.equals(expected, revision())) throw unavailable();
    }

    private byte[] readBlob() throws IOException {
        byte[] buffer = new byte[MAX_BLOB + 1];
        int count = 0;
        try (FileInputStream in = file.openRead()) {
            while (count < buffer.length) {
                int n = in.read(buffer, count, buffer.length - count);
                if (n < 0) break;
                if (n == 0) throw unavailable();
                count += n;
            }
        }
        if (count <= 1 + IV + TAG || count > MAX_BLOB || buffer[0] != VERSION) throw unavailable();
        return Arrays.copyOf(buffer, count);
    }

    private OpenRouterHistory decrypt(KeyStore ks) throws Exception {
        byte[] encoded = readBlob();
        SecretKey key = (SecretKey) ks.getKey(alias, null);
        if (key == null) throw unavailable();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encoded, 1, IV));
        cipher.updateAAD(aad());
        byte[] plain = cipher.doFinal(encoded, 1 + IV, encoded.length - 1 - IV);
        try { return OpenRouterArchiveCodec.decode(plain); }
        finally { Arrays.fill(plain, (byte) 0); }
    }

    OpenRouterHistory load(String expected) throws IOException {
        synchronized (LOCK) {
            try {
                if (expected == null) throw unavailable();
                checkRevision(expected);
                return decrypt(keys());
            } catch (Exception rejected) { throw unavailable(); }
        }
    }

    // Replacement requires explicit consent and an intact, readable prior record.
    void save(OpenRouterHistory history, String expected) throws IOException {
        synchronized (LOCK) {
            byte[] plain = OpenRouterArchiveCodec.encode(history);
            FileOutputStream out = null;
            try {
                checkRevision(expected);
                boolean existing = expected != null;
                KeyStore ks = keys();
                if (existing) decrypt(ks);
                SecretKey key = (SecretKey) ks.getKey(alias, null);
                if (key == null) {
                    KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                    generator.init(new KeyGenParameterSpec.Builder(alias,
                            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256).setRandomizedEncryptionRequired(true).build());
                    key = generator.generateKey();
                }
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                cipher.updateAAD(aad());
                byte[] iv = cipher.getIV();
                if (iv.length != IV) throw unavailable();
                byte[] ciphertext = cipher.doFinal(plain);
                out = file.startWrite();
                out.write(VERSION); out.write(iv); out.write(ciphertext);
                file.finishWrite(out); out = null;
                byte[] readback = OpenRouterArchiveCodec.encode(decrypt(ks));
                try { if (!Arrays.equals(readback, plain)) throw unavailable(); }
                finally { Arrays.fill(readback, (byte) 0); }
            } catch (Exception rejected) {
                if (out != null) file.failWrite(out);
                throw unavailable();
            } finally { Arrays.fill(plain, (byte) 0); }
        }
    }

    void remove(String expected) throws IOException {
        synchronized (LOCK) {
            try {
                KeyStore ks = keys();
                if (expected == null) throw unavailable();
                checkRevision(expected);
                ks.deleteEntry(alias);
                file.delete();
                if (ks.containsAlias(alias) || exists()) throw unavailable();
            } catch (Exception rejected) { throw unavailable(); }
        }
    }
}
