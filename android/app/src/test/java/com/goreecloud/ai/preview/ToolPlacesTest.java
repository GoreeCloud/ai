package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class ToolPlacesTest {
    private static Set<Long> of(long... all) { Set<Long> set = new HashSet<>(); for (long one : all) set.add(one); return set; }

    @Test public void anAccountIsForEveryChatUntilThePersonLimitsIt() {
        ToolPlaces all = ToolPlaces.EVERYWHERE;
        assertTrue(all.uses(1, 0)); assertTrue(all.uses(1, 7)); assertTrue(all.everywhere(1)); assertFalse(all.chooses(7));
        ToolPlaces work = all.account(1, of(7));
        assertFalse(work.uses(1, 0)); assertTrue(work.uses(1, 7)); assertFalse(work.uses(1, 8)); assertTrue(work.uses(2, 0));
        assertEquals(of(7), work.projectsOf(1));
        // Nothing changes in the one before.
        assertTrue(all.uses(1, 0));
        assertTrue(work.account(1, null).uses(1, 0));
    }

    @Test public void noProjectChosenMeansNowhere() {
        ToolPlaces none = ToolPlaces.EVERYWHERE.account(1, Collections.emptySet());
        assertFalse(none.uses(1, 0)); assertFalse(none.uses(1, 7)); assertFalse(none.everywhere(1));
    }

    @Test public void aProjectChoosesForItselfAndForNobodyElse() {
        ToolPlaces one = ToolPlaces.EVERYWHERE.project(7, of(2));
        assertFalse(one.uses(1, 7)); assertTrue(one.uses(2, 7)); assertTrue(one.uses(1, 8)); assertTrue(one.uses(1, 0)); assertTrue(one.chooses(7));
        // The choice of the project is the last word, both ways.
        ToolPlaces both = one.account(1, of(7)).account(2, of(8));
        assertFalse(both.uses(1, 7)); assertTrue(both.uses(2, 7)); assertFalse(both.uses(2, 0));
        assertTrue(both.project(7, null).uses(1, 7));
        assertFalse(ToolPlaces.EVERYWHERE.project(7, Collections.emptySet()).uses(1, 7));
    }

    @Test public void whatIsGoneLeavesNoOpenDoor() {
        ToolPlaces all = ToolPlaces.EVERYWHERE.account(1, of(7)).account(2, of(8)).project(7, of(1)).project(8, of(1, 2));
        ToolPlaces next = all.keepOnly(of(1), of(0, 8));
        // The project of account 1 is gone: it is used nowhere, not everywhere.
        assertFalse(next.uses(1, 0)); assertTrue(next.projectsOf(1).isEmpty()); assertFalse(next.everywhere(1));
        assertFalse(next.chooses(7)); assertFalse(next.uses(2, 8)); assertTrue(next.uses(1, 8));
        assertEquals(all, all.keepOnly(of(1, 2), of(0, 7, 8)));
    }

    @Test public void itIsKeptAsItWasAndNeverReadAsMore() {
        ToolPlaces all = ToolPlaces.EVERYWHERE.account(1, of(7, 9)).account(2, Collections.emptySet()).project(7, of(2)).project(9, Collections.emptySet());
        assertEquals(all, ToolPlaces.read(all.write())); assertEquals(all.hashCode(), ToolPlaces.read(all.write()).hashCode());
        assertEquals(ToolPlaces.EVERYWHERE, ToolPlaces.read(null));
        for (String odd : Arrays.asList("", "{}", "{\"accounts\":{}}", "{\"accounts\":{\"1\":7},\"projects\":{}}", "{\"accounts\":{\"x\":[]},\"projects\":{}}", "[]"))
            try { ToolPlaces.read(odd); fail(odd); } catch (IllegalArgumentException refused) { }
    }
}
