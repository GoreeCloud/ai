package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Bars and next questions in a reply. */
public class LevelsTest {
    private static final String REPLY = "**36 GB are free** on the built-in drive.\n\n```levels\nBuilt-in drive | 36 GB free | 84 | low\n| External drive | 1.2 TB free | 38% |\n```\n\n```next\n- What takes the most room?\n2. Which backups are old?\nWhat takes the most room?\n```";

    @Test public void levelsAreReadStrictly() {
        List<Levels.Level> all = Levels.read("Built-in drive | 36 GB free | 84 | low\n\n| **External** drive | 1.2 TB free | 38.5 % |");
        assertEquals(2, all.size()); assertEquals("Built-in drive", all.get(0).name); assertEquals("36 GB free", all.get(0).said); assertEquals(84f, all.get(0).full, 0); assertTrue(all.get(0).low);
        assertEquals("External drive", all.get(1).name); assertEquals(38.5f, all.get(1).full, 0); assertFalse(all.get(1).low);
        for (String bad : new String[]{"", "only words", "a | b", "a | b | 101", "a | b | -1", "a | b | x", " | b | 5", "a | b | 5 | red", "a | b | 5 | low | more", "a | b | 5\nwords", "a | b | NaN"}) assertNull(bad, Levels.read(bad));
        StringBuilder many = new StringBuilder(); for (int i = 0; i <= Levels.MOST; i++) many.append("a").append(i).append(" | b | 5\n"); assertNull(Levels.read(many.toString()));
    }

    @Test public void nextQuestionsAreFewAndPlain() {
        assertEquals(Arrays.asList("What takes the most room?", "Which backups are old?"), Levels.next(REPLY));
        assertTrue(Levels.next("What is next?").isEmpty()); assertTrue(Levels.next("```nextflow\nx\n```").isEmpty());
        assertEquals(3, Levels.next("```next\na\nb\nc\nd\n```").size());
    }

    @Test public void copyingAndReadingAloudHaveWordsOnly() {
        assertEquals("**36 GB are free** on the built-in drive.\n\n- Built-in drive: 36 GB free\n- External drive: 1.2 TB free", Levels.words(REPLY));
        String said = Spoken.plain(REPLY); assertTrue(said, said.contains("Built-in drive: 36 GB free")); assertFalse(said, said.contains("code")); assertFalse(said, said.contains("most room"));
        String code = "```python\nprint(1)\n```"; assertEquals(code, Levels.words(code));
        assertEquals("```levels\nbroken\n```", Levels.words("```levels\nbroken\n```"));
        assertEquals("36 GB are free on the built-in drive.", Made.gist(REPLY));
    }

    @Test public void theGuideShowsWhatTheAppReads() {
        java.util.regex.Matcher block = java.util.regex.Pattern.compile("(?s)```levels\\n(.*?)```").matcher(Levels.GUIDE); assertTrue(block.find()); assertEquals(2, Levels.read(block.group(1)).size());
    }
}
