package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;

public final class HomePlanTest {
    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static final long NOW = LocalDateTime.of(2026, 12, 25, 12, 0).atZone(ZONE).toInstant().toEpochMilli(), HOUR = 3_600_000L;
    private int made;

    private TaskStore.Task task(String title, int hour, boolean on, TaskStore.Result... results) {
        return new TaskStore.Task(String.format("%032x", ++made), title, "Words", new Schedule(Schedule.Repeat.DAILY, 0, 0, null, LocalTime.of(hour, 0)), 0, false, true, on, false, "", 0, Arrays.asList(results));
    }
    private static TaskStore.Result result(long hoursAgo, TaskStore.State state, String chat) { return new TaskStore.Result(NOW - hoursAgo * HOUR, state, chat, 0, null); }
    private static String said(List<HomePlan.Item> items) {
        StringBuilder out = new StringBuilder();
        for (HomePlan.Item one : items) out.append(one.kind).append(' ').append(one.task.title).append(", ");
        return out.toString();
    }
    private static List<HomePlan.Item> next(Map<String, Long> read, TaskStore.Task... tasks) { return HomePlan.next(Arrays.asList(tasks), read, new HashSet<>(Arrays.asList("a", "b")), NOW, ZONE); }

    @Test public void answersComeFirstThenProblemsThenWhatIsNext() {
        assertEquals("READY Summary, PROBLEM News, COMING Dinner, COMING Walk, ", said(next(Collections.emptyMap(),
            task("Walk", 18, true), task("Dinner", 16, true), task("Third", 20, true), task("News", 8, true, result(4, TaskStore.State.FAILED, "")), task("Summary", 7, true, result(5, TaskStore.State.ANSWERED, "a")))));
        HomePlan.Item dinner = next(Collections.emptyMap(), task("Dinner", 16, true)).get(0);
        assertEquals(NOW + 4 * HOUR, dinner.at);
        assertEquals(NOW + 20 * HOUR, next(Collections.emptyMap(), task("Early", 8, true)).get(0).at);
    }
    @Test public void whatWasReadIsNoLongerNew() {
        TaskStore.Task task = task("Summary", 7, true, result(5, TaskStore.State.ANSWERED, "a"));
        assertEquals("READY Summary, ", said(next(Collections.singletonMap("a", NOW - 6 * HOUR), task)));
        assertEquals("COMING Summary, ", said(next(Collections.singletonMap("a", NOW - HOUR), task)));
    }
    @Test public void nothingIsShownThatCannotBeOpenedOrIsOldOrOff() {
        assertEquals("", said(next(Collections.emptyMap(), task("Gone", 7, false, result(5, TaskStore.State.ANSWERED, "deleted")))));
        assertEquals("", said(next(Collections.emptyMap(), task("Old", 7, false, result(40, TaskStore.State.ANSWERED, "a")))));
        assertEquals("", said(next(Collections.emptyMap(), task("Off", 7, false), task("Off after a problem", 7, false, result(1, TaskStore.State.FAILED, "")))));
        assertEquals("COMING Stopped, ", said(next(Collections.emptyMap(), task("Stopped", 7, true, result(1, TaskStore.State.STOPPED, "")))));
        assertEquals("", said(next(Collections.emptyMap())));
    }
    @Test public void onlyAFewOfEachKind() {
        List<TaskStore.Task> many = new ArrayList<>();
        for (int i = 0; i < 9; i++) { many.add(task("R" + i, 7, true, result(i + 1, TaskStore.State.ANSWERED, "a"))); many.add(task("P" + i, 7, true, result(i + 1, TaskStore.State.LIMIT, ""))); many.add(task("C" + i, 13 + i, true)); }
        assertEquals("READY R0, READY R1, READY R2, PROBLEM P0, PROBLEM P1, COMING C0, COMING C1, ", said(next(Collections.emptyMap(), many.toArray(new TaskStore.Task[0]))));
    }
    @Test public void namesReadLikeHeadings() {
        assertEquals("List all of the features and capabilities of Dropbox and\u2026", HomePlan.headline("list all of the features and capabilities of Dropbox and Goo\u2026"));
        assertEquals("What's four plus four", HomePlan.headline("what's four plus four"));
        assertEquals("Over the hills\u2026", HomePlan.headline("over the hills, an\u2026"));
        for (String same : new String[]{"", "Chat", "iPhone plans", "example.com is down", "me@example.com wrote", "src/main broke", "2 eggs", "\u00bfqu\u00e9 es?", "Averyveryverylongwordwithoutanyspaceinit\u2026"})
            assertEquals(same, HomePlan.headline(same));
        assertEquals("\u00c9t\u00e9 en France", HomePlan.headline("\u00e9t\u00e9 en France"));
    }
}
