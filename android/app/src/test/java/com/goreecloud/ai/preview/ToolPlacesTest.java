package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class ToolPlacesTest {
    private static Set<Long> of(long... all) { Set<Long> set = new HashSet<>(); for (long one : all) set.add(one); return set; }
    private static ToolPlaces read(String kept, long... here) { return ToolPlaces.read(kept, of(here)); }

    @Test public void everythingIsOffUntilItIsTurnedOnForThatPlace() {
        ToolPlaces none = ToolPlaces.NOWHERE;
        assertFalse(none.uses(1, 0)); assertFalse(none.uses(1, 7)); assertTrue(none.of(1).isEmpty());
        ToolPlaces chats = none.only(1, of(0));
        assertTrue(chats.uses(1, 0)); assertFalse("a project is asked on its own", chats.uses(1, 7)); assertFalse(chats.uses(2, 0));
        ToolPlaces both = chats.turn(1, 7, true);
        assertTrue(both.uses(1, 7)); assertTrue(both.uses(1, 0)); assertFalse(both.uses(1, 8)); assertEquals(of(0, 7), both.of(1));
        // Nothing changes in the one before.
        assertFalse(chats.uses(1, 7)); assertFalse(both.turn(1, 0, false).uses(1, 0)); assertTrue(both.turn(1, 0, false).uses(1, 7));
        assertTrue(both.turn(1, 7, false).turn(1, 0, false).of(1).isEmpty());
    }

    @Test public void oneProjectNeverChangesAnother() {
        ToolPlaces all = ToolPlaces.NOWHERE.turn(1, 7, true).turn(2, 8, true).turn(1, 8, true);
        ToolPlaces off = all.turn(1, 8, false);
        assertTrue(off.uses(1, 7)); assertTrue(off.uses(2, 8)); assertFalse(off.uses(1, 8)); assertFalse(off.uses(2, 7));
    }

    @Test public void chatsStayAsTheyWereAndProjectsKeepWhatWasTurnedOnByHand() {
        // Kept by build 36: 3 was given to project 7, 7 chose 2, and 1 was on everywhere.
        ToolPlaces old = read("{\"accounts\":{\"3\":[\"7\"]},\"projects\":{\"7\":[\"2\"],\"8\":[]}}", 1, 2, 3);
        assertEquals(of(0), old.of(1)); assertEquals(of(0, 7), old.of(2)); assertEquals(of(7), old.of(3));
        assertFalse("on everywhere was nobody's choice for a project", old.uses(1, 9)); assertFalse(old.uses(3, 0)); assertFalse(old.uses(2, 8));
        // An account that was limited to no project at all stays off.
        assertTrue(read("{\"accounts\":{\"4\":[]},\"projects\":{}}", 4).of(4).isEmpty());
        // Nothing was ever chosen: chats had everything.
        assertEquals(of(0), read(null, 1).of(1)); assertFalse(read(null, 1).uses(1, 7)); assertEquals(ToolPlaces.NOWHERE, read(null));
        // What is kept now needs no list of accounts, and an account it does not know is off.
        assertEquals(old, read(old.write(), 1, 2, 3, 99)); assertFalse(read(old.write(), 99).uses(99, 0));
    }

    @Test public void whatIsGoneLeavesNoOpenDoor() {
        ToolPlaces all = ToolPlaces.NOWHERE.only(1, of(7)).only(2, of(0, 8));
        ToolPlaces next = all.keepOnly(of(1), of(8));
        assertTrue("its project is gone, so it is used nowhere", next.of(1).isEmpty()); assertFalse(next.uses(1, 0)); assertFalse(next.uses(2, 8));
        assertEquals(all, all.keepOnly(of(1, 2), of(7, 8)));
    }

    @Test public void itIsKeptAsItWasAndNeverReadAsMore() {
        ToolPlaces all = ToolPlaces.NOWHERE.only(1, of(0, 7, 9)).only(2, Collections.emptySet());
        assertEquals(all, read(all.write())); assertEquals(all.hashCode(), read(all.write()).hashCode());
        for (String odd : Arrays.asList("", "{}", "{\"accounts\":{}}", "{\"projects\":{}}", "{\"accounts\":{\"1\":7},\"projects\":{}}", "{\"accounts\":{\"x\":[]},\"projects\":{}}", "{\"on\":[]}", "{\"on\":{\"1\":7}}", "{\"on\":{\"1\":[7]}}", "[]"))
            try { read(odd, 1); fail(odd); } catch (IllegalArgumentException refused) { }
    }
}
