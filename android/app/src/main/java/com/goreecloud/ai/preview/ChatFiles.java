package com.goreecloud.ai.preview;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Pictures, sounds, videos and file words given in saved chats, encrypted on this phone. Each is sealed to its own chat. */
final class ChatFiles {
    static final String ALIAS = "gcai.chat.files.v1";
    private static final int VERSION = 1, IV = 12, TAG = 16;
    private static final int MAX_CONTENT = Attachment.MAX_BYTES;
    private static final Pattern FILE = Pattern.compile("([0-9a-f]{32})-([0-9a-f]{32})\\.bin(\\.bak|\\.new)?");
    private static final Object LOCK = new Object();
    private final File directory;
    /** Each account has a key of its own. */
    private final String alias;

    ChatFiles(Context context) { directory = new File(context.getNoBackupFilesDir(), ALIAS); alias = AccountSpace.alias(context, ALIAS); }

    private static IOException unavailable() { return new IOException("Attachment unavailable"); }

    private AtomicFile file(String chat, String id) {
        if (chat == null || id == null || !chat.matches("[0-9a-f]{32}") || !id.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid attachment");
        return new AtomicFile(new File(directory, chat + "-" + id + ".bin"));
    }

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

    private static byte[] aad(String chat, String id) { return (ALIAS + "|" + chat + "|" + id).getBytes(StandardCharsets.US_ASCII); }

    boolean has(String chat, String id) { return file(chat, id).getBaseFile().exists(); }

    /** Written atomically, then read back before it counts as kept. */
    void put(String chat, Attachment what, byte[] content) throws IOException {
        if (!what.fits(content)) throw new IllegalArgumentException("Attachment does not match");
        synchronized (LOCK) {
            AtomicFile file = file(chat, what.id);
            FileOutputStream raw = null;
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw unavailable();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                if (cipher.getIV().length != IV) throw unavailable();
                cipher.updateAAD(aad(chat, what.id));
                byte[] sealed = cipher.doFinal(content);
                raw = file.startWrite();
                DataOutputStream out = new DataOutputStream(raw);
                out.writeByte(VERSION); out.write(cipher.getIV()); out.write(sealed);
                out.flush();
                file.finishWrite(raw); raw = null;
                if (!Arrays.equals(get(chat, what), content)) throw unavailable();
            } catch (Exception rejected) {
                if (raw != null) file.failWrite(raw);
                throw unavailable();
            }
        }
    }

    byte[] get(String chat, Attachment what) throws IOException {
        synchronized (LOCK) {
            try (DataInputStream in = new DataInputStream(file(chat, what.id).openRead())) {
                if (in.readUnsignedByte() != VERSION) throw unavailable();
                byte[] iv = new byte[IV]; in.readFully(iv);
                ByteArrayOutputStream rest = new ByteArrayOutputStream();
                byte[] buffer = new byte[16_384];
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    if (rest.size() + n > MAX_CONTENT + TAG) throw unavailable();
                    rest.write(buffer, 0, n);
                }
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG * 8, iv));
                cipher.updateAAD(aad(chat, what.id));
                byte[] content = cipher.doFinal(rest.toByteArray());
                if (!what.fits(content)) throw unavailable();
                return content;
            } catch (Exception rejected) { throw unavailable(); }
        }
    }

    private List<File> of(String chat) {
        List<File> found = new ArrayList<>();
        File[] all = directory.listFiles();
        if (all != null) for (File one : all) {
            Matcher m = FILE.matcher(one.getName());
            if (m.matches() && m.group(1).equals(chat)) found.add(one);
        }
        return found;
    }

    /** Everything given in one chat, when the chat itself is deleted. */
    void removeAll(String chat) throws IOException {
        synchronized (LOCK) {
            for (File one : of(chat)) if (!one.delete() && one.exists()) throw unavailable();
        }
    }
}
