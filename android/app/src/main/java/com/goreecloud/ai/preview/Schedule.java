package com.goreecloud.ai.preview;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** When a question is asked by itself. Times are the clock on the wall, so nothing shifts when summer time starts or ends. */
final class Schedule {
    enum Repeat { ONCE("Once"), DAILY("Every day"), WEEKDAYS("Weekdays"), WEEKLY("Every week"), MONTHLY("Every month"); final String label; Repeat(String label) { this.label = label; } }
    final Repeat repeat;
    /** Monday is the lowest of seven bits. Only for every week. */
    final int days;
    /** The day of the month, or the last one in a shorter month. Only for every month. */
    final int day;
    /** Only for once. */
    final LocalDate date;
    final LocalTime time;

    Schedule(Repeat repeat, int days, int day, LocalDate date, LocalTime time) {
        if (repeat == null || time == null || repeat == Repeat.WEEKLY && (days < 1 || days > 127) || repeat == Repeat.MONTHLY && (day < 1 || day > 31) || repeat == Repeat.ONCE && date == null)
            throw new IllegalArgumentException("Choose when this should be asked");
        this.repeat = repeat; this.days = days; this.day = day; this.date = date; this.time = time.withSecond(0).withNano(0);
    }

    /** The first time after this moment, or null when there is none left. */
    Instant after(Instant moment, ZoneId zone) {
        LocalDate start = moment.atZone(zone).toLocalDate();
        if (repeat == Repeat.ONCE) { Instant at = at(date, zone); return at.isAfter(moment) ? at : null; }
        // The longest wait is from one month's day to the next.
        for (int ahead = 0; ahead <= 62; ahead++) {
            LocalDate on = start.plusDays(ahead);
            if (!fits(on)) continue;
            Instant at = at(on, zone);
            if (at.isAfter(moment)) return at;
        }
        throw new IllegalStateException("No next time");
    }

    private Instant at(LocalDate on, ZoneId zone) { return ZonedDateTime.of(on, time, zone).toInstant(); }

    private boolean fits(LocalDate on) {
        switch (repeat) {
            case DAILY: return true;
            case WEEKDAYS: return on.getDayOfWeek() != DayOfWeek.SATURDAY && on.getDayOfWeek() != DayOfWeek.SUNDAY;
            case WEEKLY: return (days & 1 << on.getDayOfWeek().getValue() - 1) != 0;
            case MONTHLY: return on.getDayOfMonth() == Math.min(day, YearMonth.from(on).lengthOfMonth());
            default: return on.equals(date);
        }
    }

    enum Now { NOTHING, RUN, MISSED }

    /**
     * What to do now for a task whose times were dealt with up to a moment: run it once if at least one time went by, however
     * many did, and only if the latest was not too long ago. A phone that was off for a week does not catch up on a week.
     */
    static Now check(Schedule schedule, Instant looked, Instant now, ZoneId zone, java.time.Duration late) {
        Instant latest = null, next = schedule.after(looked, zone);
        while (next != null && !next.isAfter(now)) { latest = next; next = schedule.after(next, zone); }
        return latest == null ? Now.NOTHING : latest.plus(late).isBefore(now) ? Now.MISSED : Now.RUN;
    }

    /** For the list: which days, then about what time. */
    String said(boolean wholeDay, int year) { return which(year) + ", about " + clock(wholeDay); }

    String clock(boolean wholeDay) {
        if (wholeDay) return String.format(Locale.ROOT, "%d:%02d", time.getHour(), time.getMinute());
        int hour = time.getHour() % 12 == 0 ? 12 : time.getHour() % 12;
        return hour + (time.getMinute() == 0 ? "" : String.format(Locale.ROOT, ":%02d", time.getMinute())) + (time.getHour() < 12 ? " AM" : " PM");
    }

    private String which(int year) {
        switch (repeat) {
            case DAILY: return "Every day";
            case WEEKDAYS: return "Weekdays";
            case MONTHLY: return day == 31 ? "Last day of the month" : ordinal(day) + " of the month";
            case ONCE: return date.format(DateTimeFormatter.ofPattern(date.getYear() == year ? "MMMM d" : "MMMM d, yyyy", Locale.US));
            default:
                List<DayOfWeek> on = new ArrayList<>();
                for (DayOfWeek one : DayOfWeek.values()) if ((days & 1 << one.getValue() - 1) != 0) on.add(one);
                if (on.size() == 7) return "Every day";
                StringBuilder names = new StringBuilder();
                for (DayOfWeek one : on) names.append(names.length() == 0 ? "" : ", ").append(one.getDisplayName(on.size() < 3 ? TextStyle.FULL : TextStyle.SHORT, Locale.US)).append(on.size() < 3 ? "s" : "");
                return names.toString();
        }
    }

    static String ordinal(int day) {
        String end = day % 100 >= 11 && day % 100 <= 13 ? "th" : day % 10 == 1 ? "st" : day % 10 == 2 ? "nd" : day % 10 == 3 ? "rd" : "th";
        return day + end;
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof Schedule)) return false;
        Schedule o = (Schedule) other;
        return repeat == o.repeat && days == o.days && day == o.day && java.util.Objects.equals(date, o.date) && time.equals(o.time);
    }
    @Override public int hashCode() { return java.util.Objects.hash(repeat, days, day, date, time); }
}
