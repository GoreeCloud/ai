package com.goreecloud.ai.preview;

import android.content.Context;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * What the Smart Router learned from: when, which kind, which level, which model, the reported cost and what
 * happened next. No words from any chat. App-private, never backed up, never sent, and cleared in one tap.
 */
final class RouterLog {
    static final int MAX = 500;
    private static final int VERSION = 1;
    private final AtomicFile file;

    RouterLog(Context context) { file = new AtomicFile(new File(context.getNoBackupFilesDir(), "gcai.router.log.v1")); }

    /** Oldest first. A damaged log teaches nothing; it never stops a message. */
    List<SmartRouter.Entry> read() {
        if (!file.getBaseFile().exists()) return new ArrayList<>();
        try (InputStream in = file.openRead()) { return decode(in); } catch (IOException | RuntimeException damaged) { return new ArrayList<>(); }
    }

    void write(List<SmartRouter.Entry> entries) throws IOException {
        byte[] bytes = encode(entries);
        FileOutputStream out = file.startWrite();
        try { out.write(bytes); file.finishWrite(out); }
        catch (IOException failed) { file.failWrite(out); throw failed; }
    }

    void clear() { file.delete(); }

    static byte[] encode(List<SmartRouter.Entry> entries) throws IOException {
        List<SmartRouter.Entry> kept = entries.size() > MAX ? entries.subList(entries.size() - MAX, entries.size()) : entries;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION); out.writeShort(kept.size());
            for (SmartRouter.Entry entry : kept) {
                out.writeLong(entry.at); out.writeUTF(entry.kind.name()); out.writeUTF(entry.level.name());
                out.writeUTF(entry.model); out.writeDouble(entry.cost); out.writeUTF(entry.outcome.name());
            }
        }
        return bytes.toByteArray();
    }

    static List<SmartRouter.Entry> decode(InputStream source) throws IOException {
        List<SmartRouter.Entry> entries = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(source)) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown log");
            int count = in.readUnsignedShort();
            if (count > MAX) throw new IOException("Unknown log");
            for (int i = 0; i < count; i++) {
                long at = in.readLong();
                String kind = in.readUTF(), level = in.readUTF(), model = in.readUTF();
                double cost = in.readDouble();
                String outcome = in.readUTF();
                if (!model.isEmpty() && !OpenRouterReply.validModel(model)) throw new IOException("Unknown log");
                entries.add(new SmartRouter.Entry(at, SmartRouter.Kind.valueOf(kind), SmartRouter.Level.valueOf(level), model,
                        cost, SmartRouter.Outcome.valueOf(outcome)));
            }
            if (in.read() != -1) throw new IOException("Unknown log");
        }
        return entries;
    }
}
