package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import com.goreecloud.ai.preview.AccountSync.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** Two phones and a server that follows docs/SERVER-ACCOUNTS.md, all in memory. */
public class AccountSyncTest {
    /** The rules of the real server, without its locks. A test of its own talks to the real one. */
    static final class Store implements Server {
        static final class Row { long revision, seq; String value; String change; }
        final Map<String, Row> rows = new LinkedHashMap<>();
        final Map<String, byte[]> files = new HashMap<>();
        long newest; String epoch = "e1"; int code, page = 500, posts; boolean loseAnswer; Runnable before = () -> { };
        /** Null is an older server, which refuses a whole request with a kind it does not know. */ List<Object> kinds; int asked;
        @Override public byte[] ask(String method, String path, byte[] body) throws IOException {
            if (code != 0) throw new Refused(code, "");
            if (method.equals("POST") && body.length > 4 * 1024 * 1024) throw new Refused(413, "");
            if (method.equals("GET") && path.startsWith("/files/")) { byte[] it = files.get(path.substring(7)); if (it == null) throw new Refused(404, "missing"); return it; }
            if (method.equals("PUT")) { files.put(path.substring(7), body); return "{\"data\":{\"saved\":true}}".getBytes(StandardCharsets.UTF_8); }
            Map<String, Object> data = new LinkedHashMap<>();
            if (method.equals("GET") && path.isEmpty()) { asked++; data.put("epoch", epoch); if (kinds != null) data.put("kinds", kinds); }
            else if (method.equals("GET")) {
                Map<String, String> q = new HashMap<>(); for (String one : path.substring(path.indexOf('?') + 1).split("&")) q.put(one.split("=")[0], one.split("=")[1]);
                long after = Long.parseLong(q.get("after"));
                if (after != 0 && !epoch.equals(q.get("epoch")) || after > newest) throw new Refused(410, "start_again");
                List<Object> out = new ArrayList<>(); boolean more = false;
                List<Map.Entry<String, Row>> sorted = new ArrayList<>(rows.entrySet()); sorted.sort(Comparator.comparingLong(one -> one.getValue().seq));
                for (Map.Entry<String, Row> one : sorted) if (one.getValue().seq > after) {
                    if (out.size() == page) { more = true; break; }
                    after = one.getValue().seq;
                    Map<String, Object> record = new LinkedHashMap<>(); record.put("kind", one.getKey().split("/")[0]); record.put("id", one.getKey().split("/")[1]); record.put("revision", one.getValue().revision);
                    if (one.getValue().value == null) record.put("deleted", true); else record.put("value", Json.parse(one.getValue().value));
                    out.add(record);
                }
                data.put("epoch", epoch); data.put("records", out); data.put("next", after); data.put("more", more);
            } else {
                Map<String, Object> sent = Json.object(new String(body, StandardCharsets.UTF_8));
                if (path.equals("/files/missing")) { List<Object> no = new ArrayList<>(); for (Object sha : Json.list(sent.get("files"))) if (!files.containsKey(sha)) no.add(sha); data.put("missing", no); }
                else {
                    posts++; before.run();
                    List<Object> saved = new ArrayList<>();
                    for (Object one : Json.list(sent.get("changes"))) {
                        Map<String, Object> change = Json.object(one); Row row = rows.get(change.get("kind") + "/" + change.get("id"));
                        if (change.get("kind").equals("memory") && (kinds == null || !kinds.contains("memory"))) throw new Refused(400, "");
                        if (Long.parseLong(change.get("base").toString()) != (row == null ? 0 : row.revision)) throw new Refused(409, "conflict");
                        if (change.get("files") != null) for (Object sha : Json.list(change.get("files"))) if (!files.containsKey(sha)) throw new Refused(404, "missing");
                    }
                    for (Object one : Json.list(sent.get("changes"))) {
                        Map<String, Object> change = Json.object(one); Row row = rows.computeIfAbsent(change.get("kind") + "/" + change.get("id"), key -> new Row());
                        row.revision++; row.seq = ++newest; row.value = change.containsKey("deleted") ? null : Json.write(change.get("value"));
                        Map<String, Object> back = new LinkedHashMap<>(); back.put("kind", change.get("kind")); back.put("id", change.get("id")); back.put("revision", row.revision); saved.add(back);
                    }
                    data.put("saved", saved);
                    if (loseAnswer) { loseAnswer = false; throw new IOException("No answer"); }
                }
            }
            Map<String, Object> answer = new LinkedHashMap<>(); answer.put("data", data);
            return Json.write(answer).getBytes(StandardCharsets.UTF_8);
        }
    }

    static final class Kept implements Memory {
        long after; String epoch = ""; final Map<String, Known> known = new HashMap<>();
        public long after() { return after; } public String epoch() { return epoch; } public Map<String, Known> known() { return known; }
        public void learn(Map<String, Known> changed) { known.putAll(changed); }
        public void read(long after, String epoch) { this.after = after; this.epoch = epoch; }
        public void forget() { known.clear(); after = 0; epoch = ""; }
    }

    static final class Device implements Phone {
        final Map<String, String> things = new LinkedHashMap<>(); final Set<String> unreadable = new HashSet<>(); final Map<String, byte[]> files = new HashMap<>();
        final Set<String> ours = new HashSet<>(), full = new HashSet<>(); final Kept memory = new Kept(); final AccountSync sync; int puts;
        Device(Server server) { sync = new AccountSync(this, server, memory); }
        Device set(String key, String title) { things.put(key, "{\"title\":" + Json.quote(title) + "}"); return this; }
        String title(String key) { return things.containsKey(key) ? Json.text(Json.object(things.get(key)), "title") : null; }
        Result run() throws IOException { return sync.run(false); }
        public Snapshot now() { Snapshot all = new Snapshot(); things.forEach((key, value) -> { if (!unreadable.contains(key)) all.add(new Thing(key.split("/")[0], key.split("/")[1], value, ours.contains(key))); }); all.unreadable.addAll(unreadable); return all; }
        public Thing put(String kind, String id, Map<String, Object> value) throws Odd { if (value.containsKey("odd")) throw new Odd("New"); puts++; things.put(kind + "/" + id, Json.write(value)); return new Thing(kind, id, Json.write(value)); }
        public void remove(String kind, String id) { things.remove(kind + "/" + id); }
        public Map<String, Object> join(String kind, String id, Map<String, Object> here, Map<String, Object> there) { Map<String, Object> both = new LinkedHashMap<>(); both.put("title", there.get("title") + " + " + here.get("title")); return both; }
        public List<String> files(String kind, Map<String, Object> value) { Object sha = value.get("sha"); return sha == null ? Collections.emptyList() : Collections.singletonList((String) sha); }
        public Set<String> settle() { Set<String> no = new HashSet<>(full); no.retainAll(things.keySet()); things.keySet().removeAll(no); return no; }
        public boolean has(String sha) { return files.containsKey(sha); } public byte[] read(String sha) { return files.get(sha); } public void keep(String sha, byte[] content) { files.put(sha, content); }
    }

    private final Store server = new Store();
    private final Device one = new Device(server), two = new Device(server);
    private void both() throws IOException { assertEquals(Result.DONE, one.run()); assertEquals(Result.DONE, two.run()); assertEquals(Result.DONE, one.run()); assertEquals(one.things, two.things); }

    @Test public void aNewPhoneGetsEverythingAndNothingIsSentTwice() throws Exception {
        for (int i = 0; i < 450; i++) one.set("message/m" + i, "No. " + i);
        server.page = 100;
        both();
        assertEquals(450, two.things.size());
        assertEquals(3, server.posts);
        assertEquals("Nothing came back to the phone that sent it", 0, one.puts);
        assertEquals(Result.DONE, two.run());
        assertEquals(3, server.posts);
    }

    @Test public void changesAndDeletionsGoBothWays() throws Exception {
        one.set("chat/a", "Boat trip").set("chat/b", "Garden"); both();
        two.set("chat/a", "Boat trip in May"); two.things.remove("chat/b"); one.set("chat/c", "New"); both(); both();
        assertEquals("Boat trip in May", one.title("chat/a")); assertNull(one.title("chat/b")); assertEquals("New", two.title("chat/c"));
    }

    @Test public void whatChangedInBothPlacesIsJoinedOnce() throws Exception {
        one.set("chat/a", "Plan"); both();
        one.set("chat/a", "Plan A"); two.set("chat/a", "Plan B");
        both(); both();
        assertEquals("Plan A + Plan B", one.title("chat/a"));
        int posts = server.posts; both(); assertEquals(posts, server.posts);
    }

    @Test public void whatThisPhoneSentItselfIsNotJoinedAgain() throws Exception {
        one.set("chat/a", "Plan"); assertEquals(Result.DONE, one.run());
        one.set("chat/a", "Plan A"); assertEquals(Result.DONE, one.run());
        assertEquals("Plan A", one.title("chat/a")); assertEquals(0, one.puts); assertEquals("Plan A", Json.text(Json.object(server.rows.get("chat/a").value), "title"));
    }

    @Test public void memoryIsOnlySentToAServerThatKeepsIt() throws Exception {
        one.set("chat/a", "Plan"); both(); assertEquals("nobody asks without a reason", 0, server.asked);
        one.set("memory/m1", "Uses metric").set("chat/b", "Other");
        assertEquals(Result.DONE, one.run()); assertEquals(Result.DONE, two.run());
        assertEquals("the rest is not held up", "Other", two.title("chat/b")); assertNull(two.title("memory/m1")); assertEquals("and it stays here", "Uses metric", one.title("memory/m1"));
        assertTrue("it is not called different", one.sync.differs().isEmpty());
        // The server was updated. What waited goes there by itself.
        server.kinds = Arrays.asList("chat", "memory");
        Device later = new Device(server); later.things.putAll(one.things); later.memory.known.putAll(one.memory.known); later.memory.after = one.memory.after; later.memory.epoch = one.memory.epoch;
        assertEquals(Result.DONE, later.run()); assertEquals(Result.DONE, two.run()); assertEquals("Uses metric", two.title("memory/m1")); assertTrue(later.sync.differs().isEmpty());
        two.things.remove("memory/m1"); assertEquals(Result.DONE, new AccountSync(two, server, two.memory).run(false)); assertEquals(Result.DONE, later.run()); assertNull(later.title("memory/m1"));
    }

    @Test public void manyLargeThingsAreSentInPieces() throws Exception {
        for (int i = 0; i < 7; i++) one.set("document/d" + i, "x".repeat(AccountSync.MAX_VALUE - 100) + i);
        both(); assertEquals(7, two.things.size()); assertTrue(server.posts > 1);
    }

    @Test public void aChangeWinsOverADeletion() throws Exception {
        one.set("chat/a", "Plan").set("chat/b", "Other"); both();
        one.things.remove("chat/a"); two.set("chat/a", "Better plan"); both(); both();
        assertEquals("Better plan", one.title("chat/a"));
        two.things.remove("chat/b"); one.set("chat/b", "Other one"); both(); both();
        assertEquals("Other one", two.title("chat/b"));
    }

    @Test public void whatWasDeletedCanComeBackFromABackup() throws Exception {
        one.set("chat/a", "Plan"); both(); one.things.remove("chat/a"); both(); assertNull(two.title("chat/a"));
        one.set("chat/a", "Plan"); both(); assertEquals("Plan", two.title("chat/a"));
    }

    @Test public void aLostAnswerDoublesNothing() throws Exception {
        one.set("chat/a", "Plan"); server.loseAnswer = true;
        assertThrows(IOException.class, one::run);
        both(); assertEquals("Plan", two.title("chat/a")); assertEquals(1, server.rows.get("chat/a").revision);
    }

    @Test public void someoneFasterIsReadFirst() throws Exception {
        one.set("chat/a", "Plan"); both();
        two.set("chat/a", "Plan B"); one.set("chat/a", "Plan A");
        server.before = () -> { server.before = () -> { }; try { two.run(); } catch (IOException no) { throw new IllegalStateException(no); } };
        assertEquals(Result.DONE, one.run()); both();
        assertEquals("Plan B + Plan A", two.title("chat/a"));
    }

    @Test public void aRestoredServerGetsBackWhatItLost() throws Exception {
        one.set("chat/a", "Plan").set("chat/b", "Later"); both();
        server.rows.remove("chat/b"); server.newest = 1; server.epoch = "e2";
        both();
        assertEquals("Later", Json.text(Json.object(server.rows.get("chat/b").value), "title")); assertEquals("Plan", one.title("chat/a"));
    }

    @Test public void whatCannotBeReadIsNeitherDeletedNorReplaced() throws Exception {
        one.set("chat/a", "Plan").set("chat/b", "Other"); both();
        one.unreadable.add("chat/a"); two.set("chat/a", "Plan B"); assertEquals(Result.DONE, two.run());
        assertEquals(Result.DONE, one.run()); assertEquals("Plan", one.title("chat/a")); assertNotNull(server.rows.get("chat/a").value);
        one.unreadable.clear(); both();
        assertTrue(one.title("chat/a"), one.title("chat/a").contains("Plan B"));
    }

    @Test public void aPhoneThatSuddenlyIsEmptyDeletesNothing() throws Exception {
        for (int i = 0; i < 30; i++) one.set("chat/c" + i, "Chat " + i); both();
        one.things.clear();
        assertEquals(Result.ASK_FIRST, one.run());
        assertEquals(Result.DONE, two.run()); assertEquals(30, two.things.size());
        assertEquals("The person said that it is meant", Result.DONE, one.sync.run(true));
        assertEquals(Result.DONE, two.run()); assertTrue(two.things.isEmpty());
        for (int i = 0; i < 2; i++) one.set("chat/d" + i, "New"); both(); one.things.clear(); assertEquals("One or two may go without asking", Result.DONE, one.run());
    }

    @Test public void filesGoFirstAndAreChecked() throws Exception {
        byte[] photo = "a photo".getBytes(StandardCharsets.UTF_8); String sha = AccountSync.hex(photo);
        one.files.put(sha, photo); one.things.put("file/f", "{\"sha\":\"" + sha + "\"}"); both();
        assertArrayEquals(photo, two.files.get(sha));
        Device three = new Device(server); server.files.put(sha, "another".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, three::run); assertTrue(three.things.isEmpty()); assertTrue(three.files.isEmpty());
    }

    @Test public void everyRefusalHasItsMeaningAndLosesNothing() throws Exception {
        one.set("chat/a", "Plan");
        Object[][] all = {{401, Result.SIGN_IN}, {403, Result.NOT_ALLOWED}, {503, Result.LATER}, {429, Result.LATER}, {507, Result.FULL}, {409, Result.LATER}, {410, Result.LATER}};
        for (Object[] each : all) { server.code = (Integer) each[0]; assertEquals("" + each[0], each[1], one.run()); }
        server.code = 400; assertThrows(IOException.class, one::run);
        server.code = 0; both(); assertEquals("Plan", two.title("chat/a"));
    }

    @Test public void oneThingThatIsTooLargeDoesNotHoldUpTheRest() throws Exception {
        one.set("document/big", "x".repeat(AccountSync.MAX_VALUE)).set("chat/a", "Plan");
        assertEquals(Result.DONE, one.run()); assertEquals(Collections.singleton("document/big"), one.sync.tooLarge); assertEquals(Collections.singleton("chat/a"), server.rows.keySet());
    }

    @Test public void answersThatMakeNoSenseChangeNothing() {
        for (String bad : new String[] {"", "[]", "{\"data\":{}}", "{\"data\":{\"epoch\":\"e\",\"records\":[],\"next\":0,\"more\":true}}", "{\"data\":{\"epoch\":\"a b\",\"records\":[],\"next\":1,\"more\":false}}",
                "{\"data\":{\"epoch\":\"e\",\"records\":[{\"kind\":\"chat\",\"id\":\"a\",\"revision\":1,\"value\":7}],\"next\":1,\"more\":false}}"}) {
            Device phone = new Device((method, path, body) -> bad.getBytes(StandardCharsets.UTF_8)).set("chat/b", "Mine");
            assertThrows(bad, IOException.class, phone::run); assertEquals(1, phone.things.size()); assertEquals(0, phone.memory.after);
        }
    }

    @Test public void whatThisAppCannotUseStaysOnTheServer() throws Exception {
        one.set("chat/a", "Plan"); assertEquals(Result.DONE, one.run());
        server.rows.get("chat/a").value = "{\"title\":\"New kind\",\"odd\":true}"; server.rows.get("chat/a").revision++; server.rows.get("chat/a").seq = ++server.newest;
        assertEquals(Result.DONE, one.run()); assertEquals("what is here stays", "Plan", one.title("chat/a"));
        assertEquals(Result.DONE, two.run()); assertTrue(two.things.isEmpty());
        int posts = server.posts;
        one.things.remove("chat/a"); assertEquals(Result.DONE, one.run()); assertEquals(Result.DONE, two.run()); assertEquals("nothing is deleted or replaced there", posts, server.posts); assertNotNull(server.rows.get("chat/a").value);
    }

    @Test public void whatDoesNotFitOnAPhoneIsNotDeletedElsewhere() throws Exception {
        one.set("chat/a", "Plan").set("chat/b", "Other"); two.full.add("chat/b"); assertEquals(Result.DONE, one.run()); assertEquals(Result.DONE, two.run()); assertEquals(Result.DONE, two.run()); assertEquals(Result.DONE, one.run());
        assertNull(two.title("chat/b")); assertEquals("Other", one.title("chat/b")); assertEquals("Plan", two.title("chat/a"));
    }

    @Test public void anUntouchedExampleGivesWay() throws Exception {
        one.set("prompt/1", "Example").set("prompt/2", "Example"); both();
        one.set("prompt/1", "Mine"); one.things.remove("prompt/2"); assertEquals(Result.DONE, one.run());
        Device fresh = new Device(server); fresh.set("prompt/1", "Example").set("prompt/2", "Example"); fresh.ours.addAll(fresh.things.keySet());
        assertEquals(Result.DONE, fresh.run()); assertEquals("Mine", fresh.title("prompt/1")); assertNull(fresh.title("prompt/2")); assertEquals("Mine", Json.text(Json.object(server.rows.get("prompt/1").value), "title"));
    }

    @Test public void whenEveryChatIsGoneItAsksFirst() throws Exception {
        one.set("chat/a", "A").set("chat/b", "B").set("chat/c", "C").set("chat/d", "D"); for (int i = 0; i < 30; i++) one.set("message/m" + i, "No. " + i); both();
        for (int i = 0; i < 30; i++) one.things.remove("message/m" + i); one.things.remove("chat/a"); assertEquals("a long chat is one chat", Result.DONE, one.run());
        one.things.clear(); assertEquals(Result.ASK_FIRST, one.run()); assertNotNull(server.rows.get("chat/b").value);
        assertEquals(Result.DONE, one.sync.run(true)); assertNull(server.rows.get("chat/b").value);
    }

    @Test public void aTextIsReadOnlyWhenItIsNeeded() throws Exception {
        int[] reads = {0}; String text = "{\"title\":\"Long\"}";
        Thing later = new Thing("chat", "a", AccountSync.hex(text.getBytes(StandardCharsets.UTF_8)), () -> { reads[0]++; return text; });
        assertEquals(new Thing("chat", "a", text).mark(), later.mark()); assertEquals(0, reads[0]); assertEquals(text, later.value()); later.value(); assertEquals(1, reads[0]);
        Thing changed = new Thing("chat", "a", "old", () -> text); changed.value(); assertEquals("what is sent decides", later.mark(), changed.mark());
    }
}
