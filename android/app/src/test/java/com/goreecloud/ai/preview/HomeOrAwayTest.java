package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import com.goreecloud.ai.preview.HomeOrAway.Message;
import com.goreecloud.ai.preview.HomeOrAway.Reason;
import com.goreecloud.ai.preview.HomeOrAway.Server;
import com.goreecloud.ai.preview.SmartRouter.Kind;
import com.goreecloud.ai.preview.SmartRouter.Outcome;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class HomeOrAwayTest {
    private static final List<SmartRouter.Entry> NONE = Collections.emptyList();
    private static final Server SMALL = new Server("Qwen3-4B-Q4_K_M.gguf", 32_768, true, false, 0);

    private static Message plain(Kind kind) { return new Message(kind, 200, 0, false, false, false, false); }
    private static void home(Reason why, Server server, Message message, List<SmartRouter.Entry> log, boolean limit) { check(true, why, HomeOrAway.decide(server, message, log, limit)); }
    private static void away(Reason why, Server server, Message message, List<SmartRouter.Entry> log, boolean limit) { check(false, why, HomeOrAway.decide(server, message, log, limit)); }
    private static void check(boolean home, Reason why, HomeOrAway got) { assertEquals(why, got.reason); assertEquals(home, got.home); }
    private static List<SmartRouter.Entry> said(String model, Kind kind, Outcome... outcomes) {
        List<SmartRouter.Entry> log = new ArrayList<>();
        for (Outcome one : outcomes) log.add(new SmartRouter.Entry(log.size(), kind, SmartRouter.Level.LOW, model, 0, one));
        return log;
    }

    @Test public void everydayQuestionsStayHomeAndHardOnesGoOut() {
        home(Reason.ENOUGH, SMALL, plain(Kind.QUICK), NONE, false);
        home(Reason.ENOUGH, SMALL, plain(Kind.WRITING), NONE, false);
        for (Kind hard : new Kind[]{Kind.THINKING, Kind.CODE, Kind.BUILD}) away(Reason.SMALL, SMALL, plain(hard), NONE, false);
        Server large = new Server("Qwen3-32B", 32_768, true, false, 0), tiny = new Server("Qwen2.5-0.5B", 8_192, true, false, 0);
        for (Kind any : Kind.values()) home(Reason.ENOUGH, large, plain(any), NONE, false);
        for (Kind any : Kind.values()) away(Reason.SMALL, tiny, plain(any), NONE, false);
    }

    @Test public void whatTheServerCannotDoGoesOutEvenPastTheLimit() {
        for (boolean limit : new boolean[]{false, true}) {
            away(Reason.MORE, SMALL, new Message(Kind.QUICK, 200, 0, true, false, true, false), NONE, limit);
            away(Reason.TOOLS, SMALL, new Message(Kind.QUICK, 200, 0, false, true, false, false), NONE, limit);
            away(Reason.LONG, SMALL, new Message(Kind.LONG, 200, 90_000, false, false, true, false), NONE, limit);
            away(Reason.BUSY, new Server("Qwen3-4B", 32_768, false, false, 0), plain(Kind.QUICK), NONE, limit);
            away(Reason.MEMORY, new Server("Qwen3-4B", 32_768, true, true, 0), plain(Kind.QUICK), NONE, limit);
        }
    }

    @Test public void aPrivateChatAndAnEmptyPurseStayHome() {
        home(Reason.PRIVATE, SMALL, new Message(Kind.BUILD, 200, 0, false, false, true, true), said("your-server/Qwen3-4B", Kind.BUILD, Outcome.DISLIKED), false);
        home(Reason.LIMIT, SMALL, plain(Kind.BUILD), NONE, true);
    }

    @Test public void whatThePersonThoughtCountsMoreThanTheSize() {
        String mine = "your-server/Qwen3-4B";
        away(Reason.FELL_SHORT, SMALL, plain(Kind.QUICK), said(mine, Kind.QUICK, Outcome.DISLIKED), false);
        away(Reason.FELL_SHORT, SMALL, plain(Kind.QUICK), said(mine, Kind.QUICK, Outcome.REPLACED, Outcome.KEPT, Outcome.REPLACED), false);
        home(Reason.LIKED, SMALL, plain(Kind.CODE), said(mine, Kind.CODE, Outcome.LIKED), false);
        home(Reason.ENOUGH, SMALL, plain(Kind.QUICK), said(mine, Kind.QUICK, Outcome.DISLIKED, Outcome.LIKED), false);
        // Another kind, and what OpenRouter's models did, say nothing about this.
        home(Reason.ENOUGH, SMALL, plain(Kind.QUICK), said(mine, Kind.WRITING, Outcome.DISLIKED), false);
        home(Reason.ENOUGH, SMALL, plain(Kind.QUICK), said("vendor/model", Kind.QUICK, Outcome.DISLIKED, Outcome.DISLIKED), false);
        away(Reason.STRONGER, SMALL, new Message(Kind.QUICK, 200, 0, false, false, false, true), said(mine, Kind.QUICK, Outcome.LIKED), false);
    }

    @Test public void oldDislikesAreForgottenAfterTwelveMoreAnswers() {
        List<SmartRouter.Entry> log = said("your-server/m", Kind.QUICK, Outcome.DISLIKED);
        for (int i = 0; i < 11; i++) log.addAll(said("your-server/m", Kind.QUICK, Outcome.KEPT));
        assertEquals(-2, HomeOrAway.liking(Kind.QUICK, log));
        log.addAll(said("your-server/m", Kind.QUICK, Outcome.KEPT));
        assertEquals(0, HomeOrAway.liking(Kind.QUICK, log));
    }

    @Test public void aSlowServerIsNotKeptWaitingFor() {
        Server slow = new Server("Qwen3-4B", 32_768, true, false, 100);
        home(Reason.ENOUGH, slow, new Message(Kind.LONG, 1_000, 8_000, false, false, false, false), NONE, false);
        away(Reason.SLOW, slow, new Message(Kind.LONG, 1_000, 8_001, false, false, false, false), NONE, false);
        home(Reason.PRIVATE, slow, new Message(Kind.LONG, 1_000, 20_000, false, false, true, false), NONE, false);
        assertEquals("Too short to say anything", 100, HomeOrAway.pace(100, 900, 9), 0);
        assertEquals(400, HomeOrAway.pace(0, 4_000, 10), 1e-9);
        assertEquals(220, HomeOrAway.pace(100, 4_000, 10), 1e-9);
    }

    @Test public void theSizeOfAModelIsReadFromItsName() {
        Object[][] names = {{"Qwen2.5-0.5B-Instruct", 0.5}, {"qwen3_4b_q4_k_m.gguf", 4.0}, {"gemma-3-12b-it", 12.0}, {"Llama-3.3-70B", 70.0}, {"Mixtral-8x7B", 28.0}, {"Qwen3-30B-A3B", 30.0},
                {"phi-4", 4.0}, {"", 4.0}, {"model-4bit", 4.0}, {"/models/lab2b/thing", 4.0}};
        for (Object[] one : names) assertEquals((String) one[0], (double) (Double) one[1], HomeOrAway.size((String) one[0]), 1e-9);
    }

    @Test public void roomIsLeftForTheAnswer() {
        assertTrue(HomeOrAway.fits(8_192, 12_288, 6_144));
        assertFalse(HomeOrAway.fits(8_192, 12_289, 0));
        assertFalse(HomeOrAway.fits(8_192, 12_288, 6_145));
        assertTrue("A server that does not say is taken for a small one", HomeOrAway.fits(0, 12_288, 6_144) && !HomeOrAway.fits(0, 12_288, 6_145));
    }

    @Test public void onlyATellingWordCallsForATool() {
        List<String> tools = Arrays.asList("Home assistant: list_calendar_events", "Weather: getForecast", "Search the user's files");
        for (String yes : new String[]{"What is on my calendar?", "Any events tomorrow", "Forecast for Omaha"}) assertTrue(yes, HomeOrAway.mayNeed(yes, tools));
        for (String no : new String[]{"What is the capital of Peru?", "Write a list of the user names you know", "", "Search your memory for a word that rhymes with orange"}) assertFalse(no, HomeOrAway.mayNeed(no, tools));
        assertFalse(HomeOrAway.mayNeed("What is on my calendar?", Collections.emptyList()));
    }

    @Test public void homeAnswersTeachTheRouterNothingAboutPaidLevels() {
        List<SmartRouter.Entry> log = said("your-server/m", Kind.QUICK, Outcome.DISLIKED, Outcome.DISLIKED, Outcome.DISLIKED);
        assertEquals(SmartRouter.Level.LOW, SmartRouter.learned(Kind.QUICK, log).level);
        assertEquals(0, SmartRouter.learned(Kind.QUICK, log).total);
        assertTrue(SmartRouter.avoided(Kind.QUICK, log).isEmpty());
        assertArrayEquals(new int[]{0, 0, 0}, SmartRouter.counts(log, 0));
        assertEquals(3, SmartRouter.atHome(log, 0));
    }
}
