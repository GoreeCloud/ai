package com.goreecloud.ai.preview;

import com.goreecloud.ai.preview.AccountSync.Odd;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How everything in an account is written for the person's server, and read back. The same content always gives the same
 * text, so that nothing is sent twice. What only this phone knows, such as its own number of a project, never goes out:
 * projects are named by the ID that is the same everywhere. What does not fit the app's own rules is {@link Odd}: it
 * stays on the server, and nothing about it is changed.
 */
final class AccountThings {
    static final String CHAT = "chat", MESSAGE = "message", PROJECT = "project", FILE = "file", PROMPT = "prompt", DOCUMENT = "document", TASK = "task", TOOL = "tool", SETTING = "setting", MEMORY = "memory";
    /** Settings that are the same on every device of a person. What a phone spent, and what it was asked, stays with that phone. */
    static final Set<String> TEXTS = Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("router_mode", "router_level", "image_quality", "image_shape", "project_pins")));
    static final Set<String> SWITCHES = Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("interactive_answers", "glass", "finish_away", "talk_captions", "save_chats")));
    static final Set<String> NUMBERS = Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("router_day_limit", "project_pin_limit")));
    private AccountThings() {}

    private interface Reading<T> { T read(); }
    private static <T> T checked(Reading<T> reading) throws Odd {
        try { return reading.read(); } catch (RuntimeException strange) { throw new Odd("This app cannot use it"); }
    }
    private static String need(Map<String, Object> from, String name) { String text = Json.text(from, name); if (text == null) throw new IllegalArgumentException(name); return text; }
    private static String words(Map<String, Object> from, String name) { Object value = from.get(name); if (value == null) return ""; if (!(value instanceof String)) throw new IllegalArgumentException(name); return (String) value; }
    private static long number(Map<String, Object> from, String name) { Object value = from.get(name); return value == null ? 0 : Long.parseLong(Json.write(value)); }
    private static int small(Map<String, Object> from, String name) { return Math.toIntExact(number(from, name)); }
    private static boolean yes(Map<String, Object> from, String name) { Object value = from.get(name); if (value == null) return false; if (!(value instanceof Boolean)) throw new IllegalArgumentException(name); return (Boolean) value; }
    private static List<Object> list(Map<String, Object> from, String name) { Object value = from.get(name); return value == null ? Collections.emptyList() : Json.list(value); }
    private static String id(String value) { if (value == null || !value.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid ID"); return value; }
    private static String idOrNone(String value) { return value.isEmpty() ? "" : id(value); }
    private static String sha(String value) { if (!value.isEmpty() && !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid file"); return value; }

    // ---------------------------------------------------------------- Chats

    static final class Talk {
        final String title, project; final long updated; final boolean pinned, archived;
        Talk(String title, long updated, String project, boolean pinned) { this(title, updated, project, pinned, false); }
        Talk(String title, long updated, String project, boolean pinned, boolean archived) {
            String name = WorkspaceRules.text(title, ChatLibrary.MAX_TITLE_BYTES, true).trim();
            if (name.indexOf('\n') >= 0 || name.indexOf('\t') >= 0 || updated < 0) throw new IllegalArgumentException("Invalid chat");
            this.title = name; this.updated = updated; this.project = idOrNone(project); this.pinned = pinned && !archived; this.archived = archived;
        }
        Map<String, Object> value() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("title", title); out.put("updated", updated);
            if (!project.isEmpty()) out.put("project", project);
            if (pinned) out.put("pinned", true);
            if (archived) out.put("archived", true);
            return out;
        }
    }
    static Talk chat(String id, Map<String, Object> value) throws Odd { return checked(() -> { id(id); return new Talk(need(value, "title"), number(value, "updated"), words(value, "project"), yes(value, "pinned"), yes(value, "archived")); }); }

    /** One message and its answer. [n] says where it stands; two devices can use the same place, and then the ID decides. */
    static final class Message {
        final String chat, id; final long n;
        final OpenRouterHistory.Exchange exchange;
        /** The SHA-256 of what each picture or file holds, by its ID. Empty when this phone does not have it. */
        final Map<String, String> shas;
        Message(String chat, String id, long n, OpenRouterHistory.Exchange exchange, Map<String, String> shas) { this.chat = chat; this.id = id; this.n = n; this.exchange = exchange; this.shas = shas; }

        Map<String, Object> value() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("chat", chat); out.put("n", n); out.put("prompt", exchange.prompt); out.put("reply", exchange.reply);
            if (exchange.run != null) {
                Map<String, Object> run = new LinkedHashMap<>();
                run.put("model", exchange.run.model); run.put("in", exchange.run.inputTokens); run.put("out", exchange.run.outputTokens);
                // As text, because programs write the same small number in different ways.
                run.put("cost", Double.toString(exchange.run.cost)); run.put("ms", exchange.run.millis);
                if (exchange.run.mayKeep) run.put("mayKeep", true);
                out.put("run", run);
            }
            if (exchange.cut) out.put("cut", true);
            if (!exchange.given.isEmpty()) out.put("given", attachments(exchange.given, shas));
            if (!exchange.drawn.isEmpty()) out.put("drawn", attachments(exchange.drawn, shas));
            if (!exchange.used.isEmpty()) {
                List<Object> used = new ArrayList<>();
                for (ToolUse one : exchange.used) {
                    Map<String, Object> use = new LinkedHashMap<>();
                    use.put("server", one.server); use.put("tool", one.tool); use.put("outcome", one.outcome.name()); use.put("at", one.at);
                    if (!one.sent.isEmpty()) use.put("sent", one.sent);
                    if (!one.got.isEmpty()) use.put("got", one.got);
                    if (one.problem) use.put("problem", true);
                    used.add(use);
                }
                out.put("used", used);
            }
            return out;
        }
    }
    private static List<Object> attachments(List<Attachment> all, Map<String, String> shas) {
        List<Object> out = new ArrayList<>();
        for (Attachment one : all) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", one.id); a.put("name", one.name); a.put("kind", one.kind); a.put("bytes", one.bytes); a.put("wide", one.width); a.put("high", one.height);
            String sha = shas.get(one.id);
            if (sha != null && !sha.isEmpty()) a.put("sha", sha);
            out.add(a);
        }
        return out;
    }
    private static List<Attachment> described(List<Object> all, Map<String, String> shas) {
        List<Attachment> out = new ArrayList<>();
        for (Object one : all) {
            Map<String, Object> a = Json.object(one);
            Attachment made = new Attachment(need(a, "id"), need(a, "name"), need(a, "kind"), small(a, "bytes"), small(a, "wide"), small(a, "high"));
            shas.put(made.id, sha(words(a, "sha")));
            out.add(made);
        }
        return out;
    }

    /** From what was asked and answered, so the same message has the same ID on every phone. */
    private static String print(String chat, String prompt, String reply) { return chat + "-" + AccountSync.hex((chat + "\0" + prompt + "\0" + reply).getBytes(StandardCharsets.UTF_8)).substring(0, 24); }

    /** The IDs of all messages of a chat, in order. The same question with the same answer once more gets a number. */
    static List<String> ids(String chat, List<OpenRouterHistory.Exchange> all) {
        List<String> ids = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (OpenRouterHistory.Exchange one : all) { String print = print(chat, one.prompt, one.reply); int before = seen.merge(print, 1, Integer::sum) - 1; ids.add(before == 0 ? print : print + "-" + before); }
        return ids;
    }

    static Message message(String id, Map<String, Object> value) throws Odd {
        return checked(() -> {
            String chat = id(need(value, "chat")), prompt = need(value, "prompt"), reply = need(value, "reply");
            if (!id.matches(java.util.regex.Pattern.quote(print(chat, prompt, reply)) + "(-[1-9][0-9]{0,2})?")) throw new IllegalArgumentException("The name does not fit the words");
            long n = number(value, "n");
            if (n < 1 || n > 1_000_000_000L) throw new IllegalArgumentException("Invalid place");
            OpenRouterRun run = null;
            if (value.get("run") != null) {
                Map<String, Object> r = Json.object(value.get("run"));
                run = new OpenRouterRun(words(r, "model"), number(r, "in"), number(r, "out"), Double.parseDouble(need(r, "cost")), number(r, "ms"), Boolean.TRUE.equals(r.get("mayKeep")));
            }
            Map<String, String> shas = new HashMap<>();
            List<Attachment> given = described(list(value, "given"), shas), drawn = described(list(value, "drawn"), shas);
            List<ToolUse> used = new ArrayList<>();
            for (Object one : list(value, "used")) { Map<String, Object> u = Json.object(one); used.add(new ToolUse(need(u, "server"), need(u, "tool"), ToolUse.Outcome.valueOf(need(u, "outcome")), words(u, "sent"), words(u, "got"), yes(u, "problem"), number(u, "at"))); }
            if (used.size() > ToolUse.MAX) throw new IllegalArgumentException("Too many tools");
            OpenRouterHistory alone = OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, prompt, reply, null), run, given, used, drawn);
            if (yes(value, "cut")) alone = alone.cut();
            return new Message(chat, id, n, alone.exchanges().get(0), shas);
        });
    }

    /** Where each message stands. Known places stay as they are, and what is new comes after what is before it. */
    static List<Long> places(List<String> ids, Map<String, Long> known) {
        List<Long> places = new ArrayList<>();
        long last = 0; String lastId = "";
        for (String id : ids) {
            Long n = known.get(id);
            if (n == null || n < last || n == last && id.compareTo(lastId) <= 0) n = last + 1;
            places.add(n); last = n; lastId = id;
        }
        return places;
    }
    static void sort(List<Message> all) { all.sort((a, b) -> a.n != b.n ? Long.compare(a.n, b.n) : a.id.compareTo(b.id)); }

    /** What a chat holds after the server's news: some went away, some came or changed, and the rest stays. In order. */
    static List<Message> together(List<Message> stored, Set<String> gone, Map<String, Message> came) {
        List<Message> all = new ArrayList<>();
        for (Message one : stored) if (!came.containsKey(one.id) && !gone.contains(one.id)) all.add(one);
        all.addAll(came.values());
        sort(all);
        return all;
    }

    /** Null when together they are more than one chat can hold. */
    static OpenRouterHistory history(List<OpenRouterHistory.Exchange> all) {
        try {
            OpenRouterHistory made = OpenRouterHistory.empty();
            long n = 0;
            for (OpenRouterHistory.Exchange one : all) {
                made = made.append(new LocalTurnController.Snapshot(++n, LocalTurnController.Phase.COMPLETE, one.prompt, one.reply, null), one.run, one.given, one.used, one.drawn);
                if (one.cut) made = made.cut();
            }
            return made;
        } catch (IllegalArgumentException tooMuch) { return null; }
    }

    /**
     * What a chat holds after the screen saves [mine], when somebody else changed it since the screen read [before].
     * What the screen added is added, what it took away is taken away, and everything else stays. Null when it is too much.
     */
    static OpenRouterHistory merged(String chat, OpenRouterHistory before, OpenRouterHistory stored, OpenRouterHistory mine) {
        List<String> old = ids(chat, before.exchanges()), here = ids(chat, stored.exchanges()), now = ids(chat, mine.exchanges());
        Map<String, OpenRouterHistory.Exchange> was = new HashMap<>(), is = new HashMap<>();
        for (int i = 0; i < old.size(); i++) was.put(old.get(i), before.exchanges().get(i));
        for (int i = 0; i < now.size(); i++) is.put(now.get(i), mine.exchanges().get(i));
        List<OpenRouterHistory.Exchange> all = new ArrayList<>();
        for (int i = 0; i < here.size(); i++) {
            String id = here.get(i);
            if (was.containsKey(id) && !is.containsKey(id)) continue;
            // Only the mark for "goes on" can change on a finished message.
            all.add(was.containsKey(id) && was.get(id).cut != is.get(id).cut ? is.get(id) : stored.exchanges().get(i));
        }
        for (int i = 0; i < now.size(); i++) if (!was.containsKey(now.get(i)) && !here.contains(now.get(i))) all.add(mine.exchanges().get(i));
        return history(all);
    }

    // ---------------------------------------------------------------- Everything else

    static Map<String, Object> project(ChatBackup.Room one) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", one.name); out.put("glyph", one.glyph); out.put("color", one.color); out.put("theme", one.theme);
        if (!one.description.isEmpty()) out.put("description", one.description);
        if (!one.instructions.isEmpty()) out.put("instructions", one.instructions);
        if (!one.model.isEmpty()) out.put("model", one.model);
        if (!one.drafts.isEmpty()) out.put("drafts", new ArrayList<Object>(one.drafts));
        return out;
    }
    static ChatBackup.Room project(String id, Map<String, Object> value) throws Odd {
        return checked(() -> { List<String> drafts = new ArrayList<>(); for (Object one : list(value, "drafts")) drafts.add((String) one);
            return new ChatBackup.Room(id, need(value, "name"), words(value, "description"), words(value, "instructions"), words(value, "model"), need(value, "glyph"), need(value, "color"), need(value, "theme"), drafts); });
    }

    static final class Page {
        final String id, project, name, kind, sha; final boolean on; final int bytes;
        Page(String id, String project, String name, String kind, boolean on, int bytes, String sha) {
            this.id = id(id); this.project = id(project); this.name = ProjectFiles.name(name); this.kind = ProjectFiles.kind(kind); this.on = on; this.bytes = bytes; this.sha = sha(sha);
            if (bytes < 1 || bytes > FileText.MAX_TEXT || sha.isEmpty()) throw new IllegalArgumentException("Invalid file");
        }
        Map<String, Object> value() { Map<String, Object> out = new LinkedHashMap<>(); out.put("project", project); out.put("name", name); out.put("kind", kind); out.put("bytes", bytes); out.put("sha", sha); if (on) out.put("on", true); return out; }
    }
    static Page file(String id, Map<String, Object> value) throws Odd { return checked(() -> new Page(id, need(value, "project"), need(value, "name"), need(value, "kind"), yes(value, "on"), small(value, "bytes"), need(value, "sha"))); }

    static Map<String, Object> prompt(PromptStore.Prompt one) { Map<String, Object> out = new LinkedHashMap<>(); out.put("title", one.title); out.put("words", one.words); out.put("shelf", one.shelf); if (one.pinned) out.put("pinned", true); return out; }
    static PromptStore.Prompt prompt(String id, Map<String, Object> value) throws Odd { return checked(() -> new PromptStore.Prompt(id, need(value, "title"), need(value, "words"), need(value, "shelf"), yes(value, "pinned"))); }

    static Map<String, Object> document(DocStore.Saved one) { Map<String, Object> out = new LinkedHashMap<>(); out.put("title", one.title); out.put("body", one.body); out.put("updated", one.updatedAt); return out; }
    static DocStore.Saved document(String id, Map<String, Object> value) throws Odd { return checked(() -> new DocStore.Saved(id, need(value, "title"), words(value, "body"), number(value, "updated"))); }

    /** Whether a task is turned on is not told. Two phones that both ask would pay twice, so each phone is turned on by its person. */
    static final class Job {
        final String title, words, project, chat; final Schedule schedule; final boolean fresh, tell;
        Job(String title, String words, Schedule schedule, String project, boolean fresh, boolean tell, String chat) {
            // The same rules as when it is written in the app.
            TaskStore.Task good = new TaskStore.Task(ChatLibrary.IMPORTED, title, words, schedule, 0, fresh, tell, false, false, "", 0, Collections.<TaskStore.Result>emptyList());
            this.title = good.title; this.words = good.words; this.schedule = schedule; this.project = idOrNone(project); this.fresh = fresh; this.tell = tell; this.chat = idOrNone(chat);
        }
        Map<String, Object> value() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("title", title); out.put("words", words); out.put("repeat", schedule.repeat.name()); out.put("days", schedule.days); out.put("day", schedule.day);
            if (schedule.date != null) out.put("date", schedule.date.toString());
            out.put("time", schedule.time.toSecondOfDay() / 60);
            if (!project.isEmpty()) out.put("project", project);
            if (fresh) out.put("fresh", true);
            if (tell) out.put("tell", true);
            if (!chat.isEmpty()) out.put("chat", chat);
            return out;
        }
    }
    static Job job(TaskStore.Task one, String project) { return new Job(one.title, one.words, one.schedule, project, one.fresh, one.tell, one.chat); }
    static Job task(String id, Map<String, Object> value) throws Odd {
        return checked(() -> { id(id); String date = words(value, "date"); long minutes = number(value, "time");
            if (minutes < 0 || minutes >= 24 * 60) throw new IllegalArgumentException("Invalid time");
            return new Job(need(value, "title"), need(value, "words"), new Schedule(Schedule.Repeat.valueOf(need(value, "repeat")), small(value, "days"), small(value, "day"), date.isEmpty() ? null : LocalDate.parse(date), LocalTime.ofSecondOfDay(minutes * 60)),
                words(value, "project"), yes(value, "fresh"), yes(value, "tell"), words(value, "chat")); });
    }

    /** Only its name and address. Its key, and what it may do, are given on each phone again. */
    static final class Tool {
        final String label, endpoint, purpose;
        Tool(String label, String endpoint, String purpose) { this.label = McpDefinitionStore.label(label); this.endpoint = McpDefinitionStore.endpoint(endpoint); this.purpose = McpDefinitionStore.purpose(purpose); }
        String id() { return AccountSync.hex((endpoint + "\n" + label).getBytes(StandardCharsets.UTF_8)).substring(0, 32); }
        Map<String, Object> value() { Map<String, Object> out = new LinkedHashMap<>(); out.put("label", label); out.put("endpoint", endpoint); out.put("purpose", purpose); return out; }
    }
    static Tool tool(String id, Map<String, Object> value) throws Odd {
        return checked(() -> { Tool one = new Tool(need(value, "label"), need(value, "endpoint"), need(value, "purpose")); if (!one.id().equals(id)) throw new IllegalArgumentException("The name does not fit"); return one; });
    }

    /** Something a project remembers, or what was decided about its memory. One of both. [project] is empty for a fact that every chat may know. */
    static final class Note {
        private static final String RULES = "rules-";
        final String id, project; final ProjectMemory.Fact fact; final ProjectMemory.Rules rules;
        /** The number that this phone has for the project means nothing anywhere else. */
        Note(ProjectMemory.Fact fact, String project) { this.id = id(fact.id); this.project = idOrNone(project); this.fact = fact; this.rules = null; }
        Note(String project, ProjectMemory.Rules rules) { this.id = RULES + id(project); this.project = project; this.fact = null; this.rules = rules; }
        Map<String, Object> value() {
            Map<String, Object> out = new LinkedHashMap<>();
            if (!project.isEmpty()) out.put("project", project);
            if (fact != null) { out.put("words", fact.words); out.put("at", fact.at); }
            else { out.put("remember", rules.remember); out.put("here", rules.here); out.put("reach", rules.reach); out.put("minutes", rules.minutes); out.put("reuse", rules.reuse); }
            return out;
        }
    }
    static Note memory(String id, Map<String, Object> value) throws Odd {
        return checked(() -> {
            String project = words(value, "project");
            if (!id.startsWith(Note.RULES)) return new Note(new ProjectMemory.Fact(id, ProjectMemory.SHARED, need(value, "words"), number(value, "at")), project);
            if (!id.equals(Note.RULES + project)) throw new IllegalArgumentException("The name does not fit");
            for (String part : new String[]{"remember", "here", "reuse"}) if (!(value.get(part) instanceof Boolean)) throw new IllegalArgumentException(part);
            return new Note(project, new ProjectMemory.Rules(yes(value, "remember"), yes(value, "here"), need(value, "reach"), small(value, "minutes"), yes(value, "reuse")));
        });
    }

    static boolean isSetting(String name) { return TEXTS.contains(name) || SWITCHES.contains(name) || NUMBERS.contains(name); }
    static Map<String, Object> setting(Object value) { Map<String, Object> out = new LinkedHashMap<>(); out.put("is", value); return out; }
    /** A text, a Boolean or an Integer, whichever this setting is. */
    static Object setting(String name, Map<String, Object> value) throws Odd {
        return checked(() -> {
            if (TEXTS.contains(name)) return WorkspaceRules.text(need(value, "is"), 1_024, false);
            if (SWITCHES.contains(name)) { if (!(value.get("is") instanceof Boolean)) throw new IllegalArgumentException(name); return value.get("is"); }
            if (NUMBERS.contains(name)) { int n = small(value, "is"); if (value.get("is") == null || n < 0 || n > 1_000_000) throw new IllegalArgumentException(name); return n; }
            throw new IllegalArgumentException("Unknown setting");
        });
    }

    /** Every file that a thing needs, by its SHA-256. */
    static List<String> files(String kind, Map<String, Object> value) {
        List<String> all = new ArrayList<>();
        if (kind.equals(FILE)) add(value, all);
        else if (kind.equals(MESSAGE)) for (String part : new String[]{"given", "drawn"}) if (value.get(part) instanceof List) for (Object one : Json.list(value.get(part))) if (one instanceof Map) add(Json.object(one), all);
        return all;
    }
    private static void add(Map<String, Object> from, List<String> all) { String sha = Json.text(from, "sha"); if (sha != null && sha.matches("[0-9a-f]{64}") && !all.contains(sha)) all.add(sha); }

    // ---------------------------------------------------------------- Changed in both places

    /** The chat that was used last says what it is called and where it belongs. */
    static Map<String, Object> joinChat(Map<String, Object> here, Map<String, Object> there) {
        long mine = number(here, "updated"), theirs = number(there, "updated");
        return new LinkedHashMap<>(mine > theirs ? here : there);
    }
    /** The server's project, with the drafts of both. Instructions that would be lost become a draft. */
    static Map<String, Object> joinProject(Map<String, Object> here, Map<String, Object> there) {
        Map<String, Object> both = new LinkedHashMap<>(there);
        List<Object> drafts = new ArrayList<>(list(there, "drafts"));
        for (Object one : list(here, "drafts")) if (!drafts.contains(one)) drafts.add(one);
        String mine = words(here, "instructions");
        if (!mine.isEmpty() && !mine.equals(words(there, "instructions")) && !drafts.contains(mine)) drafts.add(mine);
        while (drafts.size() > WorkspaceRules.MAX_DRAFTS) drafts.remove(0);
        if (!drafts.isEmpty()) both.put("drafts", drafts);
        return both;
    }
    /** Two phones decided differently about the memory of a project: it remembers only when both want it, and keeps to itself when one of them wants that. */
    static Map<String, Object> joinMemory(Map<String, Object> here, Map<String, Object> there) {
        Map<String, Object> both = new LinkedHashMap<>(there);
        if (there.containsKey("remember") && here.containsKey("remember")) { both.put("remember", yes(here, "remember") && yes(there, "remember")); both.put("here", yes(here, "here") || yes(there, "here")); }
        return both;
    }
    /** True when the words themselves differ, so that a copy of what is here is worth keeping beside the server's. */
    static boolean worthACopy(String kind, Map<String, Object> here, Map<String, Object> there) {
        String words = kind.equals(DOCUMENT) ? "body" : kind.equals(PROMPT) || kind.equals(TASK) || kind.equals(MEMORY) ? "words" : null;
        return words != null && !words(here, words).trim().isEmpty() && !words(here, words).equals(words(there, words));
    }
}
