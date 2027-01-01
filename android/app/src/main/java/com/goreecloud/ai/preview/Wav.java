package com.goreecloud.ai.preview;

/** The one form in which sound is kept and sent: 16 kHz, one channel, 16 bits. Nothing but the sound is in it. */
final class Wav {
    static final int RATE = 16_000, HEADER = 44;
    private Wav() {}

    static byte[] of(byte[] pcm, int length) {
        int size = length & ~1;
        byte[] out = new byte[HEADER + size];
        text(out, 0, "RIFF"); number(out, 4, 36 + size, 4); text(out, 8, "WAVEfmt "); number(out, 16, 16, 4);
        number(out, 20, 1, 2); number(out, 22, 1, 2); number(out, 24, RATE, 4); number(out, 28, RATE * 2, 4);
        number(out, 32, 2, 2); number(out, 34, 16, 2); text(out, 36, "data"); number(out, 40, size, 4);
        System.arraycopy(pcm, 0, out, HEADER, size);
        return out;
    }

    static boolean valid(byte[] b) {
        return b != null && b.length > HEADER && b.length % 2 == 0 && is(b, 0, "RIFF") && is(b, 8, "WAVEfmt ") && is(b, 36, "data")
                && number(b, 20, 2) == 1 && number(b, 22, 2) == 1 && number(b, 24, 4) == RATE && number(b, 34, 2) == 16 && number(b, 40, 4) == b.length - HEADER;
    }

    static float seconds(byte[] wav) { return (wav.length - HEADER) / (float) (RATE * 2); }

    /** How loud it is along its length, from 0 to 1, for drawing. The loudest part always reaches 1 unless it is silent. */
    static float[] levels(byte[] pcm, int from, int length, int bars) {
        float[] out = new float[bars];
        int samples = length / 2;
        float most = 0;
        for (int bar = 0; bar < bars; bar++) {
            int start = (int) ((long) samples * bar / bars), end = Math.max(start + 1, (int) ((long) samples * (bar + 1) / bars));
            double sum = 0; int counted = 0;
            for (int i = start; i < end && i < samples; i += Math.max(1, (end - start) / 400)) { double v = sample(pcm, from + i * 2); sum += v * v; counted++; }
            out[bar] = counted == 0 ? 0 : (float) Math.sqrt(sum / counted);
            most = Math.max(most, out[bar]);
        }
        if (most > 120) for (int i = 0; i < bars; i++) out[i] /= most; else java.util.Arrays.fill(out, 0);
        return out;
    }

    static float loudness(byte[] pcm, int length) {
        double sum = 0;
        for (int i = 0; i + 1 < length; i += 2) { double v = sample(pcm, i); sum += v * v; }
        return length < 2 ? 0 : (float) Math.sqrt(sum / (length / 2));
    }

    /** Any rate and number of channels becomes one channel at 16 kHz. Averaging keeps high tones from folding back as noise. */
    static final class Shrinker {
        private final int rate, channels;
        private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        private double sum, phase; private int counted; private short last;
        Shrinker(int rate, int channels) {
            if (rate < 4_000 || rate > 400_000 || channels < 1 || channels > 16) throw new IllegalArgumentException("Unknown sound");
            this.rate = rate; this.channels = channels;
        }
        void add(short[] samples, int length) {
            for (int i = 0; i + channels <= length; i += channels) {
                double mixed = 0;
                for (int c = 0; c < channels; c++) mixed += samples[i + c];
                sum += mixed / channels; counted++;
                phase += RATE;
                while (phase >= rate) {
                    phase -= rate;
                    short value = counted == 0 ? last : (short) Math.round(sum / counted);
                    out.write(value & 255); out.write(value >> 8 & 255);
                    last = value; sum = 0; counted = 0;
                }
            }
        }
        int size() { return out.size(); }
        byte[] pcm() { return out.toByteArray(); }
    }

    private static short sample(byte[] b, int at) { return (short) (b[at] & 255 | b[at + 1] << 8); }
    private static void text(byte[] b, int at, String text) { for (int i = 0; i < text.length(); i++) b[at + i] = (byte) text.charAt(i); }
    private static boolean is(byte[] b, int at, String text) { for (int i = 0; i < text.length(); i++) if (b[at + i] != (byte) text.charAt(i)) return false; return true; }
    private static void number(byte[] b, int at, int value, int size) { for (int i = 0; i < size; i++) b[at + i] = (byte) (value >> 8 * i); }
    private static int number(byte[] b, int at, int size) { int value = 0; for (int i = 0; i < size; i++) value |= (b[at + i] & 255) << 8 * i; return value; }
}
