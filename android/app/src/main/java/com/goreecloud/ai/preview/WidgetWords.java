package com.goreecloud.ai.preview;

import java.util.Locale;

/** What the widgets on the home screen say in numbers. */
final class WidgetWords {
    private WidgetWords() {}

    /** Short enough for the middle of a small diamond. */
    static String money(double dollars) {
        if (dollars <= 0) return "0¢";
        if (dollars < 0.01) return "<1¢";
        long cents = Math.round(dollars * 100);
        return cents < 100 ? cents + "¢" : String.format(Locale.US, "$%.2f", cents / 100.0);
    }

    static String limit(int cents) {
        if (cents <= 0) return "today";
        return "of " + (cents < 100 ? cents + "¢" : cents % 100 == 0 ? "$" + cents / 100 : String.format(Locale.US, "$%.2f", cents / 100.0));
    }

    /** From 0 to 1. A little that was spent still shows. Without a limit there is nothing to fill. */
    static float share(double dollars, int limit) {
        if (limit <= 0 || dollars <= 0) return 0;
        return (float) Math.max(0.03, Math.min(1, dollars * 100 / limit));
    }

    static String answers(int count) { return count == 0 ? "No answers" : count == 1 ? "1 answer" : count + " answers"; }
}
