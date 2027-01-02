package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.Test;

public final class ChatBackupTest {
    private static final String A = "a".repeat(32), B = "b".repeat(32), R = "c".repeat(32), F = "d".repeat(32);
    /** Made by build 13, the last version that saved chats only. Synthetic text and passphrase. */
    private static final String VERSION_1 = "R0NBSUNIVDEACSfAwmjaqrlr7ROnrEQ68YsGpgAAAAIAAACUOXkOHFfKgcPeI/oEVR2xv2FcrTScXUcivmuFRFyru1xH1SqVNPir"
            + "oAW9IzUbZ+jN+QWV9r0MaltEfMnkUKuGkwEdaDPfl8+ACto3tZJWbjZv8B6ltRMxgIxX7gw+fzXgHo4lx1+/Ey/bWNGput/qat3j"
            + "PFuD2S5bAKNcEYSbrpkUk5ZYxWcy53LVWfs4xaHPwBA1TJZg6Ga42Xc6VcF3jgAAAMPdaN+5JAMhHkQhfl76y4v2tIiKC+7pOgM/"
            + "hB5i2Xzb8GMuoVhl74MLEdk/SZ6/YN3r/J8AVWc91PfUpTBhlYvQtMqUqBKA/yIVuFBTOyIOservIaFKHUgM7zhJXA9pARNhTV5K"
            + "K98MNMEzKn6oSrPOQhOBD+b3ZUlnZ97APQn0nGJR1WRE2sLOQi2mDFWb4x4keYItfz/XtU7UwqyCBqmSsz1CJoJHZi7IlHpTUdiN"
            + "5sSGebMIK1MHD6rl9WzGxzuaNo8m5fo0D/5Fv2cvLrc=";

    /** Made by build 31, the last version without what projects remember. Synthetic text and passphrase. */
    private static final String VERSION_5 = "R0NBSUNIVDUACSfAENfFeYiO+eUZ58T183gpoAAAAAMAAABfJUhBMyYGSbT34vLM59TJ+K6BDhHchklm+LVYUTXQtguFIXtSjQgC"
            + "1GUV6r2K6wKuNIsxF5jECCooeU9IvUZQ7vd8TYM+nSMeUdDWhYmiv5GYaSE3zhno2zcraokPj6g0NL4Iyav8EAqqxskAAABvIsw1"
            + "HryYoQxbM3voli1UQOgAdZswtSxDimSa/TU+b2aHUxI3pi300GNSGDQPH/rNsf+KdoVs2MOo1MniTJUzkkCiogjrtbg+fAS0oNnT"
            + "njIZx/w96j428Pz9wW+OWBmky1JZv0R4p73jZgx1IjS2nE11dEWyRvB3dAc2AAAAo7qH13K91F7f9cl/lWQbFcc5SvIlXvQWTOrr"
            + "LH/lkfXmB4jNCqlk7W009ouY1e2WNhyohH95x+cd+F9c5gdPiXPz7RkMw82nzBhS6U6oY+uB2F0IUowncMgeZZ+vJ8yuuHj0xhsR"
            + "jFyprCjViOW97Ukvh0vqR4mlLqY0X0bnzYywCzk+zsA49BlOC8qwaa7b8onfHY5rlNtdnxhRkAIp1PB/qrksB+CCpHnQ8cwNzHE=";

    private static OpenRouterHistory history(String... pairs) {
        OpenRouterHistory h = OpenRouterHistory.empty();
        for (int i = 0; i < pairs.length; i += 2) h = h.appendNext(new LocalTurnController.Snapshot(1,
                LocalTurnController.Phase.COMPLETE, pairs[i], pairs[i + 1], null), new OpenRouterRun("a/b", 1, 2, 0.5, 9));
        return h;
    }
    private static char[] pass() { return "synthetic passphrase é".toCharArray(); }
    private static byte[] backup() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ChatBackup.Loader loader = id -> id.equals(A) ? history("alpha question", "alpha answer") : history("beta question", "beta answer", "more", "again");
        ChatBackup.write(out, pass(), List.of(ChatBackup.chat(new ChatLibrary.Summary(A, "Alpha 😀", 10), "", loader),
                ChatBackup.chat(new ChatLibrary.Summary(B, "Beta", 20), "", loader)));
        return out.toByteArray();
    }
    private static List<String> read(byte[] file, char[] pass) throws IOException {
        List<String> seen = new ArrayList<>();
        assertEquals(2, ChatBackup.read(new ByteArrayInputStream(file), pass, (chat, room, history) -> seen.add(chat.id.charAt(0)
                + chat.title + chat.updatedAt + history.exchanges().get(history.exchanges().size() - 1).reply + history.exchanges().get(0).run.model)));
        return seen;
    }

    @Test public void roundTripKeepsEverythingAndHidesText() throws Exception {
        byte[] file = backup();
        assertEquals(List.of("aAlpha 😀10alpha answera/b", "bBeta20againa/b"), read(file, pass()));
        String raw = new String(file, StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("alpha") || raw.contains("Beta") || raw.contains(A));
        assertFalse("Salt and IV must be fresh", Arrays.equals(file, backup()));
        assertTrue(ChatBackup.looksLikeBackup(file));
        assertFalse(ChatBackup.looksLikeBackup("PK".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test public void aBackupFromBuild13StillOpens() throws Exception {
        byte[] file = Base64.getDecoder().decode(VERSION_1);
        assertTrue(ChatBackup.looksLikeBackup(file));
        assertEquals(List.of("aAlpha 😀10alpha answera/b", "bBeta20againa/b"), read(file, pass()));
        assertThrows(ChatBackup.PassphraseException.class, () -> read(file, "another passphrase".toCharArray()));
        byte[] renamed = file.clone(); renamed[7] = '2';                                            // cannot pass as the newer kind
        assertThrows(IOException.class, () -> read(renamed, pass()));
    }

    private static ChatBackup.Room room(String uid, String glyph) {
        return new ChatBackup.Room(uid, "Kitchen é", "What for", "Use metric.\nShort.", "", glyph, "#0B5C7A", "system", List.of("first draft", "second 😀"));
    }
    private static ChatBackup.Entry paper(String room) {
        return ChatBackup.paper(new ProjectFiles.Item(7, F, "Sizes.csv", "csv", true, 9), room, item -> "north,3.4\n");
    }
    private static ChatBackup.Entry chat(String room) {
        return ChatBackup.chat(new ChatLibrary.Summary(A, "Alpha", 10, 7, true), room, id -> history("q", "a"));
    }
    private static String all(ChatBackup.Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ChatBackup.write(out, pass(), List.of(entries));
        String raw = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("Kitchen") || raw.contains("metric") || raw.contains("Sizes") || raw.contains("north") || raw.contains(R));
        StringBuilder seen = new StringBuilder();
        ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass(), new ChatBackup.Sink() {
            @Override public void room(ChatBackup.Room r) {
                seen.append(String.join("|", r.uid, r.name, r.description, r.instructions, r.model, r.glyph, r.color, r.theme, r.drafts.toString())).append('\n');
            }
            @Override public void prompt(PromptStore.Prompt p) {
                seen.append(String.join("|", p.uid, p.title, p.words, p.shelf, p.pinned + "")).append('\n');
            }
            @Override public void paper(ChatBackup.Paper p) {
                seen.append(String.join("|", p.id, p.room, p.name, p.kind, p.on + "", p.text)).append('\n');
            }
            @Override public void chat(ChatLibrary.Summary c, String r, OpenRouterHistory h) {
                seen.append(String.join("|", c.id, r, c.title, c.project + "", c.pinned + "", h.exchanges().get(0).reply)).append('\n');
            }
        });
        return seen.toString();
    }

    @Test public void projectsFilesPinsAndPlacesTravelTogether() throws Exception {
        assertEquals(R + "|Kitchen é|What for|Use metric.\nShort.||hammer|#0B5C7A|system|[first draft, second 😀]\n"
                + F + "|" + R + "|Sizes.csv|csv|true|north,3.4\n\n" + A + "|" + R + "|Alpha|0|true|a\n",
                all(ChatBackup.room(room(R, "hammer")), paper(R), chat(R)));
        // This phone's own project number never leaves it, and an icon from a newer version falls back.
        assertTrue(all(ChatBackup.room(room(R, "not-an-icon-here"))).contains("|folder|"));
        assertEquals(F + "|Kind reply|Answer [this]\nwarmly|Family|true\n", all(ChatBackup.prompt(new PromptStore.Prompt(F, "Kind reply", "Answer [this]\nwarmly", "Family", true))));
        assertTrue(all(chat("")).startsWith(A + "||Alpha|0|true|"));
    }

    @Test public void aBackupThatDoesNotAddUpIsRefused() throws Exception {
        assertThrows(IOException.class, () -> all(chat(R)));                                        // its project is missing
        assertThrows(IOException.class, () -> all(paper(R)));
        assertThrows(IOException.class, () -> all(paper(R), ChatBackup.room(room(R, "folder"))));                 // too late
        assertThrows(IOException.class, () -> all(ChatBackup.room(room(R, "folder")), ChatBackup.room(room(R, "folder"))));   // twice
        assertThrows(IOException.class, () -> all(() -> new byte[]{9, 0, 0}));
        assertThrows(IOException.class, () -> all(() -> new byte[]{1, 127, 0, 0, 0}));
        assertThrows(IOException.class, () -> all(() -> new byte[]{1, -1, 0, 0, 0}));
        byte[] whole = ChatBackup.room(room(R, "folder")).plain();
        assertThrows(IOException.class, () -> all(() -> Arrays.copyOf(whole, whole.length + 1)));
        assertThrows(IOException.class, () -> all(() -> Arrays.copyOf(whole, whole.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> new ChatBackup.Room("../" + R, "n", "", "", "", "folder", "#000000", "system", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ChatBackup.Room(R, "two\nlines", "", "", "", "folder", "#000000", "system", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ChatBackup.Paper(F, R, "a", "exe", true, "x"));
    }

    @Test public void wrongPassphraseAndEveryKindOfDamageAreRefused() throws Exception {
        byte[] file = backup();
        assertThrows(ChatBackup.PassphraseException.class, () -> read(file, "synthetic passphrase e".toCharArray()));
        int first = ByteBuffer.wrap(file, 32, 4).getInt(), second = 32 + 4 + 12 + first;
        assertThrows(IOException.class, () -> read(Arrays.copyOf(file, second), pass()));       // record dropped
        assertThrows(IOException.class, () -> read(Arrays.copyOf(file, file.length - 1), pass()));
        assertThrows(IOException.class, () -> read(Arrays.copyOf(file, file.length + 1), pass()));
        byte[] fewer = Arrays.copyOf(file, second); fewer[31] = 1;                                 // count lowered to hide it
        assertThrows(IOException.class, () -> ChatBackup.read(new ByteArrayInputStream(fewer), pass(), (c, r, h) -> fail()));
        ByteArrayOutputStream swapped = new ByteArrayOutputStream();
        swapped.write(file, 0, 32); swapped.write(file, second, file.length - second); swapped.write(file, 32, second - 32);
        assertThrows(IOException.class, () -> read(swapped.toByteArray(), pass()));
        byte[] flipped = file.clone(); flipped[file.length - 1] ^= 1;
        assertThrows(IOException.class, () -> read(flipped, pass()));
        for (int iterations : new int[]{1, Integer.MAX_VALUE}) {
            byte[] cost = file.clone(); ByteBuffer.wrap(cost).putInt(8, iterations);
            assertThrows(IOException.class, () -> read(cost, pass()));
        }
        byte[] size = file.clone(); ByteBuffer.wrap(size).putInt(32, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> read(size, pass()));
        assertThrows(IOException.class, () -> read(new byte[0], pass()));
        assertThrows(IOException.class, () -> ChatBackup.write(new ByteArrayOutputStream(), pass(), List.of()));
    }

    @Test public void onlyAPureContinuationMayReplaceAChat() {
        OpenRouterHistory one = history("q", "a"), two = history("q", "a", "q2", "a2");
        assertTrue(ChatBackup.continues(two, one));
        assertTrue(ChatBackup.continues(one, one));
        assertFalse(ChatBackup.continues(one, two));
        assertFalse(ChatBackup.continues(history("q", "different", "q2", "a2"), one));
    }

    @Test public void passphraseRulesNamesAndReadableText() {
        assertFalse(ChatBackup.acceptable("short"));
        assertFalse(ChatBackup.acceptable("              "));
        assertFalse(ChatBackup.acceptable("x".repeat(257)));
        assertTrue(ChatBackup.acceptable("four plain words"));
        assertEquals("etcpasswd why.md", ChatBackup.fileName("../etc/passwd: why?", ".md"));
        assertEquals("Chat.md", ChatBackup.fileName("???", ".md"));
        assertEquals("# T\n\n**You**\n\nq\n\n**a/b**\n\na\n", ChatBackup.text("T", history("q", "a")));
    }

    @Test public void aBackupFromBuild31StillOpens() throws Exception {
        byte[] file = Base64.getDecoder().decode(VERSION_5);
        assertEquals('5', file[7]); assertTrue(ChatBackup.looksLikeBackup(file));
        List<String> seen = new ArrayList<>();
        assertEquals(3, ChatBackup.read(new ByteArrayInputStream(file), pass(), new ChatBackup.Sink() {
            @Override public void prompt(PromptStore.Prompt p) { seen.add(p.title); }
            @Override public void room(ChatBackup.Room r) { seen.add(r.name); }
            @Override public void chat(ChatLibrary.Summary c, String r, OpenRouterHistory h) { seen.add(c.title + r.charAt(0) + h.exchanges().get(0).reply); }
        }));
        assertEquals(List.of("Kind reply", "Kitchen", "Alphaca"), seen);
        byte[] renamed = file.clone(); renamed[7] = '6';                                            // cannot pass as the newer kind
        assertThrows(IOException.class, () -> ChatBackup.read(new ByteArrayInputStream(renamed), pass(), (c, r, h) -> fail()));
    }

    private static final String P = "e".repeat(32);
    private static AccountThings.Job job(String project) { return new AccountThings.Job("Morning overview", "What is new?", new Schedule(Schedule.Repeat.WEEKLY, 64, 0, null, java.time.LocalTime.of(9, 5)), project, true, false, A); }
    private static List<String> things(ChatBackup.Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ChatBackup.write(out, pass(), List.of(entries));
        String raw = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        assertTrue(raw.startsWith("GCAICHT6")); assertFalse(raw.contains("workshop") || raw.contains("Morning") || raw.contains("remember"));
        List<String> seen = new ArrayList<>();
        ChatBackup.read(new ByteArrayInputStream(out.toByteArray()), pass(), new ChatBackup.Sink() {
            @Override public void chat(ChatLibrary.Summary c, String r, OpenRouterHistory h) { fail(); }
            @Override public void fact(ProjectMemory.Fact f, String room) { seen.add(f.id.charAt(0) + "|" + room + "|" + f.words + "|" + f.at + "|" + f.project); }
            @Override public void rules(String room, ProjectMemory.Rules rules) { seen.add(room + "|" + rules.write()); }
            @Override public void task(String id, AccountThings.Job one) { seen.add(id + "|" + Json.write(one.value())); }
        });
        return seen;
    }

    @Test public void whatIsRememberedAndScheduledTravelsToo() throws Exception {
        ProjectMemory.Rules rules = new ProjectMemory.Rules(false, false, "LONG", 60, false);
        // The phone's own number of the project, 7, never travels.
        ProjectMemory.Fact inside = new ProjectMemory.Fact(F, 7, "The workshop is 3 m wide é", 5), everywhere = new ProjectMemory.Fact(P, ProjectMemory.SHARED, "Uses metric", 6);
        assertEquals(List.of(R + "|" + rules.write(), "d|" + R + "|The workshop is 3 m wide é|5|0", "e||Uses metric|6|0", P + "|" + Json.write(job(R).value()), F + "|" + Json.write(job("").value())),
                things(ChatBackup.room(room(R, "folder")), ChatBackup.rules(R, rules), ChatBackup.fact(inside, R), ChatBackup.fact(everywhere, ""), ChatBackup.task(P, job(R)), ChatBackup.task(F, job(""))));
        // Nothing may belong to a project that is not there.
        for (ChatBackup.Entry lost : new ChatBackup.Entry[]{ChatBackup.rules(R, rules), ChatBackup.fact(inside, R), ChatBackup.task(P, job(R))}) assertThrows(IOException.class, () -> things(lost));
        assertThrows(IOException.class, () -> things(ChatBackup.fact(everywhere, "../x"))); assertThrows(IOException.class, () -> things(ChatBackup.task("x", job(""))));
        byte[] whole = ChatBackup.task(P, job("")).plain();
        for (int size : new int[]{whole.length - 1, whole.length + 1, 1, 40}) assertThrows(IOException.class, () -> things(() -> Arrays.copyOf(whole, size)));
        String odd = new String(whole, StandardCharsets.ISO_8859_1).replace("WEEKLY", "HOURLY");
        assertThrows(IOException.class, () -> things(() -> odd.getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test public void aFactComesBackOnlyWhereItAddsSomething() {
        List<ProjectMemory.Fact> here = new ArrayList<>();
        here.add(new ProjectMemory.Fact(F, 7, "The workshop is 3 m wide.", 5));
        assertEquals("the same one", ProjectMemory.Back.HERE, ProjectMemory.back(here, new ProjectMemory.Fact(F, 7, "Changed here since", 5)));
        assertEquals("the same words", ProjectMemory.Back.HERE, ProjectMemory.back(here, new ProjectMemory.Fact(P, 7, "the workshop is 3 m wide", 5)));
        assertEquals("another project", ProjectMemory.Back.ADD, ProjectMemory.back(here, new ProjectMemory.Fact(P, 8, "the workshop is 3 m wide", 5)));
        for (int i = 1; i < ProjectMemory.MOST; i++) here.add(new ProjectMemory.Fact(String.format("%032x", i), 7, "Fact " + i, 5));
        assertEquals("nothing is pushed out", ProjectMemory.Back.FULL, ProjectMemory.back(here, new ProjectMemory.Fact(P, 7, "One more", 5)));
        assertEquals(ProjectMemory.Back.ADD, ProjectMemory.back(here, new ProjectMemory.Fact(P, ProjectMemory.SHARED, "One more", 5)));
    }
}
