package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import org.junit.Test;

public final class WidgetWordsTest {
    @Test public void moneyIsShortAndNeverRoundedToNothing() {
        assertEquals("0¢", WidgetWords.money(0));
        assertEquals("<1¢", WidgetWords.money(0.0004));
        assertEquals("6¢", WidgetWords.money(0.0612));
        assertEquals("99¢", WidgetWords.money(0.994));
        assertEquals("$1.00", WidgetWords.money(0.996));
        assertEquals("$12.35", WidgetWords.money(12.345678));
    }

    @Test public void theLimitIsSaidTheWayItIsChosen() {
        assertEquals("of 25¢", WidgetWords.limit(25));
        assertEquals("of $1", WidgetWords.limit(100));
        assertEquals("of $2.50", WidgetWords.limit(250));
        assertEquals("today", WidgetWords.limit(0));
    }

    @Test public void theEdgeFillsWithWhatWasSpent() {
        assertEquals(0, WidgetWords.share(0, 50), 0);
        assertEquals(0, WidgetWords.share(3, 0), 0);
        assertEquals(0.03f, WidgetWords.share(0.001, 50), 1e-6);
        assertEquals(0.12f, WidgetWords.share(0.06, 50), 1e-6);
        assertEquals(1, WidgetWords.share(0.9, 50), 0);
        assertEquals("No answers", WidgetWords.answers(0));
        assertEquals("1 answer", WidgetWords.answers(1));
        assertEquals("4 answers", WidgetWords.answers(4));
    }

    @Test public void theButtonStaysWholeWhateverTheTextSize() {
        assertArrayEquals(new int[]{1, 2, 2}, WidgetWords.lines(172, 1f, false, true));
        assertArrayEquals(new int[]{1, 1, 2}, WidgetWords.lines(172, 1.5f, false, true));
        assertEquals("the time gives way to the name", 0, WidgetWords.lines(170, 1.5f, true, false)[0]);
        for (int high = 110; high <= 400; high += 5) for (float scale : new float[]{.85f, 1f, 1.15f, 1.3f, 1.5f, 2f}) for (int kind = 0; kind < 4; kind++) {
            boolean small = kind % 2 == 1; int[] lines = WidgetWords.lines(high, scale, small, kind > 1);
            float used = lines[0] * 21 * scale + 2 + lines[1] * (small ? 24.5f : 28.5f) * scale + 52;
            if (lines[1] > 1) assertTrue(high + " " + scale, used <= high - (small ? 30 : 34));
        }
    }
}
