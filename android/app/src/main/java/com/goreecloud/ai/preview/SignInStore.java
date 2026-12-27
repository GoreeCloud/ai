package com.goreecloud.ai.preview;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Who is signed in to one account. The server, Identity and the person stay known after signing out, so that nobody
 * else can open the account by signing in to it. What keeps the person signed in is sealed on this phone, never backed
 * up, and opens only for the same server, Identity and person.
 */
final class SignInStore {
    static final String ALIAS = "gcai.signin.v1";
    private static final int IV = 12, TAG = 16, MAX = 16 * 1024;
    private static final Object LOCK = new Object();

    static final class Who {
        final String server, issuer, person, name;
        Who(String server, String issuer, String person, String name) { this.server = server; this.issuer = issuer; this.person = person; this.name = name; }
        boolean same(String issuer, String person) { return this.issuer.equals(issuer) && this.person.equals(person); }
    }

    private final File file;
    private final SharedPreferences kept;
    private final String alias;

    SignInStore(Context context) {
        file = new File(context.getNoBackupFilesDir(), ALIAS + ".bin");
        kept = context.getSharedPreferences("gcai.signin", Context.MODE_PRIVATE);
        alias = AccountSpace.alias(context, ALIAS);
    }

    /** The address of a server as people type it, as the safe address that is asked. Null when it is none. */
    static String address(String typed) {
        String text = typed == null ? "" : typed.trim();
        if (text.isEmpty() || text.length() > 300) return null;
        if (!text.contains("://")) text = "https://" + text;
        try {
            URI one = new URI(text);
            String host = one.getHost(), path = one.getRawPath();
            if (!"https".equalsIgnoreCase(one.getScheme()) || host == null || one.getRawUserInfo() != null || one.getRawQuery() != null || one.getRawFragment() != null || one.getPort() == 0 || one.getPort() > 65_535) return null;
            // The connection for answers ends with /v1. It is the same server.
            if (path != null && !path.isEmpty() && !path.equals("/") && !path.equals("/v1") && !path.equals("/v1/")) return null;
            return "https://" + host.toLowerCase(Locale.ROOT) + (one.getPort() < 0 || one.getPort() == 443 ? "" : ":" + one.getPort());
        } catch (URISyntaxException bad) { return null; }
    }
    /** How the address is shown. */
    static String shown(String server) { return server.startsWith("https://") ? server.substring(8) : server; }

    /** Null when nobody ever signed in to this account. */
    Who who() {
        String server = kept.getString("server", null), issuer = kept.getString("issuer", null), person = kept.getString("person", null);
        return server == null || issuer == null || person == null ? null : new Who(server, issuer, person, kept.getString("name", ""));
    }
    /** Quick enough for the screen. Reading it can still show that it was lost. */
    boolean signedIn() { return file.exists() && who() != null; }

    private static byte[] aad(Who who) { return (ALIAS + "\n" + who.server + "\n" + who.issuer + "\n" + who.person).getBytes(StandardCharsets.UTF_8); }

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

    /** Another person or another Identity is refused. The server may move to a new address. */
    void save(Who who, String stay) throws IOException {
        synchronized (LOCK) {
            Who before = who();
            if (before != null && !before.same(who.issuer, who.person)) throw new IOException("This account belongs to somebody else");
            byte[] plain = stay.getBytes(StandardCharsets.UTF_8);
            AtomicFile safe = new AtomicFile(file);
            FileOutputStream out = null;
            try {
                if (plain.length == 0 || plain.length > MAX) throw new IOException();
                // Written before the sealed part: without it, that part would open for nobody.
                if (!kept.edit().putString("server", who.server).putString("issuer", who.issuer).putString("person", who.person).putString("name", who.name).commit()) throw new IOException();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                cipher.updateAAD(aad(who));
                byte[] sealed = cipher.doFinal(plain);
                if (cipher.getIV().length != IV) throw new IOException();
                out = safe.startWrite();
                out.write(cipher.getIV()); out.write(sealed);
                safe.finishWrite(out); out = null;
                if (!stay.equals(stay())) throw new IOException();
            } catch (Exception failed) {
                if (out != null) safe.failWrite(out);
                throw new IOException("This phone could not keep you signed in");
            } finally { Arrays.fill(plain, (byte) 0); }
        }
    }

    /** What keeps the person signed in, or null when they are signed out. */
    String stay() throws IOException {
        synchronized (LOCK) {
            Who who = who();
            if (who == null || !file.exists()) return null;
            byte[] plain = null;
            try {
                byte[] all = new AtomicFile(file).readFully();
                if (all.length <= IV + TAG || all.length > IV + TAG + MAX) throw new IOException();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG * 8, all, 0, IV));
                cipher.updateAAD(aad(who));
                plain = cipher.doFinal(all, IV, all.length - IV);
                return new String(plain, StandardCharsets.UTF_8);
            } catch (Exception failed) { throw new IOException("The sign-in on this phone cannot be read"); }
            finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
        }
    }

    /** The account stays known and is locked until the same person signs in again. */
    void out() throws IOException {
        synchronized (LOCK) {
            new AtomicFile(file).delete();
            if (file.exists()) throw new IOException("This phone could not sign you out");
        }
    }
}
