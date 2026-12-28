package com.goreecloud.ai.preview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Versioned, bounded archive. Version 2 adds the reported run, version 3 what was given with a message, version 4
 * the tools that were used, version 5 the pictures that were made version 6 answers carried on by an added message, version 7 sounds and videos, and version 8 whether a provider may keep what it was sent. Every version is still read, and a chat is written as the oldest one that holds it. No credentials or draft. */
final class OpenRouterArchiveCodec {
    private static final int VERSION = 8, HEARD = 7, CUT = 6, DREW = 5, USED = 4, GIVEN = 3, WORDS_ONLY = 2;
    private static final int MAX_RUN = 1 + 2 + 160 + 8 * 4 + 1;
    private static final int MAX_GIVEN = 1 + Attachment.MAX * (2 + 32 + 2 + ProjectFiles.MAX_NAME_BYTES + 2 + 8 + 4 + 2 + 2);
    private static final int MAX_USED = 1 + ToolUse.MAX * (4 * 2 + 1 + 1 + 8);
    static final int MAX_BYTES = OpenRouterHistory.MAX_STORED_BYTES + 8 + OpenRouterHistory.MAX_EXCHANGES * (8 + MAX_RUN + 2 * MAX_GIVEN + MAX_USED + 1);

    static byte[] encode(OpenRouterHistory history) throws IOException {
        int count = history.exchanges().size();
        if (count < 1 || count > OpenRouterHistory.MAX_EXCHANGES) throw new IOException("Invalid archive");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            boolean gave = false, used = false, drew = false, cut = false, heard = false, keeps = false;
            for (OpenRouterHistory.Exchange exchange : history.exchanges()) { gave |= !exchange.given.isEmpty(); used |= !exchange.used.isEmpty(); drew |= !exchange.drawn.isEmpty(); cut |= exchange.cut; for (Attachment one : exchange.given) heard |= one.isMedia(); }
            for (OpenRouterHistory.Exchange exchange : history.exchanges()) keeps |= exchange.run != null && exchange.run.mayKeep;
            heard |= keeps;
            cut |= heard;
            drew |= cut;
            used |= drew;
            gave |= used;
            out.writeInt(keeps ? VERSION : heard ? HEARD : cut ? CUT : drew ? DREW : used ? USED : gave ? GIVEN : WORDS_ONLY);
            out.writeInt(count);
            for (OpenRouterHistory.Exchange exchange : history.exchanges()) {
                write(out, exchange.prompt);
                write(out, exchange.reply);
                out.writeBoolean(exchange.run != null);
                if (exchange.run != null) {
                    out.writeUTF(exchange.run.model);
                    out.writeLong(exchange.run.inputTokens); out.writeLong(exchange.run.outputTokens);
                    out.writeDouble(exchange.run.cost); out.writeLong(exchange.run.millis);
                    if (keeps) out.writeBoolean(exchange.run.mayKeep);
                }
                if (cut) out.writeBoolean(exchange.cut);
                if (gave) write(out, exchange.given);
                if (drew) write(out, exchange.drawn);
                if (used) {
                    out.writeByte(exchange.used.size());
                    for (ToolUse one : exchange.used) {
                        out.writeUTF(one.server); out.writeUTF(one.tool); out.writeByte(one.outcome.ordinal()); out.writeBoolean(one.problem);
                        out.writeLong(one.at); out.writeUTF(one.sent); out.writeUTF(one.got);
                    }
                }
            }
        }
        byte[] encoded = bytes.toByteArray();
        if (encoded.length > MAX_BYTES) {
            Arrays.fill(encoded, (byte) 0);
            throw new IOException("Archive limit");
        }
        return encoded;
    }

    private static void write(DataOutputStream out, List<Attachment> all) throws IOException {
        out.writeByte(all.size());
        for (Attachment one : all) {
            out.writeUTF(one.id); out.writeUTF(one.name); out.writeUTF(one.kind);
            out.writeInt(one.bytes); out.writeShort(one.width); out.writeShort(one.height);
        }
    }

    private static List<Attachment> attachments(DataInputStream in) throws IOException {
        List<Attachment> all = new ArrayList<>();
        for (int left = in.readUnsignedByte(); left > 0; left--)
            all.add(new Attachment(in.readUTF(), in.readUTF(), in.readUTF(), in.readInt(), in.readUnsignedShort(), in.readUnsignedShort()));
        return all;
    }

    private static void write(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try { out.writeInt(bytes.length); out.write(bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    static OpenRouterHistory decode(byte[] encoded) throws IOException {
        if (encoded == null || encoded.length > MAX_BYTES) throw new IOException("Invalid archive");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            int version = in.readInt();
            if (version < 1 || version > VERSION) throw new IOException("Unknown archive version");
            int count = in.readInt();
            if (count < 1 || count > OpenRouterHistory.MAX_EXCHANGES) throw new IOException("Archive count");
            OpenRouterHistory result = OpenRouterHistory.empty();
            for (int i = 1; i <= count; i++) {
                String prompt = read(in, OpenRouterRequest.MAX_PROMPT_BYTES);
                String reply = read(in, OpenRouterHistory.MAX_REPLY_BYTES);
                OpenRouterRun run = null;
                if (version >= WORDS_ONLY) {
                    int recorded = in.readUnsignedByte();
                    if (recorded > 1) throw new IOException("Invalid archive run");
                    if (recorded == 1) {
                        String model = in.readUTF();
                        if (!model.isEmpty() && !OpenRouterReply.validModel(model)) throw new IOException("Invalid archive run");
                        long read = in.readLong(), written = in.readLong(); double cost = in.readDouble(); long millis = in.readLong();
                        int keeps = version >= VERSION ? in.readUnsignedByte() : 0;
                        if (keeps > 1) throw new IOException("Invalid archive run");
                        run = new OpenRouterRun(model, read, written, cost, millis, keeps == 1);
                    }
                }
                int cut = version >= CUT ? in.readUnsignedByte() : 0;
                if (cut > 1) throw new IOException("Invalid archive part");
                List<Attachment> given = version >= GIVEN ? attachments(in) : new ArrayList<Attachment>();
                List<Attachment> drawn = version >= DREW ? attachments(in) : new ArrayList<Attachment>();
                List<ToolUse> used = new ArrayList<>();
                if (version >= USED) {
                    int left = in.readUnsignedByte();
                    if (left > ToolUse.MAX) throw new IOException("Invalid archive tools");
                    for (; left > 0; left--) {
                        String server = in.readUTF(), tool = in.readUTF();
                        int outcome = in.readUnsignedByte();
                        if (outcome >= ToolUse.Outcome.values().length) throw new IOException("Invalid archive tools");
                        boolean problem = in.readBoolean();
                        long at = in.readLong();
                        used.add(new ToolUse(server, tool, ToolUse.Outcome.values()[outcome], in.readUTF(), in.readUTF(), problem, at));
                    }
                }
                result = result.append(new LocalTurnController.Snapshot(i,
                        LocalTurnController.Phase.COMPLETE, prompt, reply, null), run, given, used, drawn);
                if (cut == 1) result = result.cut();
            }
            if (in.read() != -1) throw new IOException("Trailing archive data");
            return result;
        } catch (IllegalArgumentException rejected) {
            throw new IOException("Invalid archive content");
        }
    }

    private static String read(DataInputStream in, int max) throws IOException {
        int length = in.readInt();
        if (length <= 0 || length > max || length > in.available()) throw new IOException("Archive text limit");
        byte[] bytes = new byte[length];
        try {
            in.readFully(bytes);
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } finally { Arrays.fill(bytes, (byte) 0); }
    }
}
