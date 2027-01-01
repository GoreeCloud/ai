package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import com.goreecloud.ai.preview.SmartRouter.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class SmartRouterTest {
    private static final List<Entry> NONE = Collections.emptyList();
    private static Kind kind(String text) { return SmartRouter.kind(text, 0, null); }
    private static Entry entry(Kind kind, Level level, Outcome outcome) { return entry(kind, level, outcome, "a/b", 0.01); }
    private static Entry entry(Kind kind, Level level, Outcome outcome, String model, double cost) { return new Entry(1, kind, level, model, cost, outcome); }
    private static List<Entry> log(Object... parts) {
        List<Entry> log = new ArrayList<>();
        for (int i = 0; i < parts.length; i += 4) for (int n = 0; n < (Integer) parts[i]; n++)
            log.add(entry((Kind) parts[i + 1], (Level) parts[i + 2], (Outcome) parts[i + 3]));
        return log;
    }

    @Test public void messagesAreSortedByWhatTheyAskFor() {
        for (String text : new String[]{"what's four plus four", "Who was the U.S. president in 2014?", "How tall is Mount Everest?", "hi"}) assertEquals(text, Kind.QUICK, kind(text));
        for (String text : new String[]{"Build a one-page website for our bake sale", "create a tic tac toe game", "Can you make me an app that tracks chores?", "write a python script to rename files"})
            assertEquals(text, Kind.BUILD, kind(text));
        for (String text : new String[]{"Why does this throw an exception? ```x()```", "explain this regex", "def add(a, b):", "What is wrong with this SQL?"}) assertEquals(text, Kind.CODE, kind(text));
        for (String text : new String[]{"Write a thank-you note to my neighbor", "Translate this to Spanish: good morning", "summarize this article"}) assertEquals(text, Kind.WRITING, kind(text));
        for (String text : new String[]{"Compare a heat pump and a gas furnace", "Solve 3x + 4 = 19", "Which laptop should I buy for school?"}) assertEquals(text, Kind.THINKING, kind(text));
        for (String text : new String[]{"Can you put together a small site for our yard sale?", "make me a simple tip calculator", "design a landing page for my bakery"}) assertEquals(text, Kind.BUILD, kind(text));
        for (String text : new String[]{"fix my code", "let x = 4", "my rust program panics", "write a function that adds two numbers", "<div class=\"a\">hi</div>", "How do I undo a git commit?", "for (i) {\n x;\n}"})
            assertEquals(text, Kind.CODE, kind(text));
        assertEquals(Kind.LONG, SmartRouter.kind("What does the manual say about filters?", 40_000, null));
        assertEquals(Kind.THINKING, kind("word ".repeat(300)));
        assertEquals(Kind.LONG, kind("word ".repeat(3_000)));
    }

    @Test public void everydayWordsAreNotMistakenForCodeOrBuilding() {
        for (String text : new String[]{"Private words", "let me know what to cook", "What is the return policy at a hardware store?", "my class starts at nine", "public library hours", "private school or public school?",
                "How do I remove rust from a pan?", "Which terminal does my flight leave from?", "what is the function of the liver", "what's the zip code for Omaha", "what is the dress code", "compile a list of parks",
                "make snacks for the game", "make sure the app is closed", "make dinner after the game", "ruby earrings for mom", "exception to the rule", "import taxes on shoes", "what tool cuts tile", "I <3 you",
                "when does the bus schedule change?", "why is the sky blue?", "recommend a movie"}) assertEquals(text, Kind.QUICK, kind(text));
        for (String text : new String[]{"Make a game plan for Saturday", "make a plan for game night"}) assertEquals(text, Kind.THINKING, kind(text));
    }

    @Test public void aShortFollowUpStaysWithTheWorkItChanges() {
        assertEquals(Kind.BUILD, SmartRouter.kind("make the header blue", 0, Kind.BUILD));
        assertTrue(SmartRouter.follows("make the header blue", 0, Kind.BUILD));
        assertEquals(Kind.QUICK, SmartRouter.kind("What year is it?", 0, Kind.BUILD));
        assertFalse(SmartRouter.follows("What year is it?", 0, Kind.BUILD));
        assertFalse(SmartRouter.follows("thanks", 0, Kind.QUICK));
        assertEquals(Kind.WRITING, SmartRouter.kind("now write an email about it", 0, Kind.BUILD));
    }

    @Test public void itStartsSensiblyAndMovesUpWhenAnswersFallShort() {
        assertEquals(Level.LOW, SmartRouter.learned(Kind.QUICK, NONE).level);
        assertEquals(Level.STRONG, SmartRouter.learned(Kind.BUILD, NONE).level);
        assertEquals(Level.LOW, SmartRouter.learned(Kind.QUICK, log(1, Kind.QUICK, Level.LOW, Outcome.REPLACED)).level);
        Learned two = SmartRouter.learned(Kind.QUICK, log(2, Kind.QUICK, Level.LOW, Outcome.REPLACED));
        assertEquals(Level.MIDDLE, two.level); assertTrue(two.steppedUp);
        assertEquals("One clear no counts as much as two retries", Level.MIDDLE, SmartRouter.learned(Kind.QUICK, log(1, Kind.QUICK, Level.LOW, Outcome.DISLIKED)).level);
        assertEquals("Good answers in between forgive one", Level.LOW, SmartRouter.learned(Kind.QUICK,
                log(1, Kind.QUICK, Level.LOW, Outcome.REPLACED, 5, Kind.QUICK, Level.LOW, Outcome.KEPT, 1, Kind.QUICK, Level.LOW, Outcome.REPLACED)).level);
        assertEquals("Other kinds teach nothing about this one", Level.LOW, SmartRouter.learned(Kind.QUICK, log(9, Kind.CODE, Level.MIDDLE, Outcome.DISLIKED)).level);
        assertEquals("Never past the top", Level.STRONG, SmartRouter.learned(Kind.BUILD, log(9, Kind.BUILD, Level.STRONG, Outcome.DISLIKED)).level);
    }

    @Test public void itTriesCheaperAfterAGoodRunAndWaitsLongerWhenThatFails() {
        Learned run = SmartRouter.learned(Kind.BUILD, log(20, Kind.BUILD, Level.STRONG, Outcome.KEPT));
        assertEquals(Level.MIDDLE, run.level); assertTrue(run.tryingCheaper); assertEquals(20, run.kept);
        List<Entry> back = log(20, Kind.BUILD, Level.STRONG, Outcome.KEPT, 1, Kind.BUILD, Level.MIDDLE, Outcome.DISLIKED);
        assertEquals(Level.STRONG, SmartRouter.learned(Kind.BUILD, back).level);
        assertFalse(SmartRouter.learned(Kind.BUILD, back).tryingCheaper);
        back.addAll(log(39, Kind.BUILD, Level.STRONG, Outcome.KEPT));
        assertEquals(Level.STRONG, SmartRouter.learned(Kind.BUILD, back).level);
        back.addAll(log(1, Kind.BUILD, Level.STRONG, Outcome.KEPT));
        assertEquals(Level.MIDDLE, SmartRouter.learned(Kind.BUILD, back).level);
        assertEquals(10, SmartRouter.learned(Kind.QUICK, log(10, Kind.QUICK, Level.LOW, Outcome.KEPT)).total);
    }

    @Test public void limitsAlwaysWinAndTurnedDownModelsAreLeftOut() {
        Choice free = SmartRouter.choose("Build a website for me", 0, null, NONE, Level.STRONG, false, false, null);
        assertEquals(Level.STRONG, free.level); assertTrue(free.avoid.isEmpty() && free.why.isEmpty());
        Choice capped = SmartRouter.choose("Build a website for me", 0, null, NONE, Level.MIDDLE, false, true, null);
        assertEquals(Level.MIDDLE, capped.level); assertEquals(Arrays.asList(Why.ASKED_STRONGER, Why.CEILING), capped.why);
        Choice broke = SmartRouter.choose("Build a website for me", 0, null, NONE, Level.STRONG, true, true, null);
        assertEquals(Level.LOW, broke.level); assertTrue(broke.why.contains(Why.DAY_LIMIT));
        List<Entry> log = new ArrayList<>();
        for (String model : new String[]{"x/bad", "x/bad", "x/mixed", "x/mixed", "x/once"}) log.add(entry(Kind.QUICK, Level.LOW, Outcome.DISLIKED, model, 0));
        log.add(entry(Kind.QUICK, Level.LOW, Outcome.LIKED, "x/mixed", 0));
        assertEquals(Collections.singletonList("x/bad"), SmartRouter.avoided(Kind.QUICK, log));
        assertTrue(SmartRouter.avoided(Kind.CODE, log).isEmpty());
        assertEquals(Arrays.asList("y/last", "x/bad"), SmartRouter.choose("hello", 0, null, log, Level.STRONG, false, false, "y/last").avoid);
        for (int i = 0; i < 9; i++) for (int n = 0; n < 2; n++) log.add(entry(Kind.QUICK, Level.LOW, Outcome.DISLIKED, "z/m" + i, 0));
        assertEquals(SmartRouter.MAX_AVOID, SmartRouter.choose("hello", 0, null, log, Level.STRONG, false, false, "y/last").avoid.size());
        Choice switched = capped.switched(true);
        assertEquals(Level.LOW, switched.level); assertTrue(switched.why.contains(Why.SWITCHED) && switched.avoid.isEmpty());
    }

    @Test public void theRequestCarriesTheChoiceAndNeverLoosensItsLimits() {
        String body = new String(OpenRouterRequest.automatic("Hi", OpenRouterHistory.empty(), "", Collections.<OpenRouterRequest.Source>emptyList(),
                Level.STRONG, Arrays.asList("a/b", "~c/d-latest"), OpenRouterRequest.MAX_BUILD_TOKENS, true).body(), StandardCharsets.UTF_8);
        assertTrue(body, body.contains("\"max_tokens\":12000,\"plugins\":[{\"id\":\"auto-router\",\"cost_tier\":\"high\",\"excluded_models\":[\"a/b\",\"~c/d-latest\"]}]"));
        assertTrue(body.endsWith("\"provider\":{\"data_collection\":\"deny\",\"zdr\":true,\"max_price\":{\"prompt\":3,\"completion\":15}}}"));
        for (String bad : new String[]{"a/b\"]", "nope", "a/b,c/d"}) assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Hi", OpenRouterHistory.empty(), "",
                Collections.<OpenRouterRequest.Source>emptyList(), Level.LOW, Collections.singletonList(bad), OpenRouterRequest.MAX_OUTPUT_TOKENS, true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Hi", OpenRouterHistory.empty(), "",
                Collections.<OpenRouterRequest.Source>emptyList(), Level.LOW, Collections.<String>emptyList(), 99_999, true));
    }

    @Test public void theLogKeepsNoWordsAndSurvivesOnlyWhenWhole() throws Exception {
        List<Entry> log = new ArrayList<>();
        for (int i = 0; i < RouterLog.MAX + 20; i++) log.add(new Entry(i, Kind.CODE, Level.MIDDLE, i % 2 == 0 ? "" : "a/b", i == 519 ? 0.25 : -1, Outcome.KEPT));
        byte[] bytes = RouterLog.encode(log);
        List<Entry> read = RouterLog.decode(new ByteArrayInputStream(bytes));
        assertEquals(RouterLog.MAX, read.size());
        assertEquals(20, read.get(0).at);
        assertEquals("a/b", read.get(1).model);
        assertEquals(0.25, SmartRouter.spent(read, 0), 1e-9);
        assertEquals(0, SmartRouter.spent(read, 520), 0);
        assertArrayEquals(new int[]{0, 100, 0}, SmartRouter.counts(read, 420));
        assertThrows(IOException.class, () -> RouterLog.decode(new ByteArrayInputStream(Arrays.copyOf(bytes, bytes.length - 1))));
        assertThrows(IOException.class, () -> RouterLog.decode(new ByteArrayInputStream(Arrays.copyOf(bytes, bytes.length + 1))));
        assertThrows(IOException.class, () -> RouterLog.decode(new ByteArrayInputStream(new byte[]{9, 0, 0})));
    }

    @Test public void promptsKeepTheirRulesAndTheirBlanks() {
        assertArrayEquals(new int[]{8, 15}, PromptStore.blank("Explain [topic] to [who]"));
        assertNull(PromptStore.blank("No blanks here"));
        assertNull(PromptStore.blank("Broken [blank"));
        String uid = "a".repeat(32);
        assertEquals("Writing", new PromptStore.Prompt(uid, " Name ", "words", "Not a shelf", false).shelf);
        assertEquals("Name", new PromptStore.Prompt(uid, " Name ", "words", "Code", false).title);
        assertThrows(IllegalArgumentException.class, () -> new PromptStore.Prompt("../x", "Name", "words", "Code", false));
        assertThrows(IllegalArgumentException.class, () -> new PromptStore.Prompt(uid, "two\nlines", "words", "Code", false));
        assertThrows(IllegalArgumentException.class, () -> new PromptStore.Prompt(uid, "Name", " ", "Code", false));
    }

    @Test public void everyReplyHasRoomToThinkAndWrite() {
        for (SmartRouter.Kind kind : SmartRouter.Kind.values()) {
            assertEquals(12_000, SmartRouter.replyLimit(kind));
            assertEquals(12_000, SmartRouter.replyLimit(kind, true));
            assertEquals(12_000, SmartRouter.replyLimit(kind, false));
        }
    }
}
