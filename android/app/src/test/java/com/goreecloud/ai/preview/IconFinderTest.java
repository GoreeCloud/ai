package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;

public class IconFinderTest {
    private final List<IconFinder.Entry> icons = new ArrayList<>();
    private List<String> words;
    private IconFinder finder;

    @Before public void readTheRealLists() throws Exception {
        for (String line : Files.readAllLines(Paths.get("src/main/assets/project_icons.tsv"), StandardCharsets.UTF_8)) {
            String[] part = line.split("\t");
            icons.add(new IconFinder.Entry(part[0], part[1], part[2]));
        }
        words = Files.readAllLines(Paths.get("src/main/assets/project_icon_words.tsv"), StandardCharsets.UTF_8);
        finder = new IconFinder(icons, words);
    }

    private static List<String> labels(List<IconFinder.Entry> found) {
        List<String> labels = new ArrayList<>();
        for (IconFinder.Entry icon : found) labels.add(icon.label);
        return labels;
    }

    @Test public void everyWordMeansIconsThatExist() {
        Set<String> names = new HashSet<>();
        for (IconFinder.Entry icon : icons) names.add(icon.name);
        for (String line : words) {
            String[] part = line.split("\t");
            assertEquals(line, 2, part.length);
            assertEquals(line, part[0], part[0].toLowerCase());
            for (String name : part[1].split(" ")) assertTrue(line + " -> " + name, names.contains(name));
        }
    }

    @Test public void everyCategoryIsWellFilledAndHasNoLabelTwice() {
        Map<String, Set<String>> found = new java.util.LinkedHashMap<>();
        for (IconFinder.Entry icon : icons)
            assertTrue(icon.category + ": " + icon.label, found.computeIfAbsent(icon.category, c -> new HashSet<>()).add(icon.label.toLowerCase()));
        assertEquals(32, found.size());
        for (Map.Entry<String, Set<String>> category : found.entrySet()) assertTrue(category.getKey(), category.getValue().size() >= 15);
        for (String category : new String[] {"Money", "Tech", "Work", "Home"}) assertTrue(category, found.get(category).size() >= 50);
    }

    @Test public void aSearchFindsWhatPeopleMean() {
        Map<String, List<IconFinder.Entry>> car = finder.find(" Car ");
        assertEquals("Vehicles", car.keySet().iterator().next());
        List<String> vehicles = labels(car.get("Vehicles"));
        assertEquals("Car", vehicles.get(0));
        assertTrue(vehicles.contains("Fuel") && vehicles.contains("Engine"));
        assertTrue(labels(car.get("Money")).contains("Car costs"));
        // What only begins with the same letters comes after what is meant.
        assertTrue(new ArrayList<>(car.keySet()).indexOf("Tools") < new ArrayList<>(car.keySet()).indexOf("Health"));
        assertTrue(labels(finder.find("budg").get("Money")).contains("Budget"));
        assertTrue(labels(finder.find("christmas").get("Holidays")).contains("Gifts"));
    }

    @Test public void everyWordOfASearchHasToFit() {
        assertEquals(java.util.Collections.singletonList("Car wash"), labels(finder.find("car wash").get("Vehicles")));
        assertTrue(finder.find("car zzz").isEmpty());
        assertTrue(finder.find("  ,. ").isEmpty());
        assertTrue(finder.find("(").isEmpty());
        assertEquals(55, finder.find("money").get("Money").size());
    }

    @Test public void aProjectGetsIconsThatSuitItsName() {
        List<String> kitchen = labels(finder.fits("Kitchen remodel", 6));
        assertEquals(6, kitchen.size());
        assertTrue(kitchen.toString(), kitchen.contains("Oven") && kitchen.contains("Toolbox"));
        assertEquals(6, new HashSet<>(kitchen).size());
        assertEquals("Budget", labels(finder.fits("Our new budget", 6)).get(0));
        assertTrue(finder.fits("", 6).isEmpty());
        assertTrue(finder.fits("The new project", 6).isEmpty());
        assertTrue(finder.fits("Xyzzy", 6).isEmpty());
        assertTrue(labels(finder.fits("Ausflug in die Türkei travel", 6)).contains("Flight"));
    }
}
