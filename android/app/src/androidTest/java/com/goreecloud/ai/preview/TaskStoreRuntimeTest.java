package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Scheduled tasks on real Android storage. Synthetic data only; nothing is sent. */
public final class TaskStoreRuntimeTest {
    private static final ZoneId HOME = ZoneId.of("America/Chicago");
    private static final String FIRST = "0123456789abcdef0123456789abcdef", SECOND = "fedcba9876543210fedcba9876543210", CHAT = "11112222333344445555666677778888";
    private Context context;
    @Before public void start() { context = InstrumentationRegistry.getInstrumentation().getTargetContext(); clear(); }
    @After public void clear() { context.deleteDatabase(TaskStore.DATABASE); }
    private static long at(String local) { return LocalDateTime.parse(local).atZone(HOME).toInstant().toEpochMilli(); }
    private static Schedule daily() { return new Schedule(Schedule.Repeat.DAILY, 0, 0, null, LocalTime.of(9, 0)); }

    @Test public void aTimeIsTakenOnlyOnce() {
        try (TaskStore store = new TaskStore(context)) {
            store.save(FIRST, "Dinner ideas", "Plan dinners", daily(), 7, false, true, true, at("2026-12-23T10:00"));
            TaskStore.Task seen = store.find(FIRST);
            assertEquals("Dinner ideas", seen.title); assertEquals(daily(), seen.schedule); assertEquals(7, seen.project); assertTrue(seen.on && seen.tell && !seen.fresh && !seen.asked);
            assertEquals(Instant.ofEpochMilli(at("2026-12-24T09:00")), TaskStore.next(store.list(), Instant.ofEpochMilli(at("2026-12-23T10:00")), HOME));
            assertTrue(store.take(seen, at("2026-12-24T09:01"), HOME));
            // Cut off in the middle it stays listed as stopped. Its real result takes that place.
            assertEquals(1, store.find(FIRST).results.size()); assertEquals(TaskStore.State.STOPPED, store.find(FIRST).results.get(0).state);
            store.record(FIRST, at("2026-12-24T09:01"), new TaskStore.Result(at("2026-12-24T09:02"), TaskStore.State.ANSWERED, CHAT, 0.01, null));
            assertEquals(1, store.find(FIRST).results.size()); assertEquals(TaskStore.State.ANSWERED, store.find(FIRST).results.get(0).state);
            // The same view of the task cannot be used twice, so the same time is not paid for twice.
            assertFalse(store.take(seen, at("2026-12-24T09:01"), HOME));
            assertEquals(Schedule.Now.NOTHING, Schedule.check(daily(), Instant.ofEpochMilli(store.find(FIRST).looked), Instant.ofEpochMilli(at("2026-12-24T09:02")), HOME, java.time.Duration.ofHours(6)));
        }
    }

    @Test public void turnedOffOrChangedInTheMeantimeDoesNotRun() {
        try (TaskStore store = new TaskStore(context)) {
            store.save(FIRST, "Dinner ideas", "Plan dinners", daily(), 0, false, true, true, 1_000);
            TaskStore.Task seen = store.find(FIRST);
            store.turn(FIRST, false, 1_000);
            assertFalse(store.take(seen, 2_000, HOME)); assertNull(TaskStore.next(store.list(), Instant.ofEpochMilli(3_000), HOME));
            // By hand it can run while it is off, and stays off.
            store.ask(FIRST, true); assertTrue(store.take(store.find(FIRST), 4_000, HOME));
            assertFalse(store.find(FIRST).on); assertFalse(store.find(FIRST).asked);
            store.save(FIRST, "Dinner ideas", "Plan other dinners", daily(), 0, false, true, true, 5_000);
            assertFalse(store.take(seen, 6_000, HOME));
        }
    }

    @Test public void onceEndsAndResultsAreBounded() {
        try (TaskStore store = new TaskStore(context)) {
            Schedule once = new Schedule(Schedule.Repeat.ONCE, 0, 0, LocalDate.parse("2026-12-24"), LocalTime.of(9, 0));
            store.save(FIRST, "One time", "Say hello", once, 3, true, false, true, at("2026-12-24T08:00"));
            assertTrue(store.take(store.find(FIRST), at("2026-12-24T09:00"), HOME)); assertFalse(store.find(FIRST).on);
            for (int i = 0; i < 25; i++) store.record(FIRST, 0, new TaskStore.Result(i, i == 24 ? TaskStore.State.ANSWERED : TaskStore.State.FAILED, i == 24 ? CHAT : "", 0.004, i == 24 ? null : LocalTurnController.Failure.TIMEOUT));
            TaskStore.Task done = store.find(FIRST);
            assertEquals(TaskStore.KEPT, done.results.size()); assertEquals(24, done.results.get(0).at); assertEquals(CHAT, done.chat); assertEquals(0.004, done.results.get(0).cost, 0);
            assertNull(done.results.get(0).why); assertEquals(LocalTurnController.Failure.TIMEOUT, done.results.get(1).why);
            store.leave(3); assertEquals(0, store.find(FIRST).project);
            store.remove(FIRST); store.record(FIRST, 0, new TaskStore.Result(99, TaskStore.State.FAILED, "", 0, null));
            assertTrue(store.list().isEmpty());
            store.save(FIRST, "One time", "Say hello", daily(), 0, true, false, true, 1); assertTrue("old results came back", store.find(FIRST).results.isEmpty());
        }
    }

    @Test public void capacityAndNamesAreChecked() {
        try (TaskStore store = new TaskStore(context)) {
            for (int i = 0; i < TaskStore.MAX; i++) store.save(String.format(java.util.Locale.ROOT, "%032x", i + 1), "Task " + i, "Words", daily(), 0, false, true, true, 1);
            assertThrows(IllegalArgumentException.class, () -> store.save(SECOND, "One more", "Words", daily(), 0, false, true, true, 1));
            assertThrows(IllegalArgumentException.class, () -> store.save(SECOND, "Two\nlines", "Words", daily(), 0, false, true, true, 1));
            assertThrows(IllegalArgumentException.class, () -> store.save(SECOND, "Name", " ", daily(), 0, false, true, true, 1));
            assertEquals(TaskStore.MAX, store.list().size());
        }
    }
}
