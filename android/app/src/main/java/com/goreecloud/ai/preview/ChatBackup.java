package com.goreecloud.ai.preview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A portable backup of chats and projects sealed by a passphrase, using only platform PBKDF2-HMAC-SHA256
 * and AES-256-GCM. Every record is bound to the file header, the total count and its own position, so records
 * cannot be dropped, reordered or mixed between files. The OpenRouter key is never part of a backup.
 * Version 1 files hold chats only, version 2 adds projects and prompts, version 3 what was given in chats, version 4 documents, version 5 sounds and videos, version 6 what projects remember and scheduled tasks. All still open. Projects carry a lasting ID, never this phone's own number.
 */
final class ChatBackup {
    static final int MIN_PASSPHRASE = 12, MAX_PASSPHRASE = 256;
    static final int ITERATIONS = 600_000;
    private static final int MIN_ITERATIONS = 100_000, MAX_ITERATIONS = 2_000_000;
    private static final byte[] CHATS_ONLY = "GCAICHT1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WORDS = "GCAICHT2".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GAVE = "GCAICHT3".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WROTE = "GCAICHT4".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HEARD = "GCAICHT5".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MAGIC = "GCAICHT6".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT = 16, IV = 12, TAG = 16, HEADER = 8 + 4 + SALT + 4;
    private static final byte ROOM = 1, PAPER = 2, CHAT = 3, PROMPT = 4, GIVEN = 5, DOCUMENT = 6, FACT = 7, RULES = 8, TASK = 9;
    private static final int MAX_DRAFT = 32_768;
    private static final int MAX_CHAT = 32 + 8 + 2 + ChatLibrary.MAX_TITLE_BYTES + OpenRouterArchiveCodec.MAX_BYTES + TAG;
    private static final int MAX_RECORD = 65_536 + TAG + Math.max(MAX_CHAT, Math.max(Math.max(FileText.MAX_TEXT, Attachment.MAX_BYTES), WorkspaceRules.MAX_DRAFTS * (4 + MAX_DRAFT)));
    /** The most attachments one backup holds. */
    static final int MAX_GIVEN = 4_096;
    static final int MAX_RECORDS = PromptStore.MAX + DocStore.MAX + TaskStore.MAX + ProjectMemory.MOST + WorkspaceRules.MAX_PROJECTS * (ProjectMemory.MOST + 1) + ChatLibrary.MAX_CHATS + WorkspaceRules.MAX_PROJECTS * (1 + ProjectFiles.MAX_FILES) + MAX_GIVEN;
    /** Room for every chat at its largest and two gigabytes of projects, files and pictures. */
    static final long MAX_FILE = HEADER + (long) ChatLibrary.MAX_CHATS * (4 + IV + MAX_CHAT + 64) + 2_048L * 1024 * 1024;

    /** A project as it travels between phones. Checked by the same rules as one typed in. */
    static final class Room {
        final String uid, name, description, instructions, model, glyph, color, theme;
        final List<String> drafts;
        Room(String uid, String name, String description, String instructions, String model, String glyph, String color,
             String theme, List<String> drafts) {
            this.uid = id(uid); this.name = WorkspaceRules.name(name);
            this.description = WorkspaceRules.text(description, 2_048, false);
            this.instructions = WorkspaceRules.text(instructions, 16_384, false);
            this.model = WorkspaceRules.text(model, 128, false);
            // An icon added by a newer version must not make the whole backup useless.
            this.glyph = ProjectIconNames.ALL.contains(glyph) ? glyph : "folder";
            this.color = WorkspaceRules.color(color); this.theme = WorkspaceRules.theme(theme);
            if (drafts.size() > WorkspaceRules.MAX_DRAFTS) throw new IllegalArgumentException("Too many drafts");
            for (String draft : drafts) WorkspaceRules.text(draft, MAX_DRAFT, true);
            this.drafts = Collections.unmodifiableList(new ArrayList<>(drafts));
        }
    }
    /** The words of one project file. */
    static final class Paper {
        final String id, room, name, kind, text;
        final boolean on;
        Paper(String id, String room, String name, String kind, boolean on, String text) {
            this.id = id(id); this.room = id(room); this.name = ProjectFiles.name(name); this.kind = ProjectFiles.kind(kind);
            this.on = on; this.text = WorkspaceRules.text(text, FileText.MAX_TEXT, true);
        }
    }

    /** One thing to save. Its words are read only when its turn comes, so a large backup never sits in memory. */
    interface Entry { byte[] plain() throws IOException; }
    interface Loader { OpenRouterHistory load(String id) throws IOException; }
    interface Contents { byte[] get(String chat, Attachment what) throws IOException; }
    interface Words { String text(ProjectFiles.Item item) throws IOException; }
    interface Sink {
        default void room(Room room) throws IOException {}
        default void paper(Paper paper) throws IOException {}
        default void prompt(PromptStore.Prompt prompt) throws IOException {}
        default void document(DocStore.Saved document) throws IOException {}
        /** The room is empty for a fact that every chat may know. The project in the fact itself means nothing here. */
        default void fact(ProjectMemory.Fact fact, String room) throws IOException {}
        default void rules(String room, ProjectMemory.Rules rules) throws IOException {}
        /** Names its project by the lasting ID. Whether it was turned on is not told. */
        default void task(String id, AccountThings.Job job) throws IOException {}
        /** Always follows its chat. */
        default void given(String chat, Attachment what, byte[] content) throws IOException {}
        /** The room is empty when the chat belongs to no project. It was always handed over earlier. */
        void chat(ChatLibrary.Summary chat, String room, OpenRouterHistory history) throws IOException;
    }

    /** The first record did not open: a wrong passphrase, or a damaged file. They look the same by design. */
    static final class PassphraseException extends IOException {
        private static final long serialVersionUID = 1L;
        PassphraseException() { super("Wrong passphrase or damaged backup"); }
    }

    private ChatBackup() {}

    static boolean acceptable(CharSequence passphrase) {
        return passphrase.length() >= MIN_PASSPHRASE && passphrase.length() <= MAX_PASSPHRASE
                && passphrase.toString().trim().length() >= MIN_PASSPHRASE;
    }

    static Entry room(Room room) {
        return () -> bytes(out -> {
            out.writeByte(ROOM);
            for (String part : new String[]{room.uid, room.name, room.description, room.instructions, room.model, room.glyph, room.color, room.theme})
                put(out, part);
            out.writeInt(room.drafts.size());
            for (String draft : room.drafts) put(out, draft);
        });
    }

    static Entry paper(ProjectFiles.Item item, String room, Words words) {
        return () -> {
            Paper paper = new Paper(item.id, room, item.name, item.kind, item.on, words.text(item));
            return bytes(out -> {
                out.writeByte(PAPER);
                put(out, paper.id); put(out, paper.room); put(out, paper.name); put(out, paper.kind);
                out.writeBoolean(paper.on); put(out, paper.text);
            });
        };
    }

    static Entry prompt(PromptStore.Prompt prompt) {
        return () -> bytes(out -> {
            out.writeByte(PROMPT);
            put(out, prompt.uid); put(out, prompt.title); put(out, prompt.words); put(out, prompt.shelf); out.writeBoolean(prompt.pinned);
        });
    }

    static Entry document(DocStore.Saved one) {
        return () -> bytes(out -> {
            out.writeByte(DOCUMENT);
            put(out, one.id); put(out, one.title); out.writeLong(one.updatedAt); put(out, one.body);
        });
    }

    /** [room] is empty for a fact that every chat may know. */
    static Entry fact(ProjectMemory.Fact one, String room) {
        return () -> bytes(out -> { out.writeByte(FACT); put(out, one.id); put(out, room.isEmpty() ? room : id(room)); put(out, one.words); out.writeLong(one.at); });
    }
    static Entry rules(String room, ProjectMemory.Rules rules) { return () -> bytes(out -> { out.writeByte(RULES); put(out, id(room)); put(out, rules.write()); }); }
    static Entry task(String id, AccountThings.Job job) { return () -> bytes(out -> { out.writeByte(TASK); put(out, id(id)); put(out, Json.write(job.value())); }); }

    static Entry given(String chat, Attachment what, Contents contents) {
        return () -> {
            byte[] content = contents.get(chat, what);
            try {
                return bytes(out -> {
                    out.writeByte(GIVEN);
                    put(out, id(chat)); put(out, what.id); put(out, what.name); put(out, what.kind);
                    out.writeInt(what.width); out.writeInt(what.height); out.writeInt(content.length); out.write(content);
                });
            } finally { Arrays.fill(content, (byte) 0); }
        };
    }

    static Entry chat(ChatLibrary.Summary chat, String room, Loader loader) {
        return () -> {
            byte[] body = OpenRouterArchiveCodec.encode(loader.load(chat.id));
            try {
                return bytes(out -> {
                    out.writeByte(CHAT);
                    put(out, id(chat.id)); put(out, room.isEmpty() ? room : id(room)); put(out, chat.title);
                    out.writeLong(chat.updatedAt); out.writeBoolean(chat.pinned); out.write(body);
                });
            } finally { Arrays.fill(body, (byte) 0); }
        };
    }

    /** Projects come first, so everything that belongs to one follows it. */
    static void write(OutputStream target, char[] passphrase, List<Entry> entries) throws IOException {
        if (entries.isEmpty() || entries.size() > MAX_RECORDS) throw new IOException("Nothing to back up");
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[SALT];
        random.nextBytes(salt);
        byte[] header = ByteBuffer.allocate(HEADER).put(MAGIC).putInt(ITERATIONS).put(salt).putInt(entries.size()).array();
        long total = HEADER;
        try {
            SecretKey key = key(passphrase, salt, ITERATIONS);
            DataOutputStream out = new DataOutputStream(target);
            out.write(header);
            for (int i = 0; i < entries.size(); i++) {
                byte[] plain = entries.get(i).plain(), iv = new byte[IV];
                total += 4 + IV + plain.length + TAG;
                if (plain.length + TAG > MAX_RECORD || total > MAX_FILE) throw new IOException("Too large to back up");
                random.nextBytes(iv);
                try {
                    byte[] sealed = cipher(Cipher.ENCRYPT_MODE, key, iv, header, i).doFinal(plain);
                    out.writeInt(sealed.length); out.write(iv); out.write(sealed);
                } finally { Arrays.fill(plain, (byte) 0); }
            }
            out.flush();
        } catch (GeneralSecurityException unavailable) { throw new IOException("Encryption unavailable"); }
    }

    /** Authenticates each record before handing it over. Returns the number read; a short file fails. */
    static int read(InputStream source, char[] passphrase, Sink sink) throws IOException {
        DataInputStream in = new DataInputStream(source);
        byte[] header = new byte[HEADER];
        try { in.readFully(header); } catch (EOFException tooShort) { throw new IOException("Not a backup"); }
        ByteBuffer fields = ByteBuffer.wrap(header);
        byte[] magic = new byte[MAGIC.length], salt = new byte[SALT];
        fields.get(magic);
        int iterations = fields.getInt();
        fields.get(salt);
        int count = fields.getInt();
        boolean chatsOnly = Arrays.equals(magic, CHATS_ONLY);
        if (!(chatsOnly || Arrays.equals(magic, WORDS) || Arrays.equals(magic, GAVE) || Arrays.equals(magic, WROTE) || Arrays.equals(magic, HEARD) || Arrays.equals(magic, MAGIC)) || iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS
                || count < 1 || count > (chatsOnly ? ChatLibrary.MAX_CHATS : MAX_RECORDS)) throw new IOException("Not a backup");
        try {
            SecretKey key = key(passphrase, salt, iterations);
            Set<String> rooms = new HashSet<>(), chats = new HashSet<>();
            for (int i = 0; i < count; i++) {
                int size = in.readInt();
                if (size <= TAG || size > (chatsOnly ? MAX_CHAT : MAX_RECORD)) throw new IOException("Damaged backup");
                byte[] iv = new byte[IV], sealed = new byte[size], plain;
                in.readFully(iv); in.readFully(sealed);
                try { plain = cipher(Cipher.DECRYPT_MODE, key, iv, header, i).doFinal(sealed); }
                catch (AEADBadTagException refused) {
                    if (i == 0) throw new PassphraseException();
                    throw new IOException("Damaged backup");
                }
                try { if (chatsOnly) deliverChat(plain, sink); else deliver(plain, rooms, chats, sink); } finally { Arrays.fill(plain, (byte) 0); }
            }
            if (in.read() != -1) throw new IOException("Damaged backup");
            return count;
        } catch (GeneralSecurityException unavailable) { throw new IOException("Decryption unavailable"); }
    }

    static boolean looksLikeBackup(byte[] start) {
        if (start.length < MAGIC.length) return false;
        byte[] magic = Arrays.copyOf(start, MAGIC.length);
        return Arrays.equals(magic, MAGIC) || Arrays.equals(magic, HEARD) || Arrays.equals(magic, WROTE) || Arrays.equals(magic, GAVE) || Arrays.equals(magic, WORDS) || Arrays.equals(magic, CHATS_ONLY);
    }

    /** True when the longer chat only adds to the shorter one, so replacing it loses nothing. */
    static boolean continues(OpenRouterHistory longer, OpenRouterHistory shorter) {
        int size = shorter.exchanges().size();
        if (longer.exchanges().size() < size) return false;
        for (int i = 0; i < size; i++) {
            OpenRouterHistory.Exchange a = longer.exchanges().get(i), b = shorter.exchanges().get(i);
            if (!a.prompt.equals(b.prompt) || !a.reply.equals(b.reply)) return false;
        }
        return true;
    }

    /** One chat as readable Markdown. Not encrypted; the person chooses where it goes. */
    static String text(String title, OpenRouterHistory history) {
        StringBuilder text = new StringBuilder("# ").append(title).append('\n');
        for (OpenRouterHistory.Exchange exchange : history.exchanges()) {
            String model = exchange.run == null || exchange.run.model.isEmpty() ? "GoreeCloud AI" : exchange.run.model;
            text.append("\n**You**\n\n");
            for (Attachment one : exchange.given) text.append(one.isPicture() ? "Picture: " : one.isSound() ? "Sound: " : one.isVideo() ? "Video: " : "File: ").append(one.name).append("\n\n");
            text.append(exchange.prompt).append("\n\n**").append(model).append("**\n\n");
            for (ToolUse one : exchange.used) text.append("- ").append(one.tool).append(", ").append(one.server).append(" (").append(one.outcome.said).append(")\n");
            if (!exchange.used.isEmpty()) text.append('\n');
            for (Attachment one : exchange.drawn) text.append("Picture: ").append(one.name).append("\n\n");
            text.append(exchange.reply).append('\n');
        }
        return text.toString();
    }

    static String fileName(String title, String extension) {
        String name = title.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (name.length() > 48) name = name.substring(0, name.offsetByCodePoints(0, name.codePointCount(0, 48))).trim();
        return (name.isEmpty() ? "Chat" : name) + extension;
    }

    private interface Filler { void fill(DataOutputStream out) throws IOException; }

    private static byte[] bytes(Filler filler) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) { filler.fill(out); }
        catch (IllegalArgumentException invalid) { throw new IOException("Cannot be backed up"); }
        return bytes.toByteArray();
    }

    private static String id(String value) {
        if (value == null || !value.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid ID");
        return value;
    }

    private static void put(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }

    private static String take(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > in.available()) throw new IOException("Damaged backup");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        try { return new String(bytes, StandardCharsets.UTF_8); } finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static void deliver(byte[] plain, Set<String> rooms, Set<String> chats, Sink sink) throws IOException {
        Room room = null; Paper paper = null; PromptStore.Prompt prompt = null; ChatLibrary.Summary chat = null; String inside = ""; OpenRouterHistory history = null;
        Attachment given = null; byte[] content = null; DocStore.Saved document = null;
        ProjectMemory.Fact fact = null; ProjectMemory.Rules rules = null; String taskId = null; AccountThings.Job task = null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            byte what = in.readByte();
            if (what == ROOM) {
                String[] part = new String[8];
                for (int i = 0; i < part.length; i++) part[i] = take(in);
                int count = in.readInt();
                if (count < 0 || count > WorkspaceRules.MAX_DRAFTS) throw new IOException("Damaged backup");
                List<String> drafts = new ArrayList<>();
                for (int i = 0; i < count; i++) drafts.add(take(in));
                room = new Room(part[0], part[1], part[2], part[3], part[4], part[5], part[6], part[7], drafts);
                if (!rooms.add(room.uid)) throw new IOException("Damaged backup");
            } else if (what == PAPER) {
                String id = take(in), owner = take(in), name = take(in), kind = take(in);
                boolean on = in.readBoolean();
                paper = new Paper(id, owner, name, kind, on, take(in));
                if (!rooms.contains(owner)) throw new IOException("Damaged backup");
            } else if (what == PROMPT) {
                String uid = take(in), title = take(in), words = take(in), shelf = take(in);
                prompt = new PromptStore.Prompt(uid, title, words, shelf, in.readBoolean());
            } else if (what == DOCUMENT) {
                String id = take(in), title = take(in);
                long updatedAt = in.readLong();
                document = new DocStore.Saved(id, title, take(in), updatedAt);
            } else if (what == FACT) {
                String id = take(in);
                inside = take(in);
                String words = take(in);
                fact = new ProjectMemory.Fact(id, ProjectMemory.SHARED, words, in.readLong());
                if (!inside.isEmpty() && !rooms.contains(inside)) throw new IOException("Damaged backup");
            } else if (what == RULES) {
                inside = take(in);
                rules = ProjectMemory.Rules.read(take(in));
                if (!rooms.contains(inside)) throw new IOException("Damaged backup");
            } else if (what == TASK) {
                taskId = take(in);
                try { task = AccountThings.task(taskId, Json.object(take(in))); } catch (AccountSync.Odd strange) { throw new IOException("Damaged backup"); }
                if (!task.project.isEmpty() && !rooms.contains(task.project)) throw new IOException("Damaged backup");
            } else if (what == CHAT) {
                String id = id(take(in));
                inside = take(in);
                String title = take(in);
                long updatedAt = in.readLong();
                boolean pinned = in.readBoolean();
                if (!inside.isEmpty() && !rooms.contains(inside)) throw new IOException("Damaged backup");
                if (title.getBytes(StandardCharsets.UTF_8).length > ChatLibrary.MAX_TITLE_BYTES) throw new IOException("Damaged backup");
                chat = new ChatLibrary.Summary(id, title, updatedAt, 0, pinned);
                byte[] body = new byte[in.available()];
                in.readFully(body);
                try { history = OpenRouterArchiveCodec.decode(body); } finally { Arrays.fill(body, (byte) 0); }
                chats.add(id);
            } else if (what == GIVEN) {
                inside = id(take(in));
                String id = take(in), name = take(in), kind = take(in);
                int width = in.readInt(), height = in.readInt(), size = in.readInt();
                if (!chats.contains(inside) || size < 1 || size != in.available()) throw new IOException("Damaged backup");
                given = new Attachment(id, name, kind, size, width, height);
                content = new byte[size];
                in.readFully(content);
                if (!given.fits(content)) throw new IOException("Damaged backup");
            } else throw new IOException("Damaged backup");
            if (in.read() != -1) throw new IOException("Damaged backup");
        } catch (IllegalArgumentException invalid) { throw new IOException("Damaged backup"); }
        if (room != null) sink.room(room);
        else if (paper != null) sink.paper(paper);
        else if (prompt != null) sink.prompt(prompt);
        else if (document != null) sink.document(document);
        else if (fact != null) sink.fact(fact, inside);
        else if (rules != null) sink.rules(inside, rules);
        else if (task != null) sink.task(taskId, task);
        else if (given != null) sink.given(inside, given, content);
        else sink.chat(chat, inside, history);
    }

    /** A record from a version 1 file. */
    private static void deliverChat(byte[] plain, Sink sink) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            byte[] id = new byte[32];
            in.readFully(id);
            long updatedAt = in.readLong();
            byte[] title = new byte[in.readUnsignedShort()];
            in.readFully(title);
            String chat = new String(id, StandardCharsets.US_ASCII);
            if (!chat.matches("[0-9a-f]{32}") || title.length > ChatLibrary.MAX_TITLE_BYTES) throw new IOException("Damaged backup");
            byte[] body = Arrays.copyOfRange(plain, 32 + 8 + 2 + title.length, plain.length);
            try {
                sink.chat(new ChatLibrary.Summary(chat, new String(title, StandardCharsets.UTF_8), updatedAt), "",
                        OpenRouterArchiveCodec.decode(body));
            } finally { Arrays.fill(body, (byte) 0); }
        }
    }

    private static Cipher cipher(int mode, SecretKey key, byte[] iv, byte[] header, int index) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG * 8, iv));
        cipher.updateAAD(header);
        cipher.updateAAD(ByteBuffer.allocate(4).putInt(index).array());
        return cipher;
    }

    private static SecretKey key(char[] passphrase, byte[] salt, int iterations) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, 256);
        byte[] raw = null;
        try {
            raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(raw, "AES");
        } finally {
            spec.clearPassword();
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }
}
