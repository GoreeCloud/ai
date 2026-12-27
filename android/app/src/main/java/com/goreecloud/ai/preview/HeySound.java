package com.goreecloud.ai.preview;

import java.util.HashMap;
import java.util.Map;

/**
 * Finds "Hey GoreeCloud" among the speech sounds that the small recognizer writes down. The name is no ordinary word, and
 * everybody says it a little differently, so sounds that are often mixed up count as nearly right. What is missing,
 * extra or different adds up, and only a small sum is a call. Just talking about GoreeCloud is no call: a "hey" has to come
 * first, after a moment of quiet or clearly heard.
 */
final class HeySound {
    /** The sounds, how much it counts when one is missing, and what it may turn into at what price. */
    private static final String[][] CALL = {
        {"HH", "0.35", "P DH K T TH h p d b", "0.35"}, {"EY", "1.5", "IY IH EH AE \u0113i \u00e9i \u011bi \u00e8i ei", "0.25", "AY ER", "0.8", "AH0", "1.0", "the", "1.5"},
        {"G", "1.2", "K g JH", "0.4", "D CH", "0.8"}, {"AO", "0.4", "OW UH ER AA", "0.2", "AH UW EH IH EY IY", "0.45"}, {"R", "0.5", "ER", "0.1", "D NG W", "0.6"},
        {"IY", "0.7", "IH EY", "0.2", "AH ER EH", "0.45"}, {"K", "0.9", "G k g", "0.4", "T", "0.6"}, {"L", "0.5", "W", "0.4", "R", "0.8"},
        {"AW", "1.6", "OW AA AO", "0.35", "AH EH AE UH", "0.5"}, {"D", "0.5", "T", "0.2", "B V N TH DH", "0.4"}};
    private static final float EXTRA = 0.7f, OTHER = 1.1f;
    /** Added when somebody was still speaking right before: little when the "h" is there, much when it is not, as in "say GoreeCloud". */
    private static final float RUNS_ON = 0.3f, NO_CALL = 1.9f, QUIET = 0.35f;
    /** More than this is something else. */
    static final float MOST = 1.8f;
    /** The longest call has fewer sounds than this. Older ones are forgotten. */
    private static final int LONGEST = 18;

    private static final String[] SOUND = new String[CALL.length];
    private static final float[] MISSING = new float[CALL.length];
    private static final Map<String, Float>[] LIKE;
    static {
        @SuppressWarnings("unchecked") Map<String, Float>[] like = new Map[CALL.length];
        for (int i = 0; i < CALL.length; i++) {
            SOUND[i] = CALL[i][0];
            MISSING[i] = Float.parseFloat(CALL[i][1]);
            like[i] = new HashMap<>();
            for (int k = 2; k < CALL[i].length; k += 2) for (String one : CALL[i][k].split(" ")) like[i].put(one, Float.parseFloat(CALL[i][k + 1]));
        }
        LIKE = like;
    }

    private HeySound() {}

    /** Without the number that says how strongly a vowel was stressed. */
    private static String bare(String sound) {
        int end = sound.length();
        return end > 2 && sound.charAt(end - 1) >= '0' && sound.charAt(end - 1) <= '2' ? sound.substring(0, end - 1) : sound;
    }

    private static float instead(int of, String heard, String before) {
        String plain = bare(heard);
        if (SOUND[of].equals(plain)) return 0;
        // "the GoreeCloud" and "a GoreeCloud" are not "hey GoreeCloud".
        Float price = LIKE[of].get(plain.equals("AH") && "DH".equals(before) ? "the" : heard);
        if (price == null) price = LIKE[of].get(plain);
        return price == null ? of == 0 ? NO_CALL : OTHER : price;
    }

    private static boolean joined(float[] times, int at, int length) { return at > 0 && at < length && at < times.length && times[at] - times[at - 1] < QUIET; }

    /** How far the last sounds, up to [length], are from a call. [times] says when each one was heard, in seconds. */
    static float distance(String[] heard, float[] times, int length) {
        int size = SOUND.length, first = Math.max(0, length - LONGEST);
        float[] row = new float[size + 1];
        for (int i = 0; i < size; i++) row[i + 1] = row[i] + MISSING[i] + (i == 0 && joined(times, first, length) ? NO_CALL : 0);
        for (int at = first; at < length; at++) {
            float[] next = new float[size + 1];
            // A call may begin anywhere, so nothing is counted for what came before it.
            for (int i = 0; i < size; i++) {
                float same = row[i] + instead(i, heard[at], at > 0 ? heard[at - 1] : null), gone = next[i] + MISSING[i];
                if (i == 0) {
                    if (joined(times, at, length)) same += SOUND[0].equals(heard[at]) ? RUNS_ON : NO_CALL;
                    if (joined(times, at + 1, length)) gone += NO_CALL;
                }
                // Another consonant instead of the "h" makes another word, as in "say".
                next[i + 1] = Math.min(Math.min(same, row[i + 1] + (i == 0 ? NO_CALL : EXTRA)), gone);
            }
            row = next;
        }
        return row[size];
    }

    /** Follows what the recognizer writes. It may still add the last sound of a call, but never takes anything back. */
    static final class Finder {
        private int read;
        private boolean nearly;

        /** [heard] is everything since the last [forget]. Called once for each step of the recognizer, about a third of a second. */
        boolean calls(String[] heard, float[] times) {
            boolean is = nearly;
            nearly = false;
            for (int end = read + 1; end <= heard.length && !is; end++) {
                if (distance(heard, times, end) > MOST) continue;
                // With the last sound it is complete. Without it, one more step shows whether the word goes on.
                String last = bare(heard[end - 1]);
                if (last.equals("D") || last.equals("T") || end < heard.length) is = true; else nearly = true;
            }
            read = heard.length;
            return is;
        }
        void forget() { read = 0; nearly = false; }
    }
}
