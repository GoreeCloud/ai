package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Finds project icons by what people call them. It works on the phone alone, with a fixed list of words. */
final class IconFinder {
    static final class Entry {
        final String name, label, category;
        private final List<String> words;
        Entry(String name, String label, String category) {
            this.name = name; this.label = label; this.category = category; words = split(label);
        }
    }

    private static final Set<String> SMALL = new HashSet<>(Arrays.asList(
            "a an and at for from in into my of on or our the to with new old plan plans project projects stuff things".split(" ")));
    private static final int NOTHING = 9;

    private final List<Entry> icons;
    private final Map<String, Integer> places = new HashMap<>();
    private final Map<String, List<String>> topics = new HashMap<>();

    /** Each line of {@code words}: words with spaces between them, a tab, and the names of the icons they mean. */
    IconFinder(List<Entry> icons, List<String> words) {
        this.icons = icons;
        for (int i = 0; i < icons.size(); i++) places.put(icons.get(i).name, i);
        for (String line : words) {
            int tab = line.indexOf('\t');
            if (tab < 1) continue;
            for (String word : line.substring(0, tab).split(" ")) {
                List<String> meant = topics.computeIfAbsent(word, w -> new ArrayList<>());
                for (String name : line.substring(tab + 1).trim().split(" ")) if (places.containsKey(name) && !meant.contains(name)) meant.add(name);
            }
        }
    }

    static List<String> split(String text) {
        List<String> words = new ArrayList<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (!word.isEmpty()) words.add(word);
        return words;
    }

    /** The icons for a search, the best category first. Every word of the search has to fit. */
    Map<String, List<Entry>> find(String query) {
        List<String> wanted = split(query);
        Map<String, List<Entry>> found = new LinkedHashMap<>();
        if (wanted.isEmpty()) return found;
        List<Word> asked = new ArrayList<>();
        for (String word : wanted) asked.add(new Word(word));
        int[] score = new int[icons.size()];
        Map<String, Integer> best = new HashMap<>();
        List<Integer> fitting = new ArrayList<>();
        for (int i = 0; i < icons.size(); i++) {
            for (Word word : asked) score[i] = Math.max(score[i], score(icons.get(i), word));
            if (score[i] == NOTHING) continue;
            fitting.add(i);
            best.merge(icons.get(i).category, score[i], Math::min);
        }
        // Sorting keeps the order of equals, so categories and icons stay where a person knows them.
        Collections.sort(fitting, (a, b) -> Integer.compare(score[a], score[b]));
        List<String> categories = new ArrayList<>();
        for (Entry icon : icons) if (best.containsKey(icon.category) && !categories.contains(icon.category)) categories.add(icon.category);
        // The category with the most icons that are really meant comes first.
        Map<String, Integer> meant = new HashMap<>();
        for (int i : fitting) if (score[i] <= 1) meant.merge(icons.get(i).category, 1, Integer::sum);
        Collections.sort(categories, (a, b) -> {
            int more = Integer.compare(meant.getOrDefault(b, 0), meant.getOrDefault(a, 0));
            return more != 0 ? more : Integer.compare(best.get(a), best.get(b));
        });
        for (String category : categories) found.put(category, new ArrayList<>());
        for (int i : fitting) found.get(icons.get(i).category).add(icons.get(i));
        return found;
    }

    /** A word of a search with the icons it stands for, and those that a longer word with this beginning stands for. */
    private final class Word {
        final String text;
        final Set<String> meant = new HashSet<>(), begun = new HashSet<>();
        Word(String text) {
            this.text = text;
            if (topics.containsKey(text)) meant.addAll(topics.get(text));
            if (text.length() > 2) for (Map.Entry<String, List<String>> topic : topics.entrySet()) if (topic.getKey().startsWith(text)) begun.addAll(topic.getValue());
        }
    }

    private static int score(Entry icon, Word word) {
        if (icon.words.contains(word.text)) return 0;
        if (word.meant.contains(icon.name)) return 1;
        String category = icon.category.toLowerCase(Locale.ROOT);
        if (category.equals(word.text)) return 2;
        for (String part : icon.words) if (part.startsWith(word.text)) return 3;
        if (word.text.length() > 2 && (icon.label.toLowerCase(Locale.ROOT).contains(word.text) || category.contains(word.text))) return 4;
        return word.begun.contains(icon.name) ? 5 : NOTHING;
    }

    /** Icons that suit a project's name, or none when nothing does. Each word of the name gets its turn. */
    List<Entry> fits(String name, int most) {
        List<List<String>> choices = new ArrayList<>();
        for (String word : split(name)) {
            if (SMALL.contains(word)) continue;
            Set<String> own = new LinkedHashSet<>();
            for (Entry icon : icons) if (icon.words.size() == 1 && icon.words.get(0).equals(word)) own.add(icon.name);
            if (topics.containsKey(word)) own.addAll(topics.get(word));
            if (own.isEmpty()) for (Entry icon : icons) if (icon.words.contains(word)) own.add(icon.name);
            if (!own.isEmpty()) choices.add(new ArrayList<>(own));
        }
        Set<String> chosen = new LinkedHashSet<>();
        boolean more = true;
        for (int turn = 0; more && chosen.size() < most; turn++) {
            more = false;
            for (List<String> own : choices) if (turn < own.size()) { more = true; if (chosen.size() < most) chosen.add(own.get(turn)); }
        }
        List<Entry> result = new ArrayList<>();
        for (String one : chosen) result.add(icons.get(places.get(one)));
        return result;
    }
}
