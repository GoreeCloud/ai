package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import org.junit.Test;

public class RoomColorsTest {
    /** Any color a person picks, or already has from an earlier version, must stay readable in both themes. */
    @Test public void everyColorStaysReadable() {
        Random random = new Random(7);
        for (int i = 0; i < 40_000; i++) {
            int color = i < RoomColors.VALUES.length ? RoomColors.parse(RoomColors.VALUES[i]) : 0xFF000000 | random.nextInt(0x1000000);
            for (boolean dark : new boolean[]{false, true}) {
                RoomColors room = new RoomColors(color, dark);
                int paper = dark ? RoomColors.NIGHT : RoomColors.WHITE, ink = dark ? RoomColors.NIGHT_INK : RoomColors.INK, soft = dark ? 0xFFA3BAAF : 0xFF50655B;
                String which = Integer.toHexString(color) + (dark ? " dark" : " light");
                assertTrue(which, RoomColors.contrast(room.onField, room.field) >= 4.5);
                assertTrue(which, RoomColors.contrast(room.onFieldSoft, room.field) >= 4.5);
                assertTrue(which, RoomColors.contrast(room.action, paper) >= 4.5);
                assertTrue(which, RoomColors.contrast(room.onAction, room.action) >= 4.5);
                assertTrue(which, RoomColors.contrast(ink, room.tint) >= 4.5);
                assertTrue(which, RoomColors.contrast(ink, room.raised) >= 4.5);
                assertTrue(which, RoomColors.contrast(soft, room.raised) >= 4.5);
            }
        }
    }

    /** Words on frosted glass, with the darkest and the lightest page behind it. */
    @Test public void wordsOnGlassStayReadableOverAnything() {
        Object[][] surfaces = {{0xFFEEF5F0, 0.80, 0xFF3B4F45}, {0xFFFFFFFF, 0.80, 0xFF3B4F45}, {0xFF09281C, 0.86, 0xFFDDEDE4},
                {0xFF13281F, 0.80, 0xFFC2D6CB}, {0xFF13281F, 0.82, 0xFFC2D6CB}, {0xFF051A11, 0.82, 0xFFDDEDE4}};
        for (Object[] one : surfaces) for (int behind : new int[]{0xFF000000, 0xFFFFFFFF})
            assertTrue(Integer.toHexString((int) one[0]) + " over " + Integer.toHexString(behind),
                    RoomColors.contrast((int) one[2], RoomColors.mix((int) one[0], behind, (double) one[1])) >= 4.5);
    }

    @Test public void aColorThatWouldVanishGetsAVisibleEdge() {
        RoomColors ink = new RoomColors(RoomColors.INK, false), ocean = new RoomColors(RoomColors.parse("#0E5C40"), false);
        for (int behind : new int[]{RoomColors.INK, RoomColors.NIGHT}) {
            assertTrue(RoomColors.contrast(ink.rim(behind), behind) >= 3);
            assertEquals(0, ocean.rim(behind));
        }
        assertEquals(0, ink.rim(RoomColors.WHITE));
    }

    @Test public void offeredColorsAreNamedValidAndHandedOutInTurn() {
        assertEquals(RoomColors.NAMES.length, RoomColors.VALUES.length);
        for (String value : RoomColors.VALUES) assertEquals(value, WorkspaceRules.color(value));
        assertEquals(30, new java.util.HashSet<>(Arrays.asList(RoomColors.VALUES)).size());
        assertEquals(30, new java.util.HashSet<>(Arrays.asList(RoomColors.NAMES)).size());
        // Every color is suggested once before any comes back, and the first two are easy to tell apart.
        java.util.List<String> used = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) { String next = RoomColors.next(used); assertFalse(next, used.contains(next)); used.add(next); }
        assertEquals("#0E5C40", used.get(0)); assertEquals("#D5502E", used.get(1));
        assertNotNull(RoomColors.next(used));
    }
}
