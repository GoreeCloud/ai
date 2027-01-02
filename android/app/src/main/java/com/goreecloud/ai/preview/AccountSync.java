package com.goreecloud.ai.preview;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps one account the same on this phone and on the person's server. See docs/SERVER-ACCOUNTS.md.
 *
 * <p>It first reads what is new on the server, then sends what is new here. What changed in both places is joined and
 * never silently replaced. Stopping at any moment is safe: whatever was not remembered yet is compared again next time.
 * It knows nothing of screens, storage or the network. One at a time for each account, never on the main thread.
 */
final class AccountSync {
    static final int MAX_CHANGES = 200, MAX_BYTES = 3_000_000, MAX_VALUE = 1_000_000, ROUNDS = 5;
    /** From this many things on, losing more than half of them at once is taken for a fault of the phone and not for a wish. */
    private static final int MANY = 20;
    /** The same when every chat is gone at once. */
    private static final int FEW = 3;

    /** One thing as the app has it now. The same content always has to give the same text. */
    static final class Thing {
        interface Later { String value() throws IOException; }
        final String kind, id;
        /** The app made it by itself, and the person never changed it. It gives way to whatever the server says. */
        final boolean ours;
        private final Later later;
        private String value, mark;
        Thing(String kind, String id, String value) { this(kind, id, value, false); }
        Thing(String kind, String id, String value, boolean ours) { this.kind = kind; this.id = id; this.value = value; this.ours = ours; this.later = null; }
        /** Its text is only read when it is needed. [mark] is what {@link AccountSync#hex} gives for it. */
        Thing(String kind, String id, String mark, Later later) { this.kind = kind; this.id = id; this.mark = mark; this.later = later; this.ours = false; }
        String key() { return kind + "/" + id; }
        String value() throws IOException {
            // It may have changed since the mark was made. What is sent decides.
            if (value == null) { value = later.value(); mark = null; }
            return value;
        }
        String mark() { if (mark == null) mark = hex(value.getBytes(StandardCharsets.UTF_8)); return mark; }
    }
    /** This app cannot use what the server has, such as something from a newer version. It stays on the server as it is. */
    static final class Odd extends IOException { Odd(String why) { super(why); } }
    /** Everything of this account, and what is there but could not be read. A private chat is in neither. */
    static final class Snapshot {
        final Map<String, Thing> things = new LinkedHashMap<>();
        final Set<String> unreadable = new HashSet<>();
        void add(Thing thing) { things.put(thing.key(), thing); }
    }

    /** The app's own storage. */
    interface Phone {
        Snapshot now() throws IOException;
        /** Keeps what the server has, and gives back the thing as the app has it afterwards. A message can come before its chat. */
        Thing put(String kind, String id, Map<String, Object> value) throws IOException;
        void remove(String kind, String id) throws IOException;
        /** Everything that was put or removed is really kept now. Gives back the keys of what could not be. */
        default Set<String> settle() throws IOException { return new HashSet<>(); }
        /** Both places changed it. Gives back what both should have. */
        Map<String, Object> join(String kind, String id, Map<String, Object> here, Map<String, Object> there) throws IOException;
        /** The SHA-256 of every file that belongs to it. They stand in the value itself, so another device finds them too. */
        List<String> files(String kind, Map<String, Object> value);
        boolean has(String sha) throws IOException;
        byte[] read(String sha) throws IOException;
        void keep(String sha, byte[] content) throws IOException;
    }

    interface Server {
        /** The body of a good answer. Anything else is {@link Refused}, or another IOException when nobody answered. */
        byte[] ask(String method, String path, byte[] body) throws IOException;
    }
    static final class Refused extends IOException {
        final int code;
        final String type;
        Refused(int code, String type) { super("The server answered " + code); this.code = code; this.type = type == null ? "" : type; }
    }

    /** What both had the last time, kept on the phone beside the account's things. */
    interface Memory {
        long after();
        String epoch();
        /** By key: the revision of the server and the mark of the thing here. */
        Map<String, Known> known();
        void learn(Map<String, Known> changed) throws IOException;
        void read(long after, String epoch) throws IOException;
        void forget() throws IOException;
    }
    static final class Known {
        /** In place of a mark: deleted in both places, still to be sent, not taken because the one here cannot be read, and not taken because this app cannot use it. */
        static final String GONE = "-", OPEN = "", WAITS = "?", ODD = "!";
        /** Whether the app should have it. */
        boolean here() { return !mark.equals(GONE) && !mark.equals(ODD); }
        final long revision;
        final String mark;
        Known(long revision, String mark) { this.revision = revision; this.mark = mark; }
    }

    /** Kinds that older servers refuse, together with everything else in the same request. They are only sent to a server that names them. */
    private static final Set<String> NEWER = java.util.Collections.singleton("memory");
    private Set<String> kinds;
    /** Whether the server keeps things of this kind. What it does not keep stays on the phone and is sent once the server can. */
    private boolean keeps(String kind) throws IOException {
        if (!NEWER.contains(kind)) return true;
        if (kinds == null) {
            Object named = json("GET", "", null).get("kinds");
            kinds = new HashSet<>();
            if (named instanceof List) for (Object one : (List<?>) named) if (one instanceof String) kinds.add((String) one);
        }
        return kinds.contains(kind);
    }

    enum Result { DONE, SIGN_IN, NOT_ALLOWED, LATER, FULL, ASK_FIRST }

    private final Phone phone;
    private final Server server;
    private final Memory memory;
    private final SecureRandom random = new SecureRandom();
    /** By key, what is larger than the server takes. It stays on the phone, and the app says so. */
    final Set<String> tooLarge = new LinkedHashSet<>();

    AccountSync(Phone phone, Server server, Memory memory) { this.phone = phone; this.server = server; this.memory = memory; }

    /** @param sure the person confirmed that most of the account was really deleted here */
    Result run(boolean sure) throws IOException {
        try {
            for (int round = 0; round < ROUNDS; round++) {
                try {
                    fetch();
                    if (!sure && lost()) return Result.ASK_FIRST;
                    send();
                    return Result.DONE;
                } catch (Refused no) {
                    // The server was restored from an older copy. Everything is compared again, and what it lost is sent.
                    if (no.code == 410) memory.forget();
                    // Someone else was faster, or a file has to be sent again. Read first, then try once more.
                    else if (no.code != 409 && !(no.code == 404 && no.type.equals("missing"))) throw no;
                }
            }
            return Result.LATER;
        } catch (Json.Bad odd) { throw new IOException("The server's answer cannot be read"); }
        catch (Refused no) {
            switch (no.code) {
                case 401: return Result.SIGN_IN;
                case 403: return Result.NOT_ALLOWED;
                case 507: return Result.FULL;
                default: if (no.code == 429 || no.code >= 500) return Result.LATER; throw no;
            }
        }
    }

    private static String mark(Thing thing) { return thing.mark(); }
    static String hex(byte[] content) {
        try {
            StringBuilder out = new StringBuilder(64);
            for (byte one : MessageDigest.getInstance("SHA-256").digest(content)) out.append(Character.forDigit(one >> 4 & 15, 16)).append(Character.forDigit(one & 15, 16));
            return out.toString();
        } catch (NoSuchAlgorithmException never) { throw new IllegalStateException(never); }
    }

    private Map<String, Object> json(String method, String path, String body) throws IOException {
        byte[] answer = server.ask(method, path, body == null ? null : body.getBytes(StandardCharsets.UTF_8));
        try { return Json.object(Json.object(new String(answer, StandardCharsets.UTF_8)).get("data")); }
        catch (IllegalArgumentException odd) { throw new IOException("The server's answer cannot be read"); }
    }
    private static long number(Object value) throws IOException {
        try { return Long.parseLong(Json.write(value)); } catch (RuntimeException odd) { throw new IOException("The server's answer cannot be read"); }
    }

    /** Reads everything on the server once more and gives back the keys of what is not the same there as here. Changes nothing. */
    Set<String> differs() throws IOException {
        Map<String, Thing> here = new HashMap<>(phone.now().things);
        Set<String> wrong = new LinkedHashSet<>();
        String epoch = null;
        for (long after = 0; ; ) {
            Map<String, Object> news = json("GET", "/changes?after=" + after + (epoch == null ? "" : "&epoch=" + epoch), null);
            if (!(news.get("epoch") instanceof String)) throw new IOException("The server's answer cannot be read");
            epoch = (String) news.get("epoch");
            for (Object one : Json.list(news.get("records"))) {
                Map<String, Object> record = Json.object(one);
                String key = Json.text(record, "kind") + "/" + Json.text(record, "id");
                Thing mine = here.remove(key);
                if (mine != null && (record.get("value") == null || !hex(Json.write(record.get("value")).getBytes(StandardCharsets.UTF_8)).equals(mark(mine)))) wrong.add(key);
            }
            long next = number(news.get("next"));
            if (!Boolean.TRUE.equals(news.get("more"))) break;
            if (next <= after) throw new IOException("The server does not move on");
            after = next;
        }
        for (Map.Entry<String, Thing> one : here.entrySet()) if (keeps(one.getValue().kind)) wrong.add(one.getKey());
        return wrong;
    }

    // What is new on the server

    private void fetch() throws IOException {
        Snapshot here = phone.now();
        Map<String, Known> again = new HashMap<>();
        for (Map.Entry<String, Known> one : memory.known().entrySet())
            if (one.getValue().mark.equals(Known.WAITS) && !here.unreadable.contains(one.getKey())) again.put(one.getKey(), new Known(0, Known.OPEN));
        if (!again.isEmpty()) { memory.learn(again); memory.read(0, memory.epoch()); }
        while (true) {
            long after = memory.after();
            Map<String, Object> news = json("GET", "/changes?after=" + after + (after == 0 ? "" : "&epoch=" + memory.epoch()), null);
            Object epoch = news.get("epoch"), more = news.get("more");
            if (!(epoch instanceof String) || !((String) epoch).matches("[A-Za-z0-9_-]{1,64}")) throw new IOException("The server's answer cannot be read");
            Map<String, Known> learned = new HashMap<>();
            for (Object one : Json.list(news.get("records"))) take(here, Json.object(one), learned);
            for (String key : phone.settle()) {
                Known known = learned.containsKey(key) ? learned.get(key) : memory.known().get(key);
                if (known != null) learned.put(key, new Known(known.revision, Known.ODD));
                here.things.remove(key);
            }
            memory.learn(learned);
            long next = number(news.get("next"));
            if (next < after || Boolean.TRUE.equals(more) && next == after) throw new IOException("The server does not move on");
            memory.read(next, (String) epoch);
            if (!Boolean.TRUE.equals(more)) return;
        }
    }

    private void take(Snapshot here, Map<String, Object> record, Map<String, Known> learned) throws IOException {
        String kind = Json.text(record, "kind"), id = Json.text(record, "id");
        // Keys are never given out again. The app hears about them in another way.
        if (kind == null || id == null || kind.equals("secret")) return;
        String key = kind + "/" + id;
        long revision = number(record.get("revision"));
        Known old = learned.containsKey(key) ? learned.get(key) : memory.known().get(key);
        if (old != null && old.revision >= revision) return;
        // It is there but cannot be read now. Nothing is written over it, and nothing about it is sent.
        if (here.unreadable.contains(key)) { learned.put(key, new Known(revision, Known.WAITS)); return; }
        Thing mine = here.things.get(key);
        boolean changed = mine != null && !mine.ours && (old == null || !mark(mine).equals(old.mark));
        if (Boolean.TRUE.equals(record.get("deleted"))) {
            // Deleted there and changed here: the change is worth more than the deletion.
            if (changed) { learned.put(key, new Known(revision, Known.OPEN)); return; }
            if (mine != null) { phone.remove(kind, id); here.things.remove(key); }
            learned.put(key, new Known(revision, Known.GONE));
            return;
        }
        Map<String, Object> theirs = Json.object(record.get("value"));
        String sent = Json.write(theirs);
        if (mine != null && mark(mine).equals(hex(sent.getBytes(StandardCharsets.UTF_8)))) { learned.put(key, new Known(revision, mark(mine))); return; }
        for (String sha : phone.files(kind, theirs)) if (!phone.has(sha)) {
            byte[] content = server.ask("GET", "/files/" + sha, null);
            if (!hex(content).equals(sha)) throw new IOException("A file arrived damaged");
            phone.keep(sha, content);
        }
        Map<String, Object> both;
        Thing now;
        boolean differs;
        try {
            both = changed ? phone.join(kind, id, Json.object(mine.value()), theirs) : theirs;
            differs = !Json.write(both).equals(sent);
            now = phone.put(kind, id, both);
        } catch (Odd strange) {
            // What is here stays here, and what is there stays there. Neither is written over the other.
            learned.put(key, new Known(revision, Known.ODD));
            here.things.remove(key);
            return;
        }
        here.add(now);
        learned.put(key, new Known(revision, differs ? Known.OPEN : mark(now)));
    }

    // What is new here

    private boolean lost() throws IOException {
        Snapshot here = phone.now();
        int missing = 0, known = 0, chats = 0, left = 0;
        for (Map.Entry<String, Known> one : memory.known().entrySet()) if (one.getValue().here()) {
            boolean gone = !here.things.containsKey(one.getKey()) && !here.unreadable.contains(one.getKey());
            // Messages go with their chat, so only chats are counted.
            if (one.getKey().startsWith("message/")) continue;
            if (one.getKey().startsWith("chat/")) { chats++; if (!gone) left++; }
            known++;
            if (gone) missing++;
        }
        return known >= MANY && missing * 2 > known || chats >= FEW && left == 0;
    }

    private void send() throws IOException {
        Snapshot here = phone.now();
        Map<String, Known> known = new HashMap<>(memory.known());
        List<String> keys = new ArrayList<>();
        tooLarge.clear();
        for (Thing one : here.things.values()) {
            Known old = known.get(one.key());
            // What this app cannot use on the server is not replaced by what is here.
            if (old != null && (mark(one).equals(old.mark) || old.mark.equals(Known.ODD))) continue;
            if (!keeps(one.kind)) continue;
            if (one.value().getBytes(StandardCharsets.UTF_8).length > MAX_VALUE) tooLarge.add(one.key()); else keys.add(one.key());
        }
        for (Map.Entry<String, Known> one : known.entrySet())
            if (one.getValue().here() && !here.things.containsKey(one.getKey()) && !here.unreadable.contains(one.getKey()) && keeps(one.getKey().substring(0, one.getKey().indexOf('/')))) keys.add(one.getKey());
        for (int at = 0; at < keys.size(); ) {
            StringBuilder body = new StringBuilder("{\"changes\":[");
            Set<String> files = new LinkedHashSet<>();
            int from = at, bytes = 0;
            for (; at < keys.size() && at - from < MAX_CHANGES; at++) {
                Thing one = here.things.get(keys.get(at));
                String change = change(keys.get(at), one, known.get(keys.get(at)), files);
                int size = change.getBytes(StandardCharsets.UTF_8).length;
                if (at > from && bytes + size > MAX_BYTES) break;
                bytes += size;
                body.append(at > from ? "," : "").append(change);
            }
            give(files);
            Map<String, Known> learned = new HashMap<>();
            for (Object saved : Json.list(json("POST", "/changes", body.append("]}").toString()).get("saved"))) {
                Map<String, Object> one = Json.object(saved);
                String key = Json.text(one, "kind") + "/" + Json.text(one, "id");
                Thing mine = here.things.get(key);
                learned.put(key, new Known(number(one.get("revision")), mine == null ? Known.GONE : mark(mine)));
            }
            memory.learn(learned);
        }
    }

    private String change(String key, Thing one, Known old, Set<String> files) throws IOException {
        byte[] fresh = new byte[12];
        random.nextBytes(fresh);
        StringBuilder mark = new StringBuilder();
        for (byte b : fresh) mark.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        int cut = key.indexOf('/');
        String head = "{\"kind\":" + Json.quote(key.substring(0, cut)) + ",\"id\":" + Json.quote(key.substring(cut + 1)) + ",\"base\":" + (old == null ? 0 : old.revision) + ",\"change\":\"" + mark + "\"";
        if (one == null) return head + ",\"deleted\":true}";
        List<String> its = phone.files(one.kind, Json.object(one.value()));
        files.addAll(its);
        return head + ",\"value\":" + one.value() + (its.isEmpty() ? "" : ",\"files\":" + Json.write(its)) + "}";
    }

    private void give(Set<String> files) throws IOException {
        List<String> all = new ArrayList<>(files);
        for (int at = 0; at < all.size(); at += 1000) {
            Map<String, Object> ask = new LinkedHashMap<>();
            ask.put("files", all.subList(at, Math.min(all.size(), at + 1000)));
            for (Object sha : Json.list(json("POST", "/files/missing", Json.write(ask)).get("missing")))
                if (sha instanceof String && files.contains(sha)) server.ask("PUT", "/files/" + sha, phone.read((String) sha));
        }
    }
}
