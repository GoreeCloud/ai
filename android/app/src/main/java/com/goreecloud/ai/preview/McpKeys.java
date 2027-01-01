package com.goreecloud.ai.preview;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Access keys for tool servers, and what a sign-in to one leaves, sealed on this phone and never backed up. Each opens only with its own server and address. */
final class McpKeys {
    static final String ALIAS = "gcai.mcp.keys.v1", PASSES = "gcai.mcp.passes.v1";
    /** Two tokens and where they are for. */
    static final int MAX_PASS = 48 * 1024;
    private static final int IV = 12, TAG = 16;
    private static final Object LOCK = new Object();
    private final File directory;
    /** Each account has a key of its own. */
    private final String alias, name; private final int most;

    McpKeys(Context context) { this(context, ALIAS, McpInventoryAuthorization.MAX_TOKEN); }
    static McpKeys passes(Context context) { return new McpKeys(context, PASSES, MAX_PASS); }
    private McpKeys(Context context, String name, int most) { this.name = name; this.most = most; directory = new File(context.getNoBackupFilesDir(), name); alias = AccountSpace.alias(context, name); }

    private void check(char[] owned) {
        if (name.equals(ALIAS)) { McpInventoryAuthorization.validate(owned); return; }
        if (owned.length < 1 || owned.length > most) throw new IllegalArgumentException("That sign-in cannot be kept");
        for (char one : owned) if (one < ' ' || one > '~') throw new IllegalArgumentException("That sign-in cannot be kept");
    }

    private AtomicFile file(long server) {
        if (server < 1) throw new IllegalArgumentException("Invalid server");
        return new AtomicFile(new File(directory, server + ".bin"));
    }
    private byte[] aad(long server, String endpoint) { return (name + "|" + server + "|" + endpoint).getBytes(StandardCharsets.UTF_8); }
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

    boolean has(long server) { return file(server).getBaseFile().exists(); }

    /** Takes over the array and clears it. */
    void put(long server, String endpoint, char[] owned) throws IOException {
        byte[] plain = new byte[owned.length];
        FileOutputStream out = null;
        AtomicFile file = file(server);
        synchronized (LOCK) {
            try {
                check(owned);
                for (int i = 0; i < owned.length; i++) plain[i] = (byte) owned[i];
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                cipher.updateAAD(aad(server, endpoint));
                byte[] sealed = cipher.doFinal(plain);
                if (cipher.getIV().length != IV) throw new IOException();
                out = file.startWrite();
                out.write(cipher.getIV()); out.write(sealed);
                file.finishWrite(out); out = null;
                char[] back = get(server, endpoint);
                boolean same = Arrays.equals(back, owned);
                Arrays.fill(back, '\0');
                if (!same) throw new IOException();
            } catch (IllegalArgumentException refused) { throw refused; }
            catch (Exception failed) { if (out != null) file.failWrite(out); throw new IOException("Access key could not be saved"); }
            finally { Arrays.fill(plain, (byte) 0); Arrays.fill(owned, '\0'); }
        }
    }

    /** A copy that belongs to the caller. */
    char[] get(long server, String endpoint) throws IOException {
        synchronized (LOCK) {
            byte[] plain = null;
            try {
                byte[] all = file(server).readFully();
                if (all.length <= IV + TAG || all.length > IV + TAG + most) throw new IOException();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG * 8, all, 0, IV));
                cipher.updateAAD(aad(server, endpoint));
                plain = cipher.doFinal(all, IV, all.length - IV);
                char[] key = new char[plain.length];
                for (int i = 0; i < plain.length; i++) key[i] = (char) (plain[i] & 0xff);
                return key;
            } catch (Exception failed) { throw new IOException("Access key could not be read"); }
            finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
        }
    }

    /** Removes keys whose server is gone, for example because its project was deleted. */
    void keepOnly(java.util.Set<Long> servers) {
        synchronized (LOCK) {
            File[] all = directory.listFiles();
            if (all != null) for (File one : all) {
                String name = one.getName().replaceAll("\\..*", "");
                if (!name.matches("[0-9]{1,18}") || !servers.contains(Long.parseLong(name))) one.delete();
            }
        }
    }

    void remove(long server) throws IOException {
        synchronized (LOCK) {
            AtomicFile file = file(server);
            file.delete();
            if (file.getBaseFile().exists()) throw new IOException("Access key could not be removed");
        }
    }
}
