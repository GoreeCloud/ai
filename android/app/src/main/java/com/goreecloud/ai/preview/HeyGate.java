package com.goreecloud.ai.preview;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lets the recognizer rest while the room is quiet. It passes on what is louder than the room, with the moment before
 * it, so that the first sound of a call is never missing. Quiet voices are made louder. Nothing is kept longer than that moment.
 */
final class HeyGate {
    /** Pieces of a tenth of a second. */
    static final int PIECE = Wav.RATE * 2 / 10, BEFORE = 7, AFTER = 15;
    private static final float TARGET = 2_900, MOST = 18, FLOOR = 60;
    private final ArrayDeque<byte[]> before = new ArrayDeque<>();
    private float room = 60, level = 100;
    private int left;
    private boolean begins;

    /** What the recognizer should hear now. Empty while it may rest. */
    List<byte[]> hear(byte[] piece) {
        float loud = Wav.loudness(piece, piece.length);
        boolean speech = loud > Math.max(35, room * 1.5f);
        room += (loud - room) * (loud < room ? 0.2f : 0.02f);
        byte[] even = louder(piece, loud);
        begins = false;
        if (speech) {
            begins = left == 0;
            left = AFTER;
            if (begins) {
                List<byte[]> all = new ArrayList<>(before);
                before.clear();
                all.add(even);
                return all;
            }
            return Collections.singletonList(even);
        }
        if (left > 0) { left--; return Collections.singletonList(even); }
        before.add(even);
        if (before.size() > BEFORE) before.remove();
        return Collections.emptyList();
    }

    /** True when the last piece began something new, so the recognizer should start afresh. */
    boolean begins() { return begins; }

    void rest() { before.clear(); left = 0; begins = false; }

    private byte[] louder(byte[] piece, float loud) {
        level = Math.max(Math.max(loud, level * 0.97f), FLOOR);
        float by = Math.min(MOST, Math.max(1, TARGET / level));
        byte[] out = new byte[piece.length];
        for (int i = 0; i + 1 < piece.length; i += 2) {
            int value = Math.round((short) ((piece[i] & 255) | piece[i + 1] << 8) * by);
            value = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
            out[i] = (byte) value; out[i + 1] = (byte) (value >> 8);
        }
        return out;
    }
}
