package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class MultimodalTest {
    private static byte[] tone(double seconds, int loud) {
        byte[] pcm = new byte[(int) (seconds * Wav.RATE) * 2];
        for (int i = 0; i < pcm.length / 2; i++) { short v = (short) (loud * Math.sin(i * 0.2)); pcm[i * 2] = (byte) v; pcm[i * 2 + 1] = (byte) (v >> 8); }
        return Wav.of(pcm, pcm.length);
    }
    private static byte[] video(int size) { byte[] b = new byte[size]; b[4] = 'f'; b[5] = 't'; b[6] = 'y'; b[7] = 'p'; return b; }
    private static LocalTurnController.Snapshot done(long id, String prompt) { return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, "Heard", null); }

    @Test public void soundIsKeptInOneForm() {
        byte[] wav = tone(2.4, 9_000);
        assertTrue(Wav.valid(wav));
        assertEquals(2.4f, Wav.seconds(wav), 0.001f);
        byte[] broken = wav.clone(); broken[24] = 1; assertFalse(Wav.valid(broken));
        assertFalse(Wav.valid(Arrays.copyOf(wav, wav.length - 2)));
        assertFalse(Wav.valid(new byte[10]));
        float[] levels = Wav.levels(wav, Wav.HEADER, wav.length - Wav.HEADER, 40);
        assertEquals(40, levels.length); for (float level : levels) assertTrue(level > 0.8f && level <= 1f);
        for (float level : Wav.levels(tone(1, 0), Wav.HEADER, Wav.RATE * 2, 10)) assertEquals(0f, level, 0f);
        // Two channels at 48 kHz become one at 16 kHz with the same length and tone.
        Wav.Shrinker shrinker = new Wav.Shrinker(48_000, 2);
        short[] stereo = new short[48_000 * 2];
        for (int i = 0; i < 48_000; i++) { short v = (short) (8_000 * Math.sin(2 * Math.PI * 300 * i / 48_000)); stereo[i * 2] = v; stereo[i * 2 + 1] = v; }
        for (int at = 0; at < stereo.length; at += 1_000) shrinker.add(Arrays.copyOfRange(stereo, at, Math.min(stereo.length, at + 1_000)), Math.min(1_000, stereo.length - at));
        assertEquals(Wav.RATE * 2, shrinker.size(), 4);
        byte[] pcm = shrinker.pcm(); int crossings = 0; short before = 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) { short v = (short) (pcm[i] & 255 | pcm[i + 1] << 8); if (before < 0 && v >= 0) crossings++; before = v; }
        assertEquals(300, crossings, 3);
        Wav.Shrinker up = new Wav.Shrinker(8_000, 1); up.add(new short[8_000], 8_000); assertEquals(Wav.RATE * 2, up.size(), 4);
        assertThrows(IllegalArgumentException.class, () -> new Wav.Shrinker(0, 1));
    }

    @Test public void soundAndVideoGoAlongAsTheyAre() throws Exception {
        byte[] wav = tone(3, 5_000), mp4 = video(4_000);
        Attachment sound = Attachment.sound("Dog barking.m4a", wav), film = Attachment.video("Garden.mov", mp4, 23.6f, 1_280, 720);
        assertEquals("0:03", sound.size()); assertEquals("0:24", film.size()); assertEquals(178, film.height);
        assertTrue(sound.isMedia() && film.isMedia() && !sound.isWords() && !film.isPicture());
        assertTrue(sound.fits(wav) && film.fits(mp4)); assertFalse(sound.fits(new byte[wav.length])); assertFalse(film.fits(new byte[mp4.length]));
        Map<String, byte[]> contents = new HashMap<>(); contents.put(sound.id, wav); contents.put(film.id, mp4);
        String body = new String(OpenRouterRequest.automatic("What is this?", OpenRouterHistory.empty(), "", Collections.<OpenRouterRequest.Source>emptyList(),
                new OpenRouterRequest.Extras(Arrays.asList(sound, film), contents), SmartRouter.Level.LOW, Collections.<String>emptyList(), OpenRouterRequest.MAX_BUILD_TOKENS, "", true).body(), StandardCharsets.UTF_8);
        List<Object> parts = Json.list(Json.object(Json.list(Json.object(body).get("messages")).get(0)).get("content"));
        assertEquals(3, parts.size());
        assertEquals("input_audio", Json.object(parts.get(1)).get("type"));
        assertEquals("wav", Json.object(Json.object(parts.get(1)).get("input_audio")).get("format"));
        assertArrayEquals(wav, java.util.Base64.getDecoder().decode((String) Json.object(Json.object(parts.get(1)).get("input_audio")).get("data")));
        assertTrue(((String) Json.object(Json.object(parts.get(2)).get("video_url")).get("url")).startsWith("data:video/mp4;base64,"));
        assertFalse(body.contains("Files given")); assertFalse("a name can say where or who", body.contains("Garden.mov"));
        // Kept with the chat, sent again for a follow-up, and named once there is no more room.
        OpenRouterHistory history = OpenRouterHistory.empty().appendNext(done(1, "What is this?"), null, Arrays.asList(sound, film));
        byte[] stored = OpenRouterArchiveCodec.encode(history); assertEquals(7, stored[3]);
        assertEquals(24, OpenRouterArchiveCodec.decode(stored).exchanges().get(0).given.get(1).width);
        Attachment large = Attachment.sound("Long.wav", tone(180, 100)); contents.put(large.id, tone(180, 100));
        String later = new String(OpenRouterRequest.automatic("And this?", history, "", Collections.<OpenRouterRequest.Source>emptyList(),
                new OpenRouterRequest.Extras(Collections.singletonList(large), contents), SmartRouter.Level.LOW, Collections.<String>emptyList(), OpenRouterRequest.MAX_BUILD_TOKENS, "", true).body(), StandardCharsets.UTF_8);
        assertTrue(later.contains("video_url"));
        Attachment huge = Attachment.video("Big.mp4", video(5_900_000), 50, 16, 9); contents.put(huge.id, video(5_900_000));
        String full = new String(OpenRouterRequest.automatic("And this?", history, "", Collections.<OpenRouterRequest.Source>emptyList(),
                new OpenRouterRequest.Extras(Collections.singletonList(huge), contents), SmartRouter.Level.LOW, Collections.<String>emptyList(), OpenRouterRequest.MAX_BUILD_TOKENS, "", true).body(), StandardCharsets.UTF_8);
        assertTrue(full.contains("input_audio"));
        assertThrows(IllegalArgumentException.class, () -> new OpenRouterRequest.Extras(Arrays.asList(huge, large), contents));
        for (int[] bad : new int[][]{{0, 0}, {181, 0}, {5, 1}}) assertThrows(IllegalArgumentException.class, () -> new Attachment(sound.id, "a", Attachment.SOUND, 100, bad[0], bad[1]));
        for (int[] bad : new int[][]{{0, 100}, {62, 100}, {5, 0}}) assertThrows(IllegalArgumentException.class, () -> new Attachment(sound.id, "a", Attachment.VIDEO, 100, bad[0], bad[1]));
        assertEquals(RouterMode.SMART, RouterMode.PICK.forMessage(SmartRouter.Kind.QUICK, false, true, true));
        assertEquals(RouterMode.FREE, RouterMode.PICK.forMessage(SmartRouter.Kind.QUICK, false, true, false));
        assertEquals(RouterMode.FREE, RouterMode.FREE.forMessage(SmartRouter.Kind.QUICK, false, false, true));
    }

    @Test public void aBackupCarriesSoundAndVideo() throws Exception {
        byte[] wav = tone(1, 4_000), mp4 = video(6_000_000);
        Attachment sound = Attachment.sound("a.wav", wav), film = Attachment.video("b.mp4", mp4, 60, 480, 854);
        String id = ChatLibrary.newId();
        OpenRouterHistory history = OpenRouterHistory.empty().appendNext(done(1, "Listen"), null, Arrays.asList(sound, film));
        java.util.List<Boolean> same = new java.util.ArrayList<>();
        ChatBackup.Sink sink = new ChatBackup.Sink() {
            @Override public void chat(ChatLibrary.Summary c, String room, OpenRouterHistory h) { same.add(h.exchanges().get(0).given.get(1).height == film.height); }
            @Override public void given(String c, Attachment what, byte[] content) { same.add(Arrays.equals(content, what.isSound() ? wav : mp4)); }
        };
        java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
        char[] pass = "a long synthetic phrase".toCharArray();
        ChatBackup.write(file, pass, Arrays.asList(ChatBackup.chat(new ChatLibrary.Summary(id, "Garden", 5), "", x -> history),
                ChatBackup.given(id, sound, (c, w) -> wav.clone()), ChatBackup.given(id, film, (c, w) -> mp4.clone())));
        byte[] sealed = file.toByteArray();
        assertEquals('5', sealed[7]);
        assertEquals(3, ChatBackup.read(new java.io.ByteArrayInputStream(sealed), pass, sink));
        assertEquals(Arrays.asList(true, true, true), same);
    }

    @Test public void itHearsWhenSomeoneIsDone() {
        TurnTaking ear = new TurnTaking();
        for (int i = 0; i < 20; i++) assertEquals(TurnTaking.Now.WAITING, ear.hear(150, 50));
        TurnTaking.Now now = TurnTaking.Now.WAITING;
        for (int i = 0; i < 30; i++) now = ear.hear(3_000, 50);
        assertEquals(TurnTaking.Now.SPEAKING, now);
        for (int i = 0; i < 16; i++) assertEquals("a breath is not the end", TurnTaking.Now.SPEAKING, ear.hear(160, 50));
        for (int i = 0; i < 10; i++) ear.hear(2_500, 50);
        for (int i = 0; i < 26; i++) now = ear.hear(150, 50);
        assertEquals(TurnTaking.Now.FINISHED, now);
        // A steady fan is the room, and a single knock is not speech.
        TurnTaking fan = new TurnTaking();
        for (int i = 0; i < 60; i++) fan.hear(300, 50);
        assertEquals(TurnTaking.Now.WAITING, fan.hear(5_000, 50));
        for (int i = 0; i < 100; i++) assertEquals(TurnTaking.Now.WAITING, fan.hear(310, 50));
        TurnTaking nobody = new TurnTaking();
        for (int i = 0; i < 240; i++) now = nobody.hear(100, 50);
        assertEquals(TurnTaking.Now.NOTHING_SAID, now);
    }

    @Test public void answersAreReadTheWayPeopleSpeak() {
        String answer = "## Friday\n\n**Check in** downtown, see [the map](https://example.com/a?b=c) or https://example.com.\n\n- Dinner at *six*\n- 2 * 3 stays\n1. First thing\n\n| Day | Plan |\n| --- | --- |\n| Sat | Zoo |\n\n```python\nprint(1)\n```\n\n---\nDone!";
        assertEquals("Friday.\nCheck in downtown, see the map or a link\nDinner at six.\n2 * 3 stays.\n1. First thing.\nDay, Plan\nSat, Zoo\nThe code is on the screen.\nDone!", Spoken.plain(answer));
        StringBuilder many = new StringBuilder(); for (int i = 0; i < 60; i++) many.append("This is sentence number ").append(i).append(". ");
        List<String> pieces = Spoken.pieces(many.toString(), 200, 500);
        assertTrue(pieces.get(0).length() <= 200); for (String one : pieces) { assertTrue(one.length() <= 500); assertTrue(one, one.endsWith(".")); }
        assertEquals(many.toString().replace(" ", ""), String.join("", pieces).replace(" ", ""));
        assertEquals(1, Spoken.pieces("Short", 200, 500).size()); assertEquals(0, Spoken.pieces("  ", 200, 500).size());
        StringBuilder solid = new StringBuilder(); for (int i = 0; i < 900; i++) solid.append('x');
        assertEquals(solid.toString(), String.join("", Spoken.pieces(solid.toString(), 200, 500)));
        Spoken.Reader reader = new Spoken.Reader();
        assertEquals(0, reader.next("It will", false).size());
        assertEquals(Collections.singletonList("It will rain."), reader.next("It will rain. Take a", false));
        assertEquals(0, reader.next("It will rain. Take a coat", false).size());
        assertEquals(Collections.singletonList("Take a coat"), reader.next("It will rain. Take a coat", true));
        assertEquals(0, reader.next("It will rain. Take a coat", true).size());
        assertTrue(Spoken.GUIDE.length() < 2_000);
    }
}
