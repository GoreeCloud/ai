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
import java.util.Arrays;
import java.util.List;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A portable chat backup sealed by a passphrase, using only platform PBKDF2-HMAC-SHA256 and AES-256-GCM.
 * Every record is bound to the file header, the total count and its own position, so records cannot be
 * dropped, reordered or mixed between files. The OpenRouter key is never part of a backup.
 */
final class ChatBackup {
    static final int MIN_PASSPHRASE = 12, MAX_PASSPHRASE = 256;
    static final int ITERATIONS = 600_000;
    private static final int MIN_ITERATIONS = 100_000, MAX_ITERATIONS = 2_000_000;
    private static final byte[] MAGIC = "GCAICHT1".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT = 16, IV = 12, TAG = 16, HEADER = 8 + 4 + SALT + 4;
    private static final int MAX_RECORD = 32 + 8 + 2 + ChatLibrary.MAX_TITLE_BYTES + OpenRouterArchiveCodec.MAX_BYTES + TAG;
    static final long MAX_FILE = HEADER + (long) ChatLibrary.MAX_CHATS * (4 + IV + MAX_RECORD);

    interface Loader { OpenRouterHistory load(String id) throws IOException; }
    interface Sink { void accept(ChatLibrary.Summary chat, OpenRouterHistory history) throws IOException; }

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

    static void write(OutputStream target, char[] passphrase, List<ChatLibrary.Summary> chats, Loader loader) throws IOException {
        if (chats.isEmpty() || chats.size() > ChatLibrary.MAX_CHATS) throw new IOException("Nothing to back up");
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[SALT];
        random.nextBytes(salt);
        byte[] header = ByteBuffer.allocate(HEADER).put(MAGIC).putInt(ITERATIONS).put(salt).putInt(chats.size()).array();
        try {
            SecretKey key = key(passphrase, salt, ITERATIONS);
            DataOutputStream out = new DataOutputStream(target);
            out.write(header);
            for (int i = 0; i < chats.size(); i++) {
                ChatLibrary.Summary chat = chats.get(i);
                byte[] plain = record(chat, loader.load(chat.id)), iv = new byte[IV];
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
        try { in.readFully(header); } catch (EOFException tooShort) { throw new IOException("Not a chat backup"); }
        ByteBuffer fields = ByteBuffer.wrap(header);
        byte[] magic = new byte[MAGIC.length], salt = new byte[SALT];
        fields.get(magic);
        int iterations = fields.getInt();
        fields.get(salt);
        int count = fields.getInt();
        if (!Arrays.equals(magic, MAGIC) || iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS
                || count < 1 || count > ChatLibrary.MAX_CHATS) throw new IOException("Not a chat backup");
        try {
            SecretKey key = key(passphrase, salt, iterations);
            for (int i = 0; i < count; i++) {
                int size = in.readInt();
                if (size <= TAG || size > MAX_RECORD) throw new IOException("Damaged backup");
                byte[] iv = new byte[IV], sealed = new byte[size], plain;
                in.readFully(iv); in.readFully(sealed);
                try { plain = cipher(Cipher.DECRYPT_MODE, key, iv, header, i).doFinal(sealed); }
                catch (AEADBadTagException refused) {
                    if (i == 0) throw new PassphraseException();
                    throw new IOException("Damaged backup");
                }
                try { deliver(plain, sink); } finally { Arrays.fill(plain, (byte) 0); }
            }
            if (in.read() != -1) throw new IOException("Damaged backup");
            return count;
        } catch (GeneralSecurityException unavailable) { throw new IOException("Decryption unavailable"); }
    }

    static boolean looksLikeBackup(byte[] start) {
        return start.length >= MAGIC.length && Arrays.equals(Arrays.copyOf(start, MAGIC.length), MAGIC);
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
            text.append("\n**You**\n\n").append(exchange.prompt).append("\n\n**").append(model).append("**\n\n")
                    .append(exchange.reply).append('\n');
        }
        return text.toString();
    }

    static String fileName(String title, String extension) {
        String name = title.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (name.length() > 48) name = name.substring(0, name.offsetByCodePoints(0, name.codePointCount(0, 48))).trim();
        return (name.isEmpty() ? "Chat" : name) + extension;
    }

    private static byte[] record(ChatLibrary.Summary chat, OpenRouterHistory history) throws IOException {
        byte[] body = OpenRouterArchiveCodec.encode(history), title = chat.title.getBytes(StandardCharsets.UTF_8);
        if (!chat.id.matches("[0-9a-f]{32}") || title.length > ChatLibrary.MAX_TITLE_BYTES) throw new IOException("Invalid chat");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(body.length + 320);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(chat.id.getBytes(StandardCharsets.US_ASCII));
            out.writeLong(chat.updatedAt); out.writeShort(title.length); out.write(title); out.write(body);
        } finally { Arrays.fill(body, (byte) 0); }
        return bytes.toByteArray();
    }

    private static void deliver(byte[] plain, Sink sink) throws IOException {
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
                sink.accept(new ChatLibrary.Summary(chat, new String(title, StandardCharsets.UTF_8), updatedAt),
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
