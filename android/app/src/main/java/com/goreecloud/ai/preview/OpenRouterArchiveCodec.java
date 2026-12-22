package com.goreecloud.ai.preview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Versioned, bounded text-only archive. No credentials, draft, project, or routing fields. */
final class OpenRouterArchiveCodec {
    private static final int VERSION = 1;
    static final int MAX_BYTES = OpenRouterHistory.MAX_CONTEXT_BYTES + 8 + OpenRouterHistory.MAX_EXCHANGES * 8;

    static byte[] encode(OpenRouterHistory history) throws IOException {
        int count = history.exchanges().size();
        if (count < 1 || count > OpenRouterHistory.MAX_EXCHANGES) throw new IOException("Invalid archive");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(VERSION);
            out.writeInt(count);
            for (OpenRouterHistory.Exchange exchange : history.exchanges()) {
                write(out, exchange.prompt);
                write(out, exchange.reply);
            }
        }
        byte[] encoded = bytes.toByteArray();
        if (encoded.length > MAX_BYTES) {
            Arrays.fill(encoded, (byte) 0);
            throw new IOException("Archive limit");
        }
        return encoded;
    }

    private static void write(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try { out.writeInt(bytes.length); out.write(bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    static OpenRouterHistory decode(byte[] encoded) throws IOException {
        if (encoded == null || encoded.length > MAX_BYTES) throw new IOException("Invalid archive");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            if (in.readInt() != VERSION) throw new IOException("Unknown archive version");
            int count = in.readInt();
            if (count < 1 || count > OpenRouterHistory.MAX_EXCHANGES) throw new IOException("Archive count");
            OpenRouterHistory result = OpenRouterHistory.empty();
            for (int i = 1; i <= count; i++) {
                String prompt = read(in, OpenRouterRequest.MAX_PROMPT_BYTES);
                String reply = read(in, OpenRouterHistory.MAX_CONTEXT_BYTES);
                result = result.append(new LocalTurnController.Snapshot(i,
                        LocalTurnController.Phase.COMPLETE, prompt, reply, null));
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
