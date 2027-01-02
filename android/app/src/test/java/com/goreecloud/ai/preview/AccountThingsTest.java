package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import com.goreecloud.ai.preview.AccountThings.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import org.junit.Test;

/** What is written for the server says the same when it is read back, and chats of two phones are joined without losing a message. */
public class AccountThingsTest {
    private static final String CHAT = "c".repeat(32), PIC = "a".repeat(32), ROOM = "b".repeat(32), SHA = "0123456789abcdef".repeat(4);

    private static OpenRouterHistory say(OpenRouterHistory to, String... words) { for (int i = 0; i < words.length; i += 2) to = to.appendNext(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, words[i], words[i + 1], null)); return to; }
    private static OpenRouterHistory talk(String... words) { return say(OpenRouterHistory.empty(), words); }
    private static String said(OpenRouterHistory all) { StringBuilder out = new StringBuilder(); for (OpenRouterHistory.Exchange one : all.exchanges()) out.append(one.prompt).append(one.cut ? "+" : "").append(' '); return out.toString().trim(); }
    /** As the server gives it back: read from text again. */
    private static Map<String, Object> sent(Map<String, Object> value) { return Json.object(Json.write(value)); }
    private static String text(Map<String, Object> value) { return Json.write(value); }
    private interface Step { void go() throws Exception; }
    private static void odd(Step step) throws Exception { try { step.go(); } catch (AccountSync.Odd right) { return; } fail("Was taken"); }

    private static OpenRouterHistory full() {
        List<Attachment> given = Arrays.asList(new Attachment(PIC, "Boat \"one\".jpg", Attachment.PICTURE, 5000, 800, 600), new Attachment("d".repeat(32), "list.txt", "txt", 40, 0, 0));
        List<ToolUse> used = Collections.singletonList(new ToolUse("Home", "lights", ToolUse.Outcome.ONCE, "{\"on\":true}", "done \u2713", true, 1_800_000_000_000L));
        return OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "What is this?\n\ud83d\udea4", "A boat.", null),
            new OpenRouterRun("google/gemini-flash", 120, 40, 0.0000123, 1_500), given, used, Collections.singletonList(new Attachment("e".repeat(32), "Drawn.jpg", Attachment.PICTURE, 9000, 1024, 1024))).cut();
    }

    @Test public void aMessageSaysTheSameWhenItComesBack() throws Exception {
        OpenRouterHistory chat = full(); String id = AccountThings.ids(CHAT, chat.exchanges()).get(0);
        assertTrue(id, id.matches("[A-Za-z0-9_-]{1,64}"));
        Map<String, String> shas = new HashMap<>(); shas.put(PIC, SHA); shas.put("d".repeat(32), "");
        Map<String, Object> value = new Message(CHAT, id, 7, chat.exchanges().get(0), shas).value();
        Message back = AccountThings.message(id, sent(value));
        assertEquals(text(value), text(back.value()));
        assertEquals(7, back.n); assertEquals(SHA, back.shas.get(PIC)); assertTrue(back.exchange.cut); assertEquals(0.0000123, back.exchange.run.cost, 0); assertTrue(back.exchange.used.get(0).problem);
        assertEquals(Collections.singletonList(SHA), AccountThings.files("message", sent(value)));
        assertArrayEquals(OpenRouterArchiveCodec.encode(chat), OpenRouterArchiveCodec.encode(AccountThings.history(Collections.singletonList(back.exchange))));
    }

    @Test public void aMessageThatDoesNotFitIsNotTaken() throws Exception {
        OpenRouterHistory chat = talk("Hi", "Hello"); String id = AccountThings.ids(CHAT, chat.exchanges()).get(0);
        Map<String, Object> good = new Message(CHAT, id, 1, chat.exchanges().get(0), new HashMap<>()).value();
        AccountThings.message(id, sent(good));
        for (Object[] bad : new Object[][]{{"prompt", "Other"}, {"reply", ""}, {"reply", 5}, {"n", 0}, {"n", "x"}, {"n", null}, {"chat", "x"}, {"cut", 1}, {"given", "x"}, {"used", Collections.singletonList("x")}, {"run", "x"}}) {
            Map<String, Object> changed = sent(good); changed.put((String) bad[0], bad[1]); odd(() -> AccountThings.message(id, changed));
        }
        odd(() -> AccountThings.message(id + "x", sent(good))); odd(() -> AccountThings.message(id + "-0", sent(good)));
        AccountThings.message(id + "-1", sent(good));
        // What a newer app adds does not disturb.
        Map<String, Object> more = sent(good); more.put("mood", "good"); AccountThings.message(id, more);
    }

    @Test public void theSameWordsTwiceAreTwoMessages() {
        List<String> ids = AccountThings.ids(CHAT, talk("Hi", "Hello", "Hi", "Hello", "Hi", "Hey").exchanges());
        assertEquals(3, new HashSet<>(ids).size()); assertEquals(ids.get(0) + "-1", ids.get(1));
        assertNotEquals(ids.get(0), AccountThings.ids("d".repeat(32), talk("Hi", "Hello").exchanges()).get(0));
        assertEquals("one more does not rename the others", ids, AccountThings.ids(CHAT, talk("Hi", "Hello", "Hi", "Hello", "Hi", "Hey", "Bye", "Bye").exchanges()).subList(0, 3));
    }

    @Test public void everythingElseComesBackAsItWas() throws Exception {
        Talk chat = new Talk("Boat trip", 5, ROOM, true); assertEquals(text(chat.value()), text(AccountThings.chat(CHAT, sent(chat.value())).value()));
        ChatBackup.Room room = new ChatBackup.Room(ROOM, "Garden", "Plants", "Be brief", "", "folder", "#0E5C40", "system", Arrays.asList("one", "two"));
        assertEquals(text(AccountThings.project(room)), text(AccountThings.project(AccountThings.project(ROOM, sent(AccountThings.project(room))))));
        Page page = new Page(PIC, ROOM, "notes.md", "md", true, 12, SHA); assertEquals(text(page.value()), text(AccountThings.file(PIC, sent(page.value())).value())); assertEquals(Collections.singletonList(SHA), AccountThings.files("file", sent(page.value())));
        PromptStore.Prompt prompt = new PromptStore.Prompt(PIC, "Kind reply", "Write [message]", "Writing", true); assertEquals(text(AccountThings.prompt(prompt)), text(AccountThings.prompt(AccountThings.prompt(PIC, sent(AccountThings.prompt(prompt))))));
        DocStore.Saved doc = new DocStore.Saved(PIC, "List", "# Milk\n", 9); assertEquals(text(AccountThings.document(doc)), text(AccountThings.document(AccountThings.document(PIC, sent(AccountThings.document(doc))))));
        for (Schedule when : new Schedule[]{new Schedule(Schedule.Repeat.values()[0], 0, 0, LocalDate.of(2027, 1, 5), LocalTime.of(8, 30))}) {
            Job task = new Job("Dinner", "Plan it", when, ROOM, true, false, CHAT); assertEquals(text(task.value()), text(AccountThings.task(PIC, sent(task.value())).value()));
            assertFalse("whether it is on is not told", text(task.value()).contains("\"on\""));
        }
        Tool tool = new Tool("Home", "https://tools.example/mcp", "general"); assertEquals(text(tool.value()), text(AccountThings.tool(tool.id(), sent(tool.value())).value()));
        odd(() -> AccountThings.tool(PIC, sent(tool.value())));
        assertEquals(true, AccountThings.setting("glass", sent(AccountThings.setting(true)))); assertEquals(50, AccountThings.setting("router_day_limit", sent(AccountThings.setting(50)))); assertEquals("SMART", AccountThings.setting("router_mode", sent(AccountThings.setting("SMART"))));
        odd(() -> AccountThings.setting("glass", sent(AccountThings.setting("yes")))); odd(() -> AccountThings.setting("router_day_limit", sent(AccountThings.setting(-1)))); odd(() -> AccountThings.setting("ai_moved", sent(AccountThings.setting(true)))); odd(() -> AccountThings.setting("router_day_limit", new HashMap<>()));
    }

    @Test public void messagesOfTwoPhonesStandInOneOrder() {
        List<String> ids = AccountThings.ids(CHAT, talk("a", "1", "b", "2", "c", "3").exchanges());
        assertEquals(Arrays.asList(1L, 2L, 3L), AccountThings.places(ids, new HashMap<>()));
        Map<String, Long> known = new HashMap<>(); known.put(ids.get(0), 1L); known.put(ids.get(1), 5L);
        assertEquals(Arrays.asList(1L, 5L, 6L), AccountThings.places(ids, known));
        // Two at one place stand in the order of their IDs. One that stands the other way round moves on.
        Map<String, Long> twice = new HashMap<>(); twice.put("aa", 4L); twice.put("bb", 4L);
        assertEquals(Arrays.asList(4L, 4L), AccountThings.places(Arrays.asList("aa", "bb"), twice)); assertEquals(Arrays.asList(4L, 5L), AccountThings.places(Arrays.asList("bb", "aa"), twice));
        List<Message> left = AccountThings.together(messages(talk("a", "1", "b", "2")), Collections.singleton(ids.get(0)), new HashMap<>());
        assertEquals("what was taken away elsewhere goes", 1, left.size()); assertEquals("b", left.get(0).exchange.prompt);
        // Both used place 2. The order is the same on both phones, and nobody has to change a place.
        OpenRouterHistory one = talk("a", "1", "b", "2"), two = talk("a", "1", "x", "9", "y", "8");
        String[] orders = new String[2];
        for (int phone = 0; phone < 2; phone++) {
            OpenRouterHistory mine = phone == 0 ? one : two, theirs = phone == 0 ? two : one;
            Map<String, Message> came = new LinkedHashMap<>(); for (Message m : messages(theirs)) came.put(m.id, m);
            List<Message> all = AccountThings.together(messages(mine), new HashSet<>(), came);
            StringBuilder order = new StringBuilder(); List<String> its = new ArrayList<>(); Map<String, Long> places = new HashMap<>();
            for (Message m : all) { order.append(m.exchange.prompt).append(m.n); its.add(m.id); places.put(m.id, m.n); }
            List<Long> n = new ArrayList<>(); for (Message m : all) n.add(m.n);
            assertEquals(n, AccountThings.places(its, places));
            assertEquals("the IDs stay when they stand elsewhere", its, AccountThings.ids(CHAT, AccountThings.history(exchanges(all)).exchanges()));
            orders[phone] = order.toString();
        }
        assertEquals(orders[0], orders[1]); assertTrue(orders[0], orders[0].startsWith("a1") && orders[0].endsWith("y3"));
    }
    private static List<Message> messages(OpenRouterHistory of) { List<String> ids = AccountThings.ids(CHAT, of.exchanges()); List<Long> n = AccountThings.places(ids, new HashMap<>()); List<Message> all = new ArrayList<>(); for (int i = 0; i < ids.size(); i++) all.add(new Message(CHAT, ids.get(i), n.get(i), of.exchanges().get(i), new HashMap<>())); return all; }
    private static List<OpenRouterHistory.Exchange> exchanges(List<Message> of) { List<OpenRouterHistory.Exchange> all = new ArrayList<>(); for (Message one : of) all.add(one.exchange); return all; }

    @Test public void savingAnOpenChatKeepsWhatCameFromElsewhere() {
        OpenRouterHistory before = talk("a", "1", "b", "2");
        assertEquals("a b x c", said(AccountThings.merged(CHAT, before, say(before, "x", "9"), say(before, "c", "3"))));
        assertEquals("asked again", "a x b", said(AccountThings.merged(CHAT, before, say(before, "x", "9"), say(before.withoutLatest(), "b", "other"))));
        assertEquals("taken away elsewhere", "b c", said(AccountThings.merged(CHAT, before, talk("b", "2"), say(before, "c", "3"))));
        assertEquals("goes on", "a b+ x c", said(AccountThings.merged(CHAT, before, say(before, "x", "9"), say(before.cut(), "c", "3"))));
        assertEquals("the same twice", "a b c", said(AccountThings.merged(CHAT, before, say(before, "c", "3"), say(before, "c", "3"))));
        OpenRouterHistory large = OpenRouterHistory.empty(); for (int i = 0; i < OpenRouterHistory.MAX_EXCHANGES - 1; i++) large = say(large, "q" + i, "r");
        assertNull("too much for one chat", AccountThings.merged(CHAT, large, say(large, "x", "1"), say(large, "y", "1")));
    }

    @Test public void whatChangedInBothPlacesIsNotLost() throws Exception {
        assertEquals("{\"title\":\"New\",\"updated\":9,\"pinned\":true}", text(AccountThings.joinChat(new Talk("New", 9, "", true).value(), sent(new Talk("Old", 5, ROOM, false).value()))));
        assertEquals("{\"title\":\"Old\",\"updated\":5,\"project\":\"" + ROOM + "\"}", text(AccountThings.joinChat(new Talk("New", 4, "", true).value(), sent(new Talk("Old", 5, ROOM, false).value()))));
        Map<String, Object> here = AccountThings.project(new ChatBackup.Room(ROOM, "Garden", "", "Be brief", "", "folder", "#0E5C40", "system", Arrays.asList("one", "mine")));
        Map<String, Object> there = sent(AccountThings.project(new ChatBackup.Room(ROOM, "Garden 2", "", "Be long", "", "folder", "#0E5C40", "system", Collections.singletonList("one"))));
        ChatBackup.Room both = AccountThings.project(ROOM, sent(AccountThings.joinProject(here, there)));
        assertEquals("Garden 2", both.name); assertEquals("Be long", both.instructions); assertEquals(Arrays.asList("one", "mine", "Be brief"), both.drafts);
        Map<String, Object> a = new HashMap<>(), b = new HashMap<>(); a.put("body", "mine"); b.put("body", "theirs");
        assertTrue(AccountThings.worthACopy("document", a, b)); assertFalse(AccountThings.worthACopy("document", a, a)); assertFalse(AccountThings.worthACopy("chat", a, b)); a.put("body", " "); assertFalse(AccountThings.worthACopy("document", a, b));
    }

    @Test public void onlyAnUntouchedExampleGivesWay() {
        String first = String.format("%032x", 1);
        assertTrue(PromptStore.original(new PromptStore.Prompt(first, "Explain it simply", "Explain [topic] so a ten-year-old would understand it. Use one everyday example.", "Family", true)));
        assertFalse(PromptStore.original(new PromptStore.Prompt(first, "Explain it simply", "Explain [topic].", "Family", true)));
        assertTrue("one of an earlier version", PromptStore.original(new PromptStore.Prompt(String.format("%032x", 10), "Find the bug", "Find what is wrong in this code, fix it, and explain in one sentence why it broke:\n[code]", "Code", false)));
        assertFalse(PromptStore.original(new PromptStore.Prompt(PIC, "Explain it simply", "Explain [topic] so a ten-year-old would understand it. Use one everyday example.", "Family", true)));
    }

    @Test public void whatIsRememberedSaysTheSameWhenItComesBack() throws Exception {
        // The phone's own number of the project, 7, never goes out.
        Note fact = new Note(new ProjectMemory.Fact(CHAT, 7, "The loft is 3 m high \u00e9", 5), ROOM), all = new Note(new ProjectMemory.Fact(PIC, 0, "Uses metric", 6), "");
        for (Note one : new Note[]{fact, all}) { Note back = AccountThings.memory(one.id, sent(one.value())); assertEquals(text(one.value()), text(back.value())); assertEquals(one.project, back.project); assertNull(back.rules); }
        assertFalse(text(fact.value()).contains("7"));
        Note rules = new Note(ROOM, new ProjectMemory.Rules(false, true, "LONG", 60, false)), again = AccountThings.memory(rules.id, sent(rules.value()));
        assertTrue(rules.id, rules.id.matches("[A-Za-z0-9_-]{1,64}")); assertEquals(rules.rules, again.rules); assertEquals(ROOM, again.project); assertNull(again.fact);
        for (Object[] bad : new Object[][]{{"words", ""}, {"words", null}, {"words", 5}, {"at", -1}, {"at", "x"}, {"project", "x"}}) { Map<String, Object> changed = sent(fact.value()); changed.put((String) bad[0], bad[1]); odd(() -> AccountThings.memory(fact.id, changed)); }
        for (Object[] bad : new Object[][]{{"remember", null}, {"here", 1}, {"reach", "FAR"}, {"minutes", 11}, {"reuse", "x"}, {"project", CHAT}, {"project", ""}}) { Map<String, Object> changed = sent(rules.value()); changed.put((String) bad[0], bad[1]); odd(() -> AccountThings.memory(rules.id, changed)); }
        odd(() -> AccountThings.memory("x", sent(fact.value())));
    }

    @Test public void twoPhonesThatDisagreeAboutMemoryRememberLess() {
        Map<String, Object> yes = new Note(ROOM, new ProjectMemory.Rules(true, false, "LONG", 60, true)).value(), no = new Note(ROOM, new ProjectMemory.Rules(false, true, "SHORT", 0, false)).value();
        for (Map<String, Object> both : Arrays.asList(AccountThings.joinMemory(sent(yes), sent(no)), AccountThings.joinMemory(sent(no), sent(yes)))) { assertEquals(false, both.get("remember")); assertEquals(true, both.get("here")); }
        assertEquals("the rest is as on the server", "SHORT", AccountThings.joinMemory(sent(yes), sent(no)).get("reach"));
        Map<String, Object> mine = new Note(new ProjectMemory.Fact(CHAT, 0, "Mine", 5), "").value(), theirs = new Note(new ProjectMemory.Fact(CHAT, 0, "Theirs", 5), "").value();
        assertEquals(text(theirs), text(AccountThings.joinMemory(sent(mine), sent(theirs)))); assertTrue(AccountThings.worthACopy("memory", sent(mine), sent(theirs))); assertFalse(AccountThings.worthACopy("memory", sent(yes), sent(no)));
    }
}
