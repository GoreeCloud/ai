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
}
