package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Which projects stay at the top, in the order they were pinned. Kept by the ID that is the same on every phone. */
final class PinnedProjects {
    static final int USUAL = 6, MOST = 10;
    private PinnedProjects() {}

    static int limit(int chosen) { return Math.max(1, Math.min(MOST, chosen)); }

    static List<String> read(String kept) {
        List<String> pins = new ArrayList<>();
        if (kept != null) for (String one : kept.split(" ")) if (one.matches("[0-9a-f]{32}") && !pins.contains(one) && pins.size() < MOST) pins.add(one);
        return pins;
    }
    static String write(List<String> pins) { return String.join(" ", pins); }

    /** Pins it at the end, or takes the pin away. Returns null when no more fit, and nothing changes. */
    static List<String> toggled(List<String> pins, String project, int limit) {
        List<String> next = new ArrayList<>(pins);
        if (next.remove(project)) return next;
        if (next.size() >= limit(limit)) return null;
        next.add(project);
        return next;
    }

    /** Projects that are here and pinned. A lower limit shows fewer and forgets none. */
    static List<String> shown(List<String> pins, java.util.Collection<String> here, int limit) {
        List<String> shown = new ArrayList<>();
        for (String one : pins) if (here.contains(one) && shown.size() < limit(limit)) shown.add(one);
        return shown;
    }

    /** Drops projects that were deleted, so that they do not take up room. */
    static List<String> without(List<String> pins, String... gone) { List<String> next = new ArrayList<>(pins); next.removeAll(Arrays.asList(gone)); return next; }
}
