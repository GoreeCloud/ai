package com.goreecloud.ai.preview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a person entered in the small tools of one chat: for each reply, one text for each of its tools, in order.
 * InteractiveUI writes and checks those texts. Here they are only kept, so nothing in them is trusted.
 */
final class ToolInput {
    /** Room for one chat. A tool needs far less than a kilobyte. */
    static final int MAX_BYTES = 262_144;
    static final int MAX_REPLIES = 128, MAX_TOOLS = 16;
    private static final int VERSION = 1, KEY = 32;
    private ToolInput() {}

    /** A reply is found again by its exact words, so nothing can land in a reply that was changed or replaced. */
    static String key(String reply) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(reply.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(2 * KEY);
            for (byte b : hash) key.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return key.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Newest last. What is oldest makes room when it is too much. Empty when there is nothing to keep. */
    static byte[] write(Map<String, List<String>> entered) throws IOException {
        List<byte[]> parts = new ArrayList<>();
        int size = 3, first;
        for (Map.Entry<String, List<String>> one : entered.entrySet()) {
            if (!one.getKey().matches("[0-9a-f]{64}") || one.getValue().isEmpty() || one.getValue().size() > MAX_TOOLS) throw new IllegalArgumentException("Invalid input");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            for (int i = 0; i < KEY; i++) out.writeByte(Integer.parseInt(one.getKey().substring(2 * i, 2 * i + 2), 16));
            out.writeByte(one.getValue().size());
            for (String text : one.getValue()) { byte[] words = text.getBytes(StandardCharsets.UTF_8); out.writeInt(words.length); out.write(words); }
            parts.add(bytes.toByteArray());
        }
        for (first = parts.size(); first > 0 && parts.size() - first < MAX_REPLIES && size + parts.get(first - 1).length <= MAX_BYTES; first--) size += parts.get(first - 1).length;
        if (first == parts.size()) return new byte[0];
        ByteArrayOutputStream all = new ByteArrayOutputStream(size);
        DataOutputStream out = new DataOutputStream(all);
        out.writeByte(VERSION); out.writeShort(parts.size() - first);
        for (byte[] part : parts.subList(first, parts.size())) out.write(part);
        return all.toByteArray();
    }

    static Map<String, List<String>> read(byte[] kept) throws IOException {
        Map<String, List<String>> entered = new LinkedHashMap<>();
        if (kept.length == 0) return entered;
        if (kept.length > MAX_BYTES) throw new IOException("Too much input");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(kept))) {
            int replies = in.readUnsignedByte() == VERSION ? in.readUnsignedShort() : 0;
            if (replies < 1 || replies > MAX_REPLIES) throw new IOException("Unknown input");
            for (int i = 0; i < replies; i++) {
                StringBuilder key = new StringBuilder(2 * KEY);
                for (int at = 0; at < KEY; at++) { int b = in.readUnsignedByte(); key.append(Character.forDigit(b >> 4, 16)).append(Character.forDigit(b & 15, 16)); }
                int tools = in.readUnsignedByte();
                if (tools < 1 || tools > MAX_TOOLS) throw new IOException("Damaged input");
                List<String> texts = new ArrayList<>(tools);
                for (int tool = 0; tool < tools; tool++) {
                    int length = in.readInt();
                    // Compared with what is left, so that a damaged length never asks for memory.
                    if (length < 0 || length > in.available()) throw new IOException("Damaged input");
                    byte[] words = new byte[length]; in.readFully(words);
                    texts.add(new String(words, StandardCharsets.UTF_8));
                }
                if (entered.put(key.toString(), texts) != null) throw new IOException("Damaged input");
            }
            if (in.read() != -1) throw new IOException("Damaged input");
        }
        return entered;
    }
}
