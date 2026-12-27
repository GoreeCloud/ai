package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import static com.goreecloud.ai.preview.HeyRules.Now.*;
import static com.goreecloud.ai.preview.HeyRules.When.*;

import java.util.List;
import org.junit.Test;

public final class HeyTest {
    private static HeyRules.Now now(HeyRules.When when, boolean assistant, boolean charging, boolean saver, boolean open) { return HeyRules.now(true, when, true, assistant, charging, saver, open); }

    @Test public void nothingListensUntilThePersonTurnsItOnAndAllowsTheMicrophone() {
        for (HeyRules.When when : HeyRules.When.values()) {
            assertEquals(OFF, HeyRules.now(false, when, true, true, true, false, true));
            assertEquals(MICROPHONE, HeyRules.now(true, when, false, true, true, false, true));
        }
    }

    @Test public void unknownChoicesFallBackToTheCarefulOnes() {
        assertEquals(CHARGING, HeyRules.When.named(null));
        assertEquals(CHARGING, HeyRules.When.named("SOMETHING"));
        assertEquals(ALWAYS, HeyRules.When.named("ALWAYS"));
        assertEquals(HeyRules.Locked.GENERAL, HeyRules.Locked.named(null));
        assertEquals(HeyRules.Locked.NOTHING, HeyRules.Locked.named("NOTHING"));
    }

    @Test public void eachChoiceListensOnlyWhenItSays() {
        assertEquals(LISTENS, now(CHARGING, true, true, false, false));
        assertEquals(POWER, now(CHARGING, true, false, false, true));
        assertEquals(LISTENS, now(CHARGING, true, true, true, false));
        assertEquals(LISTENS, now(ALWAYS, true, false, false, false));
        assertEquals(SAVER, now(ALWAYS, true, false, true, false));
        assertEquals(LISTENS, now(ALWAYS, true, true, true, false));
        assertEquals(LISTENS, now(OPEN, false, false, true, true));
        assertEquals(APP, now(OPEN, true, true, false, false));
    }

    @Test public void onlyTheAssistantListensBehindOtherApps() {
        for (boolean open : new boolean[]{false, true}) {
            assertEquals(ASSISTANT, now(CHARGING, false, true, false, open));
            assertEquals(ASSISTANT, now(ALWAYS, false, true, false, open));
        }
        assertTrue(ASSISTANT.needsPerson());
        assertFalse(LISTENS.needsPerson());
        assertFalse(POWER.needsPerson());
    }

    @Test public void theLockedScreenGivesNothingAway() {
        assertTrue(HeyRules.answers(true, HeyRules.Locked.GENERAL));
        assertFalse(HeyRules.answers(true, HeyRules.Locked.NOTHING));
        assertTrue(HeyRules.answers(false, HeyRules.Locked.NOTHING));
        assertTrue(HeyRules.guide("noon", true).contains("General questions only".toLowerCase(java.util.Locale.ROOT)));
        assertFalse(HeyRules.guide("noon", false).contains("locked"));
        assertTrue(HeyRules.guide("noon", false).startsWith(Spoken.GUIDE));
    }

    private static byte[] tone(double loud) {
        byte[] out = new byte[HeyGate.PIECE];
        for (int i = 0; i < out.length / 2; i++) { int v = (int) Math.round(Math.sin(i * 0.17) * loud * Math.sqrt(2)); out[i * 2] = (byte) v; out[i * 2 + 1] = (byte) (v >> 8); }
        return out;
    }
    private static float loud(byte[] piece) { return Wav.loudness(piece, piece.length); }

    @Test public void theRecognizerRestsInAQuietRoomAndMissesNoFirstSound() {
        HeyGate gate = new HeyGate();
        for (int i = 0; i < 50; i++) { assertTrue(gate.hear(tone(20)).isEmpty()); assertFalse(gate.begins()); }
        List<byte[]> first = gate.hear(tone(900));
        assertTrue(gate.begins());
        assertEquals("the moment before comes along", HeyGate.BEFORE + 1, first.size());
        assertEquals(1, gate.hear(tone(900)).size());
        assertFalse(gate.begins());
        for (int i = 0; i < HeyGate.AFTER; i++) assertEquals("a pause between the words", 1, gate.hear(tone(20)).size());
        assertTrue(gate.hear(tone(20)).isEmpty());
        gate.rest();
        assertEquals("after a rest nothing old comes along", 1, gate.hear(tone(900)).size());
    }

    @Test public void aFanIsNotSpeech() {
        HeyGate gate = new HeyGate();
        for (int i = 0; i < 400; i++) gate.hear(tone(300));
        for (int i = 0; i < HeyGate.AFTER + 1; i++) gate.hear(tone(300));
        assertTrue(gate.hear(tone(300)).isEmpty());
        assertFalse(gate.hear(tone(900)).isEmpty());
    }

    @Test public void quietVoicesAreMadeLouderAndLoudOnesStayAsTheyAre() {
        HeyGate far = new HeyGate();
        List<byte[]> heard = far.hear(tone(200));
        assertTrue(loud(heard.get(heard.size() - 1)) > 2_000);
        HeyGate near = new HeyGate();
        heard = near.hear(tone(6_000));
        assertEquals(6_000, loud(heard.get(heard.size() - 1)), 30);
        near = new HeyGate();
        for (byte[] piece : near.hear(tone(23_000))) assertTrue(loud(piece) <= 23_100);
    }

    @Test public void aFollowUpWaitsLessThanAFirstQuestion() {
        TurnTaking ear = new TurnTaking(1_000);
        TurnTaking.Now now = TurnTaking.Now.WAITING;
        for (int i = 0; i < 20; i++) now = ear.hear(100, 50);
        assertEquals(TurnTaking.Now.NOTHING_SAID, now);
        assertEquals(TurnTaking.Now.WAITING, new TurnTaking().hear(100, 1_000));
    }

    /** Speech sounds as the recognizer writes them, each a tenth of a second after the last. A bar is half a second of quiet. */
    private static float far(String written) {
        java.util.List<String> sounds = new java.util.ArrayList<>(); java.util.List<Float> times = new java.util.ArrayList<>();
        float at = 1;
        for (String one : written.split(" ")) if (one.equals("|")) at += 0.5f; else { sounds.add(one); times.add(at += 0.1f); }
        float[] all = new float[times.size()];
        float best = 99;
        for (int i = 0; i < all.length; i++) all[i] = times.get(i);
        for (int end = 1; end <= all.length; end++) best = Math.min(best, HeySound.distance(sounds.toArray(new String[0]), all, end));
        return best;
    }
    private static void call(String written) { assertTrue(written + " is " + far(written), far(written) <= HeySound.MOST); }
    private static void noCall(String written) { assertTrue(written + " is " + far(written), far(written) > HeySound.MOST); }

    @Test public void theCallIsFoundTheWayManyPeopleSayIt() {
        assertEquals(0, far("HH EY1 G AO1 R IY0 K L AW1 D"), 0);
        // All of these were written down by the real recognizer when made voices said "Hey GoreeCloud".
        for (String one : new String[]{"HH IY1 G AO1 R IY0 K L OW1 D", "HH EY1 G R IY0 K L AW1 D", "P EY1 G R IY1 K L AW1 D", "HH EY1 G OW1 IH0 K L AW1 D", "K EY1 K AO1 R IY0 K L AW1 D",
                "HH EY1 G ER0 IY0 K L AW1 N", "AH0 G AO1 R IY0 K L AW1 D", "HH EY1 G AO1 R IY0 K AA1 R D", "HH EY1 G AO1 R IY0 K L AW1", "HH EY1 G AO1 R IY0 K L AW1 D W AH1 T IH1 Z DH AH0 W EH1 DH ER0"}) call(one);
        call("M AY1 F OW1 N IH1 Z HH IY1 R | HH EY1 G AO1 R IY0 K L AW1 D");
        call("OW1 K EY1 HH EY1 G AO1 R IY0 K L AW1 D");
    }

    @Test public void talkingAboutItIsNoCall() {
        noCall("S EY1 G AO1 R IY0 K L AW1 D");
        noCall("W IY1 HH AE1 V T AH0 P EY1 G AO1 R IY0 K L AW1 D");
        noCall("DH AH0 G AO1 R IY0 K L AW1 D S ER1 V ER0");
        noCall("M AY1 G AO1 R IY0 K L AW1 D");
        noCall("DH IH1 S IH1 Z AH0 G AO1 R IY0 K L AW1 D AE1 P");
        noCall("G AO1 R IY0 K L AW1 D K IY1 P S M AY1 F AY1 L Z");
        noCall("AY1 OW1 P AH0 N G AO1 R IY0 K L AW1 D AA1 N M AY1 F OW1 N");
    }

    @Test public void otherCallsAndLikeWordsAreNoCall() {
        for (String one : new String[]{"HH EY1 G UW1 G AH0 L", "HH EY1 S IH1 R IY0", "AH0 L EH1 K S AH0", "HH EY1 K AO1 R IY0 L UH1 K AE1 T DH AE1 T K L AW1 D", "DH AH0 S T AO1 R IY0 K L AW1 D",
                "HH EY1 L AO1 R IY0 HH AW1 L AW1 D", "DH AH0 G R EY1 K L AW1 D P AE1 S T", "AH0 G AO1 R IY0 K R AW1 D", "HH EY1 G AO1 R IY0", "HH EY1 G AO1 R IY0 K L"}) noCall(one);
    }

    @Test public void aCallWithoutItsLastSoundWaitsForOneMoreStep() {
        float[] at = {1, 1.1f, 1.2f, 1.3f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 1.9f};
        HeySound.Finder finder = new HeySound.Finder();
        assertFalse(finder.calls("HH EY1 G AO1 R".split(" "), at));
        assertFalse(finder.calls("HH EY1 G AO1 R IY0 K L AW1".split(" "), at));
        assertTrue(finder.calls("HH EY1 G AO1 R IY0 K L AW1".split(" "), at));
        finder.forget();
        assertTrue(finder.calls("HH EY1 G AO1 R IY0 K L AW1 D".split(" "), at));
        assertFalse("one call is one call", finder.calls("HH EY1 G AO1 R IY0 K L AW1 D".split(" "), at));
    }
}
