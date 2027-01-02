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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Saved chats, one encrypted file each, in app-private no-backup storage. The title and the
 * messages are sealed separately so listing never decrypts messages. Completed text only.
 * A chat in a project also seals that project's local ID beside its title, and a pinned chat its pin.
 */
final class ChatLibrary {
    static final int MAX_CHATS = 200;
    static final int MAX_TITLE_BYTES = 256;
    private static final int TITLE_CODE_POINTS = 60;
    private static final String ALIAS = "gcai.connected.chats.v1";
    // Fixed so an interrupted import of the older single saved chat cannot create duplicates.
    static final String IMPORTED = "00000000000000000000000000000000";
    private static final Pattern FILE = Pattern.compile("([0-9a-f]{32})\\.bin(\\.bak)?");
    private static final int VERSION = 1, IV = 12, TAG = 16;
    private static final int MAX_HEADER = 8 + 2 + MAX_TITLE_BYTES + 8 + 1 + TAG;
    private static final int MAX_FILE = 1 + 4 + IV + MAX_HEADER + IV + OpenRouterArchiveCodec.MAX_BYTES + TAG;
    private static final Object LOCK = new Object();
    private static final int PINNED = 1, ARCHIVED = 2;

    static final class Summary {
        final String id, title;
        final long updatedAt;
        // This phone's number for the project this chat follows, or 0. Backups use the project's lasting ID instead.
        final long project;
        Summary(String id, String title, long updatedAt) { this(id, title, updatedAt, 0); }
        final boolean pinned;
        /** Out of the way, and still here. Search finds it, and a new message brings it back. */
        final boolean archived;
        Summary(String id, String title, long updatedAt, long project) { this(id, title, updatedAt, project, false); }
        Summary(String id, String title, long updatedAt, long project, boolean pinned) { this(id, title, updatedAt, project, pinned, false); }
        Summary(String id, String title, long updatedAt, long project, boolean pinned, boolean archived) {
            this.id = id; this.title = title; this.updatedAt = updatedAt; this.project = project; this.pinned = pinned && !archived; this.archived = archived;
        }
    }
    static final class Listing {
        final List<Summary> chats;
        final int unreadable;
        private Listing(List<Summary> chats, int unreadable) { this.chats = chats; this.unreadable = unreadable; }
    }
    static final class FullException extends IOException {
        private static final long serialVersionUID = 1L;
        FullException() { super("Chat library is full"); }
    }
    private static final class Sealed {
        final byte[] headerIv, header, bodyIv, body;
        Sealed(byte[] headerIv, byte[] header, byte[] bodyIv, byte[] body) {
            this.headerIv = headerIv; this.header = header; this.bodyIv = bodyIv; this.body = body;
        }
    }

    private final File directory;
    /** Each account has a key of its own. */
    private final String alias;

    ChatLibrary(Context context) { directory = new File(context.getNoBackupFilesDir(), ALIAS); alias = AccountSpace.alias(context, ALIAS); }

    static String newId() {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        StringBuilder id = new StringBuilder(32);
        for (byte b : random) id.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return id.toString();
    }

    /** A one-line title from the first message. It stays on the device, inside the encrypted header. */
    static String title(String text) {
        StringBuilder line = new StringBuilder();
        boolean gap = false;
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) { gap = line.length() > 0; continue; }
            if (count + (gap ? 1 : 0) >= TITLE_CODE_POINTS) return line.append('\u2026').toString();
            if (gap) { line.append(' '); count++; gap = false; }
            line.appendCodePoint(c);
            count++;
        }
        return line.length() == 0 ? "Chat" : line.toString();
    }

    private static String checkedTitle(String value) {
        String title = WorkspaceRules.text(value, MAX_TITLE_BYTES, true).trim();
        if (title.indexOf('\n') >= 0 || title.indexOf('\t') >= 0)
            throw new IllegalArgumentException("Use a single-line title");
        return title;
    }

    private static IOException unavailable() { return new IOException("Saved chat unavailable"); }

    private AtomicFile file(String id) {
        if (id == null || !id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid chat");
        return new AtomicFile(new File(directory, id + ".bin"));
    }

    private TreeSet<String> ids() throws IOException {
        TreeSet<String> ids = new TreeSet<>();
        if (!directory.exists()) return ids;
        String[] names = directory.list();
        if (names == null) throw unavailable();
        for (String name : names) {
            Matcher m = FILE.matcher(name);
            if (m.matches()) ids.add(m.group(1));
        }
        return ids;
    }

    private static KeyStore keys() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); return ks;
    }

    private SecretKey key(boolean create) throws Exception {
        SecretKey key = (SecretKey) keys().getKey(alias, null);
        if (key != null) return key;
        if (!create) throw unavailable();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    // Binds each part to its own chat and role, so parts cannot be swapped between files.
    private static byte[] aad(String id, char part) {
        return (ALIAS + "|" + id + "|" + part).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] open(SecretKey key, String id, char part, byte[] iv, byte[] sealed) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(id, part));
        return cipher.doFinal(sealed);
    }

    private Sealed read(String id, boolean body) throws IOException {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(openRead(id)))) {
            if (in.readUnsignedByte() != VERSION) throw unavailable();
            int size = in.readInt();
            if (size <= TAG || size > MAX_HEADER) throw unavailable();
            byte[] headerIv = new byte[IV], header = new byte[size];
            in.readFully(headerIv); in.readFully(header);
            if (!body) return new Sealed(headerIv, header, null, null);
            byte[] bodyIv = new byte[IV];
            in.readFully(bodyIv);
            ByteArrayOutputStream rest = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) >= 0; ) {
                if (rest.size() + n > MAX_FILE) throw unavailable();
                rest.write(buffer, 0, n);
            }
            if (rest.size() <= TAG) throw unavailable();
            return new Sealed(headerIv, header, bodyIv, rest.toByteArray());
        }
    }

    private FileInputStream openRead(String id) throws IOException { return file(id).openRead(); }

    private static Summary summary(SecretKey key, String id, Sealed sealed) throws Exception {
        byte[] plain = open(key, id, 'h', sealed.headerIv, sealed.header);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            long updatedAt = in.readLong();
            byte[] title = new byte[in.readUnsignedShort()];
            in.readFully(title);
            long project = in.available() == 0 ? 0 : in.readLong();
            int pin = in.available() == 0 ? 0 : in.readUnsignedByte();
            if (project < 0 || pin > 2 || in.read() != -1) throw unavailable();
            return new Summary(id, checkedTitle(new String(title, StandardCharsets.UTF_8)), updatedAt, project, pin == PINNED, pin == ARCHIVED);
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    private static OpenRouterHistory history(SecretKey key, String id, Sealed sealed) throws Exception {
        byte[] plain = open(key, id, 'b', sealed.bodyIv, sealed.body);
        try { return OpenRouterArchiveCodec.decode(plain); }
        finally { Arrays.fill(plain, (byte) 0); }
    }

    /** Newest first. A damaged chat is counted, left in place, and never hides the others. */
    Listing list() throws IOException {
        synchronized (LOCK) {
            TreeSet<String> ids = ids();
            List<Summary> chats = new ArrayList<>();
            int unreadable = 0;
            if (ids.isEmpty()) return new Listing(chats, 0);
            SecretKey key;
            try { key = key(false); } catch (Exception missing) { return new Listing(chats, ids.size()); }
            for (String id : ids) {
                try { chats.add(summary(key, id, read(id, false))); }
                catch (Exception damaged) { unreadable++; }
            }
            chats.sort((a, b) -> a.updatedAt != b.updatedAt
                    ? Long.compare(b.updatedAt, a.updatedAt) : a.id.compareTo(b.id));
            return new Listing(chats, unreadable);
        }
    }

    OpenRouterHistory load(String id) throws IOException {
        file(id); // Refuse an invalid ID before any file access.
        synchronized (LOCK) {
            try {
                Sealed sealed = read(id, true);
                SecretKey key = key(false);
                summary(key, id, sealed);
                return history(key, id, sealed);
            } catch (Exception rejected) { throw unavailable(); }
        }
    }

    /** Creates or replaces one chat atomically, then reads it back. Never evicts another chat. */
    Summary save(String id, String title, long updatedAt, OpenRouterHistory history) throws IOException {
        return save(id, title, updatedAt, 0, history);
    }

    Summary save(String id, String title, long updatedAt, long project, OpenRouterHistory history) throws IOException {
        return save(id, title, updatedAt, project, false, history);
    }

    Summary save(String id, String title, long updatedAt, long project, boolean pinned, OpenRouterHistory history) throws IOException {
        return save(id, title, updatedAt, project, pinned, false, history);
    }

    private Summary save(String id, String title, long updatedAt, long project, boolean pinned, boolean archived, OpenRouterHistory history) throws IOException {
        if (project < 0) throw new IllegalArgumentException("Invalid project");
        String checked = checkedTitle(title);
        synchronized (LOCK) {
            TreeSet<String> ids = ids();
            if (!ids.contains(id) && ids.size() >= MAX_CHATS) throw new FullException();
            byte[] plain = OpenRouterArchiveCodec.encode(history);
            AtomicFile file = file(id);
            FileOutputStream out = null;
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw unavailable();
                SecretKey key = key(true);
                ByteArrayOutputStream header = new ByteArrayOutputStream();
                byte[] name = checked.getBytes(StandardCharsets.UTF_8);
                try (DataOutputStream data = new DataOutputStream(header)) {
                    data.writeLong(updatedAt); data.writeShort(name.length); data.write(name);
                    if (project > 0 || pinned || archived) data.writeLong(project);
                    if (pinned || archived) data.writeByte(archived ? ARCHIVED : PINNED);
                }
                out = file.startWrite();
                DataOutputStream data = new DataOutputStream(out);
                data.writeByte(VERSION);
                Cipher sealer = sealer(key, id, 'h');
                byte[] sealed = sealer.doFinal(header.toByteArray());
                data.writeInt(sealed.length); data.write(sealer.getIV()); data.write(sealed);
                sealer = sealer(key, id, 'b');
                sealed = sealer.doFinal(plain);
                data.write(sealer.getIV()); data.write(sealed);
                data.flush();
                file.finishWrite(out); out = null;
                Sealed written = read(id, true);
                byte[] readback = OpenRouterArchiveCodec.encode(history(key, id, written));
                try { if (!Arrays.equals(readback, plain)) throw unavailable(); }
                finally { Arrays.fill(readback, (byte) 0); }
                return summary(key, id, written);
            } catch (Exception rejected) {
                if (out != null) file.failWrite(out);
                throw unavailable();
            } finally { Arrays.fill(plain, (byte) 0); }
        }
    }

    /** A chat after it was saved, with everything it holds now. */
    static final class Kept {
        final Summary chat; final OpenRouterHistory history;
        Kept(Summary chat, OpenRouterHistory history) { this.chat = chat; this.history = history; }
    }

    static boolean same(OpenRouterHistory one, OpenRouterHistory two) throws IOException {
        if (one.exchanges().size() != two.exchanges().size()) return false;
        return one.exchanges().isEmpty() || Arrays.equals(OpenRouterArchiveCodec.encode(one), OpenRouterArchiveCodec.encode(two));
    }

    /**
     * Saves a chat that was read or saved as [before]. When it changed in the meantime, such as by an answer from another
     * device, both are kept, and so are the name, project and pin it has now. With null it is new, or whatever is there is replaced.
     */
    Kept keep(String id, String title, long updatedAt, long project, boolean pinned, OpenRouterHistory before, OpenRouterHistory mine) throws IOException {
        file(id);
        synchronized (LOCK) {
            if (before == null || !ids().contains(id)) return new Kept(save(id, title, updatedAt, project, pinned, mine), mine);
            Kept now = open(id);
            OpenRouterHistory all = same(now.history, before) ? mine : AccountThings.merged(id, before, now.history, mine);
            if (all == null || all.exchanges().isEmpty()) throw new IOException("Too much for one chat");
            return new Kept(save(id, now.chat.title, Math.max(updatedAt, now.chat.updatedAt), now.chat.project, now.chat.pinned, all), all);
        }
    }

    /** A chat and its messages as they are at one moment. */
    Kept open(String id) throws IOException {
        file(id);
        synchronized (LOCK) {
            try { Sealed sealed = read(id, true); SecretKey key = key(false); return new Kept(summary(key, id, sealed), history(key, id, sealed)); }
            catch (Exception rejected) { throw unavailable(); }
        }
    }

    interface Change {
        /** Gets null when the chat is not here, and gives null when it should not be. Giving back what it got changes nothing. */
        Kept next(Kept now) throws IOException;
    }

    /** Reads and saves a chat while nobody else can. */
    Kept change(String id, Change change) throws IOException {
        file(id);
        synchronized (LOCK) {
            Kept now = ids().contains(id) ? open(id) : null, next = change.next(now);
            if (next == now) return now;
            if (next == null) { remove(id); return null; }
            return new Kept(save(id, next.chat.title, next.chat.updatedAt, next.chat.project, next.chat.pinned, next.chat.archived, next.history), next.history);
        }
    }

    /** Changes whenever the chat is written, so that a chat that is still the same need not be opened again. */
    String stamp(String id) { File at = file(id).getBaseFile(); return at.lastModified() + "/" + at.length(); }

    private static Cipher sealer(SecretKey key, String id, char part) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        if (cipher.getIV().length != IV) throw unavailable();
        cipher.updateAAD(aad(id, part));
        return cipher;
    }

    Summary rename(String id, String title) throws IOException {
        checkedTitle(title);
        return change(id, title, null, null, null);
    }

    /** Moves a chat into a project, or out of every project with 0. Its messages and date stay the same. */
    Summary move(String id, long project) throws IOException { return change(id, null, project, null, null); }

    Summary pin(String id, boolean pinned) throws IOException { return change(id, null, null, pinned, pinned ? Boolean.FALSE : null); }

    /** Takes a chat out of the lists, or brings it back. An archived chat is not pinned. */
    Summary archive(String id, boolean archived) throws IOException { return change(id, null, null, archived ? Boolean.FALSE : null, archived); }

    private Summary change(String id, String title, Long project, Boolean pinned, Boolean archived) throws IOException {
        file(id);
        synchronized (LOCK) {
            Summary current;
            OpenRouterHistory history;
            try {
                Sealed sealed = read(id, true);
                SecretKey key = key(false);
                current = summary(key, id, sealed);
                history = history(key, id, sealed);
            } catch (Exception rejected) { throw unavailable(); }
            return save(id, title == null ? current.title : title, current.updatedAt,
                    project == null ? current.project : project, pinned == null ? current.pinned : pinned, archived == null ? current.archived : archived, history);
        }
    }

    // Beside the chat under the same key, so it is as well protected and goes when the chat goes. Listing chats never sees it.
    private AtomicFile enteredFile(String id) { file(id); return new AtomicFile(new File(directory, id + ".tools")); }

    /** What was entered in the tools of a chat. Nothing when it cannot be read, because the chat itself is not affected. */
    Map<String, List<String>> entered(String id) {
        AtomicFile file = enteredFile(id);
        synchronized (LOCK) {
            byte[] plain = null;
            try {
                if (!file.getBaseFile().exists() || file.getBaseFile().length() > ToolInput.MAX_BYTES + 1 + IV + TAG) return Collections.emptyMap();
                byte[] all = file.readFully();
                if (all.length <= 1 + IV + TAG || all[0] != VERSION) return Collections.emptyMap();
                plain = open(key(false), id, 't', Arrays.copyOfRange(all, 1, 1 + IV), Arrays.copyOfRange(all, 1 + IV, all.length));
                return ToolInput.read(plain);
            } catch (Exception damaged) { return Collections.emptyMap(); }
            finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
        }
    }

    /** Keeps what was entered in the tools of a saved chat. False when that chat is not here, such as after it was deleted. */
    boolean enter(String id, Map<String, List<String>> entered) throws IOException {
        AtomicFile file = enteredFile(id);
        synchronized (LOCK) {
            if (!ids().contains(id)) return false;
            byte[] plain = ToolInput.write(entered);
            if (plain.length == 0) { file.delete(); if (file.getBaseFile().exists()) throw unavailable(); return true; }
            FileOutputStream out = null;
            try {
                Cipher sealer = sealer(key(false), id, 't');
                byte[] sealed = sealer.doFinal(plain);
                out = file.startWrite();
                out.write(VERSION); out.write(sealer.getIV()); out.write(sealed);
                file.finishWrite(out); out = null;
                return true;
            } catch (Exception rejected) {
                if (out != null) file.failWrite(out);
                throw unavailable();
            } finally { Arrays.fill(plain, (byte) 0); }
        }
    }

    /** Removing the last chat also removes the storage key. Not a forensic erasure guarantee. */
    void remove(String id) throws IOException {
        synchronized (LOCK) {
            // First, so that an interruption never leaves it behind without its chat.
            AtomicFile entered = enteredFile(id);
            entered.delete();
            if (entered.getBaseFile().exists()) throw unavailable();
            file(id).delete();
            TreeSet<String> left = ids();
            if (left.contains(id)) throw unavailable();
            if (left.isEmpty()) {
                try { keys().deleteEntry(alias); } catch (Exception ignored) { throw unavailable(); }
            }
        }
    }

    enum Restored { ADDED, UPDATED, SAME, KEPT }

    Restored restore(Summary chat, OpenRouterHistory history) throws IOException { return restore(chat, history, false); }

    /**
     * Never loses text on this phone: an existing chat changes only when the backup purely continues it. A chat
     * already here keeps its project and pin. With rejoin, one that is in no project returns to the one it left.
     */
    Restored restore(Summary chat, OpenRouterHistory history, boolean rejoin) throws IOException {
        file(chat.id);
        synchronized (LOCK) {
            if (!ids().contains(chat.id)) {
                save(chat.id, chat.title, chat.updatedAt, chat.project, chat.pinned, history);
                return Restored.ADDED;
            }
            Summary current;
            OpenRouterHistory present;
            try {
                Sealed sealed = read(chat.id, true);
                SecretKey key = key(false);
                current = summary(key, chat.id, sealed);
                present = history(key, chat.id, sealed);
            } catch (Exception unreadable) { return Restored.KEPT; }
            boolean longer = ChatBackup.continues(history, present), shorter = ChatBackup.continues(present, history);
            if (!longer && !shorter) return Restored.KEPT;
            long project = rejoin && current.project == 0 ? chat.project : current.project;
            if (shorter && project == current.project) return Restored.SAME;
            save(chat.id, current.title, shorter ? current.updatedAt : Math.max(chat.updatedAt, current.updatedAt),
                    project, current.pinned, current.archived, shorter ? present : history);
            return Restored.UPDATED;
        }
    }

    /** Moves the earlier single saved chat in, removing the original only after a verified copy. */
    void importSingle(OpenRouterArchiveStore old, long now) throws IOException {
        synchronized (LOCK) {
            String revision = old.revision();
            if (revision == null) return;
            if (!ids().contains(IMPORTED)) {
                OpenRouterHistory history = old.load(revision);
                save(IMPORTED, title(history.exchanges().get(0).prompt), now, history);
            }
            old.remove(revision);
        }
    }
}
