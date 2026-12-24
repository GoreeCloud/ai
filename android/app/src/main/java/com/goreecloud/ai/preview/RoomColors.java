package com.goreecloud.ai.preview;

/**
 * The colors a project paints the app with, worked out from its one chosen color. Text and controls
 * are pushed darker or lighter until they can be read, so any color a person picks stays usable.
 */
final class RoomColors {
    static final int INK = 0xFF0F241B, WHITE = 0xFFFFFFFF, NIGHT = 0xFF0A1711, NIGHT_INK = 0xFFECF5F0;
    /** Names and values offered when a project is made. Order is the order shown. */
    static final String[] NAMES = {"Evergreen", "Brick", "Leaf", "Marigold", "Blue", "Rose",
            "Lime", "Sky", "Clay", "Lilac", "Pine", "Stone"};
    static final String[] VALUES = {"#0E5C40", "#D5502E", "#4C8C2B", "#F5B82E", "#3C5FB0", "#C23A6B",
            "#CDF56A", "#8CC4F5", "#8A5A3C", "#C6B4F7", "#09281C", "#5F7469"};
    /** The large colored area, what is written on it, and the oversized icon behind that. */
    final int field, onField, onFieldSoft, watermark;
    /** Buttons and selected words, what is written on them, the composer, and the person's messages. */
    final int action, onAction, raised, tint;

    RoomColors(int color, boolean dark) {
        int chosen = 0xFF000000 | color;
        // A middle tone that suits neither white nor dark words is deepened just enough for white.
        field = contrast(WHITE, chosen) >= 4.5 || contrast(INK, chosen) >= 4.5 ? chosen : shade(chosen, WHITE, false, 4.5);
        onField = contrast(WHITE, field) >= 4.5 ? WHITE : INK;
        boolean deep = onField == WHITE;
        onFieldSoft = readable(mix(onField, field, 0.86), field, onField, 4.5);
        watermark = deep ? mix(WHITE, field, 0.09) : mix(INK, field, 0.10);
        int paper = dark ? NIGHT : WHITE;
        action = shade(field, paper, dark, dark ? 6.5 : 4.6);
        onAction = contrast(WHITE, action) >= 4.5 ? WHITE : dark ? NIGHT : INK;
        double weight = dark ? (deep ? 0.40 : 0.18) : (deep ? 0.10 : 0.18);
        raised = mix(field, paper, weight);
        tint = mix(field, paper, dark ? (deep ? 0.58 : 0.28) : (deep ? 0.16 : 0.32));
    }

    /** An edge for this color where it would vanish into what is behind it, or 0 where it stands out alone. */
    int rim(int behind) { return contrast(field, behind) < 1.4 ? mix(onField, field, 0.42) : 0; }

    static int parse(String color) { return 0xFF000000 | Integer.parseInt(WorkspaceRules.color(color).substring(1), 16); }

    /** The first offered color no project uses yet, so new projects start out easy to tell apart. */
    static String next(java.util.Collection<String> used) {
        for (String value : VALUES) if (!used.contains(value)) return value;
        return VALUES[used.size() % VALUES.length];
    }

    static int mix(int over, int under, double weight) {
        int result = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            double value = ((over >> shift) & 255) * weight + ((under >> shift) & 255) * (1 - weight);
            result |= (int) Math.round(value) << shift;
        }
        return result;
    }

    /** Moves a color toward another only as far as it takes to be read on the given background. */
    private static int readable(int color, int background, int toward, double wanted) {
        for (int step = 0; step < 20; step++) {
            int tried = mix(toward, color, step / 20.0);
            if (contrast(tried, background) >= wanted) return tried;
        }
        return toward;
    }

    /** Makes a color lighter or darker without washing it out, until it can be read on the background. */
    private static int shade(int color, int background, boolean lighter, double wanted) {
        double r = ((color >> 16) & 255) / 255.0, g = ((color >> 8) & 255) / 255.0, b = (color & 255) / 255.0;
        double high = Math.max(r, Math.max(g, b)), low = Math.min(r, Math.min(g, b)), light = (high + low) / 2, span = high - low;
        double strength = span == 0 ? 0 : span / (1 - Math.abs(2 * light - 1)), hue = 0;
        if (span > 0) hue = high == r ? ((g - b) / span + 6) % 6 : high == g ? (b - r) / span + 2 : (r - g) / span + 4;
        for (int step = 0; step <= 100; step++) {
            double l = lighter ? light + (1 - light) * step / 100 : light * (100 - step) / 100;
            double c = (1 - Math.abs(2 * l - 1)) * strength, x = c * (1 - Math.abs(hue % 2 - 1)), m = l - c / 2;
            double[] part = hue < 1 ? new double[]{c, x, 0} : hue < 2 ? new double[]{x, c, 0} : hue < 3 ? new double[]{0, c, x}
                    : hue < 4 ? new double[]{0, x, c} : hue < 5 ? new double[]{x, 0, c} : new double[]{c, 0, x};
            int tried = 0xFF000000 | byteOf(part[0] + m) << 16 | byteOf(part[1] + m) << 8 | byteOf(part[2] + m);
            if (contrast(tried, background) >= wanted) return tried;
        }
        return lighter ? WHITE : INK;
    }

    private static int byteOf(double value) { return (int) Math.round(Math.max(0, Math.min(1, value)) * 255); }

    static double contrast(int a, int b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * channel(color >> 16) + 0.7152 * channel(color >> 8) + 0.0722 * channel(color);
    }

    private static double channel(int value) {
        double c = (value & 255) / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
