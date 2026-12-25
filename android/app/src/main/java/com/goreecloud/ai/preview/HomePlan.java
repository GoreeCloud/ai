package com.goreecloud.ai.preview;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What Home says about scheduled tasks, and how it shows the names of chats. Pure rules, so that they can be tested. */
final class HomePlan {
    enum Kind { READY, PROBLEM, COMING }
    static final class Item {
        final Kind kind; final TaskStore.Task task;
        /** When it was answered or went wrong, or when it comes next. */
        final long at;
        Item(Kind kind, TaskStore.Task task, long at) { this.kind = kind; this.task = task; this.at = at; }
    }
    private static final long HOUR = 3_600_000L;
    /** Older results are found under Scheduled. */
    static final long NEW = 36 * HOUR;
    static final long AHEAD = 7 * 24 * HOUR;
    static final int MOST_READY = 3, MOST_PROBLEMS = 2, MOST_COMING = 2;

    /**
     * Answers that were not read yet, then what went wrong, then what comes next. Each task is shown once.
     * [read] is when the person last opened a chat, and [chats] are the ones that still exist.
     */
    static List<Item> next(List<TaskStore.Task> tasks, Map<String, Long> read, Set<String> chats, long now, ZoneId zone) {
        List<Item> ready = new ArrayList<>(), problems = new ArrayList<>(), coming = new ArrayList<>();
        for (TaskStore.Task task : tasks) {
            TaskStore.Result last = task.results.isEmpty() ? null : task.results.get(0);
            boolean recent = last != null && last.at <= now && now - last.at <= NEW;
            if (recent && last.state == TaskStore.State.ANSWERED && chats.contains(last.chat) && read.getOrDefault(last.chat, 0L) < last.at) {
                ready.add(new Item(Kind.READY, task, last.at));
                continue;
            }
            boolean wanted = task.on || task.schedule.repeat == Schedule.Repeat.ONCE;
            if (recent && wanted && last.state != TaskStore.State.ANSWERED && last.state != TaskStore.State.STOPPED) {
                problems.add(new Item(Kind.PROBLEM, task, last.at));
                continue;
            }
            Instant then = task.on ? task.schedule.after(Instant.ofEpochMilli(now), zone) : null;
            if (then != null && then.toEpochMilli() - now <= AHEAD) coming.add(new Item(Kind.COMING, task, then.toEpochMilli()));
        }
        ready.sort((a, b) -> Long.compare(b.at, a.at));
        problems.sort((a, b) -> Long.compare(b.at, a.at));
        coming.sort((a, b) -> Long.compare(a.at, b.at));
        List<Item> all = new ArrayList<>(ready.subList(0, Math.min(MOST_READY, ready.size())));
        all.addAll(problems.subList(0, Math.min(MOST_PROBLEMS, problems.size())));
        all.addAll(coming.subList(0, Math.min(MOST_COMING, coming.size())));
        return all;
    }

    /**
     * The name of a chat as a heading. Most names are the opening of a question, typed in a hurry and cut at a fixed length:
     * it starts with a capital and never ends in half a word. A first word with its own capitals, such as iPhone, stays as it is.
     */
    static String headline(String name) {
        String text = name;
        if (text.endsWith("\u2026")) {
            int end = text.lastIndexOf(' ');
            if (end > text.length() / 2) text = text.substring(0, end).replaceAll("[\\s,;:(-]+$", "") + "\u2026";
        }
        if (text.isEmpty()) return text;
        int stop = text.indexOf(' ');
        String first = stop < 0 ? text : text.substring(0, stop);
        int letter = text.codePointAt(0);
        if (!Character.isLowerCase(letter) || !first.equals(first.toLowerCase(java.util.Locale.ROOT)) || first.contains(".") || first.contains("/") || first.contains("@")) return text;
        return new StringBuilder().appendCodePoint(Character.toTitleCase(letter)).append(text.substring(Character.charCount(letter))).toString();
    }
}
