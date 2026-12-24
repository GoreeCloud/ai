package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.Test;

public class ScheduleTest {
    private static final ZoneId HOME = ZoneId.of("America/Chicago");
    private static Instant at(String local) { return LocalDateTime.parse(local).atZone(HOME).toInstant(); }
    private static String next(Schedule schedule, String from) { Instant at = schedule.after(at(from), HOME); return at == null ? null : at.atZone(HOME).toLocalDateTime().toString(); }
    private static Schedule of(Schedule.Repeat repeat, int days, int day, String time) { return new Schedule(repeat, days, day, null, LocalTime.parse(time)); }

    @Test public void findsTheNextTime() {
        assertEquals("2026-12-24T09:00", next(of(Schedule.Repeat.DAILY, 0, 0, "09:00"), "2026-12-24T08:59"));
        assertEquals("2026-12-25T09:00", next(of(Schedule.Repeat.DAILY, 0, 0, "09:00"), "2026-12-24T09:00"));
        assertEquals("2026-12-28T07:00", next(of(Schedule.Repeat.WEEKDAYS, 0, 0, "07:00"), "2026-12-25T07:00"));
        assertEquals("2026-12-27T09:00", next(of(Schedule.Repeat.WEEKLY, 64, 0, "09:00"), "2026-12-24T12:00"));
        assertEquals("2027-02-28T10:00", next(of(Schedule.Repeat.MONTHLY, 0, 31, "10:00"), "2027-01-31T10:00"));
        Schedule once = new Schedule(Schedule.Repeat.ONCE, 0, 0, LocalDate.parse("2027-01-01"), LocalTime.parse("08:00"));
        assertEquals("2027-01-01T08:00", next(once, "2026-12-24T12:00")); assertNull(next(once, "2027-01-01T08:00"));
    }

    @Test public void theClockOnTheWallCounts() {
        // Summer time starts on March 14, 2027. 2:30 does not exist that night and moves to 3:30.
        assertEquals("2027-03-14T03:30", next(of(Schedule.Repeat.DAILY, 0, 0, "02:30"), "2027-03-13T12:00"));
        assertEquals("2027-03-14T09:00", next(of(Schedule.Repeat.DAILY, 0, 0, "09:00"), "2027-03-13T09:00"));
        // It ends on November 7. The hour that comes twice is used once.
        assertEquals("2027-11-08T01:30", next(of(Schedule.Repeat.DAILY, 0, 0, "01:30"), "2027-11-07T01:30"));
    }

    @Test public void missedTimesDoNotPileUp() {
        Schedule daily = of(Schedule.Repeat.DAILY, 0, 0, "09:00"), sundays = of(Schedule.Repeat.WEEKLY, 64, 0, "09:00");
        assertEquals(Schedule.Now.RUN, Schedule.check(daily, at("2026-12-17T09:00"), at("2026-12-24T10:00"), HOME, Duration.ofHours(6)));
        assertEquals(Schedule.Now.NOTHING, Schedule.check(daily, at("2026-12-24T09:00"), at("2026-12-24T10:00"), HOME, Duration.ofHours(6)));
        assertEquals(Schedule.Now.MISSED, Schedule.check(daily, at("2026-12-23T09:00"), at("2026-12-24T15:01"), HOME, Duration.ofHours(6)));
        assertEquals(Schedule.Now.RUN, Schedule.check(daily, at("2026-12-23T09:00"), at("2026-12-24T15:00"), HOME, Duration.ofHours(6)));
        assertEquals(Schedule.Now.MISSED, Schedule.check(sundays, at("2026-12-20T08:00"), at("2026-12-24T10:00"), HOME, Duration.ofHours(6)));
        try { of(Schedule.Repeat.WEEKLY, 0, 0, "09:00"); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void saysWhenPlainly() {
        assertEquals("Sundays, about 9 AM", of(Schedule.Repeat.WEEKLY, 64, 0, "09:00").said(false, 2026));
        assertEquals("Mondays, Thursdays, about 12:30 PM", of(Schedule.Repeat.WEEKLY, 9, 0, "12:30").said(false, 2026));
        assertEquals("Mon, Wed, Fri, about 0:05", of(Schedule.Repeat.WEEKLY, 21, 0, "00:05").said(true, 2026));
        assertEquals("Every day, about 12 AM", of(Schedule.Repeat.WEEKLY, 127, 0, "00:00").said(false, 2026));
        assertEquals("1st of the month, about 9 AM", of(Schedule.Repeat.MONTHLY, 0, 1, "09:00").said(false, 2026));
        assertEquals("Last day of the month, about 9 AM", of(Schedule.Repeat.MONTHLY, 0, 31, "09:00").said(false, 2026));
        assertEquals("13th", Schedule.ordinal(13)); assertEquals("22nd", Schedule.ordinal(22)); assertEquals("11th", Schedule.ordinal(11));
        Schedule once = new Schedule(Schedule.Repeat.ONCE, 0, 0, LocalDate.parse("2027-01-02"), LocalTime.parse("08:00"));
        assertEquals("January 2, 2027, about 8 AM", once.said(false, 2026)); assertEquals("January 2, about 8 AM", once.said(false, 2027));
        assertEquals(once, new Schedule(Schedule.Repeat.ONCE, 0, 0, LocalDate.parse("2027-01-02"), LocalTime.parse("08:00:40")));
    }
}
