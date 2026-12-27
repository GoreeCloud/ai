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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The words of each file a person added to a project, encrypted on this phone. Names and switches are
 * sealed apart from the words, so showing the list never opens a file. Only files switched on are sent.
 */
final class ProjectFiles {
    static final String ALIAS = "gcai.project.files.v1";
    static final int MAX_FILES = 40, MAX_NAME_BYTES = 200;
    /** Words are counted in pages of about 3,000 characters, so a person can judge the size. */
    static final int PAGE_BYTES = 3_000;
    private static final int VERSION = 1, IV = 12, TAG = 16, MAX_HEADER = 1_024;
    private static final Pattern FILE = Pattern.compile("([1-9][0-9]{0,18})-([0-9a-f]{32})\\.bin");
    private static final Object LOCK = new Object();

    static final class Item {
        final long project; final String id, name, kind; final boolean on; final int bytes;
        Item(long project, String id, String name, String kind, boolean on, int bytes) {
            this.project = project; this.id = id; this.name = name; this.kind = kind; this.on = on; this.bytes = bytes;
        }
        int pages() { return pagesFor(bytes); }
    }
    static final class Listing {
        final List<Item> items; final int unreadable;
        Listing(List<Item> items, int unreadable) { this.items = items; this.unreadable = unreadable; }
    }
    static int pagesFor(int bytes) { return (bytes + PAGE_BYTES - 1) / PAGE_BYTES; }

    private final File directory;
    /** Each account has a key of its own. */
    private final String alias;
    ProjectFiles(Context context) { directory = new File(context.getNoBackupFilesDir(), ALIAS); alias = AccountSpace.alias(context, ALIAS); }

    private static IOException unavailable() { return new IOException("Project file unavailable"); }

    private AtomicFile file(long project, String id) {
        if (project <= 0 || id == null || !id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid file");
        return new AtomicFile(new File(directory, project + "-" + id + ".bin"));
    }

    private List<String> ids(long project) throws IOException {
        List<String> ids = new ArrayList<>();
        if (!directory.exists()) return ids;
        String[] names = directory.list();
        if (names == null) throw unavailable();
        for (String name : names) {
            Matcher m = FILE.matcher(name);
            if (m.matches() && m.group(1).equals(Long.toString(project))) ids.add(m.group(2));
        }
        return ids;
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

    // Binds each part to its own project, file and role, so parts cannot be swapped.
    private static byte[] aad(long project, String id, char part) {
        return (ALIAS + "|" + project + "|" + id + "|" + part).getBytes(StandardCharsets.US_ASCII);
    }

    private static void seal(SecretKey key, long project, String id, char part, byte[] plain, DataOutputStream out) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        if (cipher.getIV().length != IV) throw unavailable();
        cipher.updateAAD(aad(project, id, part));
        byte[] sealed = cipher.doFinal(plain);
        out.write(cipher.getIV()); out.writeInt(sealed.length); out.write(sealed);
    }

    private static byte[] open(SecretKey key, long project, String id, char part, int limit, DataInputStream in) throws Exception {
        byte[] iv = new byte[IV]; in.readFully(iv);
        int size = in.readInt();
        if (size < TAG || size > limit + TAG) throw unavailable();
        byte[] sealed = new byte[size]; in.readFully(sealed);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(project, id, part));
        return cipher.doFinal(sealed);
    }

    private Item header(SecretKey key, long project, String id, DataInputStream in) throws Exception {
        if (in.readUnsignedByte() != VERSION) throw unavailable();
        byte[] plain = open(key, project, id, 'h', MAX_HEADER, in);
        try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(plain))) {
            Item item = new Item(project, id, name(data.readUTF()), kind(data.readUTF()), data.readBoolean(), data.readInt());
            if (data.read() != -1 || item.bytes < 1) throw unavailable();
            return item;
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    static String kind(String kind) {
        if (!kind.matches("md|csv|doc|pdf|code|txt")) throw new IllegalArgumentException("Invalid kind");
        return kind;
    }

    /** One line, trimmed to fit. A file name is shown to the person and sent beside its words. */
    static String name(String value) {
        StringBuilder out = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < value.length(); ) {
            int c = value.codePointAt(i); i += Character.charCount(c);
            if (Character.isISOControl(c) || c == '"' || c == '<' || c == '>' || (c >= 0xD800 && c <= 0xDFFF)) c = ' ';
            bytes += new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_NAME_BYTES) break;
            out.appendCodePoint(c);
        }
        String name = out.toString().trim();
        return name.isEmpty() ? "File" : name;
    }

    /** By name. A damaged file is counted, left in place, and never hides the others. */
    Listing list(long project) throws IOException {
        synchronized (LOCK) {
            List<Item> items = new ArrayList<>();
            int unreadable = 0;
            List<String> ids = ids(project);
            if (ids.isEmpty()) return new Listing(items, 0);
            SecretKey key;
            try { key = key(false); } catch (Exception missing) { return new Listing(items, ids.size()); }
            for (String id : ids) {
                try (DataInputStream in = new DataInputStream(file(project, id).openRead())) { items.add(header(key, project, id, in)); }
                catch (Exception damaged) { unreadable++; }
            }
            items.sort((a, b) -> { int by = a.name.compareToIgnoreCase(b.name); return by != 0 ? by : a.id.compareTo(b.id); });
            return new Listing(items, unreadable);
        }
    }

    String text(Item item) throws IOException {
        synchronized (LOCK) {
            try (DataInputStream in = new DataInputStream(file(item.project, item.id).openRead())) {
                SecretKey key = key(false);
                header(key, item.project, item.id, in);
                byte[] plain = open(key, item.project, item.id, 'b', FileText.MAX_TEXT, in);
                try { return new String(plain, StandardCharsets.UTF_8); }
                finally { Arrays.fill(plain, (byte) 0); }
            } catch (Exception rejected) { throw unavailable(); }
        }
    }

    Item add(long project, String name, String kind, String text, boolean on) throws IOException {
        synchronized (LOCK) {
            if (ids(project).size() >= MAX_FILES) throw new FileText.Refused("A project holds up to " + MAX_FILES + " files.");
            return write(new Item(project, ChatLibrary.newId(), name(name), kind(kind), on,
                    text.getBytes(StandardCharsets.UTF_8).length), text);
        }
    }

    /** Brings a file back under its own ID. False when it is already here; the one on this phone is left alone. */
    boolean restore(long project, ChatBackup.Paper paper, boolean on) throws IOException {
        synchronized (LOCK) {
            List<String> here = ids(project);
            if (here.contains(paper.id)) return false;
            if (here.size() >= MAX_FILES) throw new FileText.Refused("A project holds up to " + MAX_FILES + " files.");
            write(new Item(project, paper.id, paper.name, paper.kind, on, paper.text.getBytes(StandardCharsets.UTF_8).length), paper.text);
            return true;
        }
    }

    /** What the server has for this file. One already here is replaced. */
    Item keep(long project, String id, String name, String kind, boolean on, String text) throws IOException {
        synchronized (LOCK) {
            List<String> here = ids(project);
            if (!here.contains(id) && here.size() >= MAX_FILES) throw new FileText.Refused("A project holds up to " + MAX_FILES + " files.");
            return write(new Item(project, id, name(name), kind(kind), on, text.getBytes(StandardCharsets.UTF_8).length), text);
        }
    }

    Item turn(Item item, boolean on) throws IOException {
        synchronized (LOCK) { return write(new Item(item.project, item.id, item.name, item.kind, on, item.bytes), text(item)); }
    }

    /** Written atomically, then read back before it counts as saved. */
    private Item write(Item item, String text) throws IOException {
        WorkspaceRules.text(text, FileText.MAX_TEXT, true);
        AtomicFile file = file(item.project, item.id);
        byte[] plain = text.getBytes(StandardCharsets.UTF_8);
        FileOutputStream raw = null;
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) throw unavailable();
            SecretKey key = key(true);
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            DataOutputStream fields = new DataOutputStream(header);
            fields.writeUTF(item.name); fields.writeUTF(item.kind); fields.writeBoolean(item.on); fields.writeInt(item.bytes);
            raw = file.startWrite();
            DataOutputStream out = new DataOutputStream(raw);
            out.writeByte(VERSION);
            seal(key, item.project, item.id, 'h', header.toByteArray(), out);
            seal(key, item.project, item.id, 'b', plain, out);
            out.flush();
            file.finishWrite(raw); raw = null;
            if (!text(item).equals(text)) throw unavailable();
            return item;
        } catch (Exception rejected) {
            if (raw != null) file.failWrite(raw);
            throw unavailable();
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    void remove(Item item) throws IOException {
        synchronized (LOCK) {
            file(item.project, item.id).delete();
            if (ids(item.project).contains(item.id)) throw unavailable();
        }
    }

    /** Only files that fail to open. Everything readable is left alone. */
    void removeUnreadable(long project) throws IOException {
        synchronized (LOCK) {
            // A key that is gone makes these files useless. One that is only out of reach must not cost the person anything.
            try { key(false); } catch (IOException gone) { /* Removed below. */ } catch (Exception outOfReach) { throw unavailable(); }
            java.util.Set<String> readable = new java.util.HashSet<>();
            for (Item item : list(project).items) readable.add(item.id);
            for (String id : ids(project)) if (!readable.contains(id)) file(project, id).delete();
        }
    }

    void removeAll(long project) throws IOException {
        synchronized (LOCK) {
            for (String id : ids(project)) file(project, id).delete();
            if (!ids(project).isEmpty()) throw unavailable();
        }
    }
}
