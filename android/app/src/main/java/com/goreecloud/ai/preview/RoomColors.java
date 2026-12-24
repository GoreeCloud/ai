package com.goreecloud.ai.preview;

/**
 * The colors a project paints the app with, worked out from its one chosen color. Text and controls
 * are pushed darker or lighter until they can be read, so any color a person picks stays usable.
 */
final class RoomColors {
    static final int INK = 0xFF0F241B, WHITE = 0xFFFFFFFF, NIGHT = 0xFF0A1711, NIGHT_INK = 0xFFECF5F0;
    /** Names and values offered when a project is made, six to a line, neighbors side by side. Any other color can be mixed too. */
    static final String[] NAMES = {"Pine", "Evergreen", "Leaf", "Olive", "Mint", "Lime",
            "Teal", "Navy", "Blue", "Azure", "Sky", "Ice",
            "Indigo", "Violet", "Lilac", "Plum", "Rose", "Blush",
            "Cherry", "Brick", "Tangerine", "Marigold", "Butter", "Peach",
            "Clay", "Sand", "Stone", "Slate", "Silver", "Graphite"};
    static final String[] VALUES = {"#09281C", "#0E5C40", "#4C8C2B", "#6B7A1E", "#8FE0BC", "#CDF56A",
            "#0F7C7C", "#1B2F5E", "#3C5FB0", "#1F78D1", "#8CC4F5", "#CFE8F2",
            "#4B3FB5", "#7A4FD0", "#C6B4F7", "#6B2A5B", "#C23A6B", "#F4A9C0",
            "#B3202E", "#D5502E", "#F0832A", "#F5B82E", "#F8E08A", "#F7B792",
            "#8A5A3C", "#D9C3A0", "#5F7469", "#475569", "#C3CDD1", "#24292E"};
    /** The order new projects get them in, far apart from each other. */
    private static final int[] SUGGESTED = {1, 19, 2, 21, 8, 16, 5, 10, 24, 14, 6, 12, 20, 15, 4, 7, 18, 23, 9, 3, 13, 22, 27, 17, 25, 29, 11, 26, 28, 0};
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
        for (int one : SUGGESTED) if (!used.contains(VALUES[one])) return VALUES[one];
        return VALUES[SUGGESTED[used.size() % SUGGESTED.length]];
    }

    /** A color from the two sliders: around the color wheel, and from dark to light. Both run from 0 to 1. */
    static String mixed(double hue, double light) {
        double h = (Math.max(0, Math.min(1, hue)) * 6) % 6, l = 0.10 + 0.80 * Math.max(0, Math.min(1, light)), strength = 0.62;
        double c = (1 - Math.abs(2 * l - 1)) * strength, x = c * (1 - Math.abs(h % 2 - 1)), m = l - c / 2;
        double[] part = h < 1 ? new double[]{c, x, 0} : h < 2 ? new double[]{x, c, 0} : h < 3 ? new double[]{0, c, x}
                : h < 4 ? new double[]{0, x, c} : h < 5 ? new double[]{x, 0, c} : new double[]{c, 0, x};
        return String.format(java.util.Locale.ROOT, "#%02X%02X%02X", byteOf(part[0] + m), byteOf(part[1] + m), byteOf(part[2] + m));
    }

    /** Where the sliders stand for a color, close enough to start from. */
    static double[] sliders(String color) {
        int value = parse(color);
        double r = ((value >> 16) & 255) / 255.0, g = ((value >> 8) & 255) / 255.0, b = (value & 255) / 255.0;
        double high = Math.max(r, Math.max(g, b)), low = Math.min(r, Math.min(g, b)), span = high - low, hue = 0;
        if (span > 0) hue = high == r ? ((g - b) / span + 6) % 6 : high == g ? (b - r) / span + 2 : (r - g) / span + 4;
        return new double[]{hue / 6, Math.max(0, Math.min(1, ((high + low) / 2 - 0.10) / 0.80))};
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
