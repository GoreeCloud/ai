package com.goreecloud.ai.preview;

/**
 * Whether OpenRouter may choose providers that keep what is sent to them, or train on it. It starts at NEVER, and only
 * the person changes it, on this phone, after a warning. It does not come along to another phone or a new account.
 */
enum DataRule {
    NEVER("Never", "Only providers that keep nothing. It starts like this"),
    FREE("Only with free models", "More free models can answer. Paid ones still keep nothing"),
    ALL("With every model", "The largest choice of models");

    static final String KEPT = "data_rule";
    final String label, does;
    DataRule(String label, String does) { this.label = label; this.does = does; }

    /** Anything that is not exactly one of the names is NEVER. The switch of earlier versions does not count, because it came without the warning. */
    static DataRule read(String kept) { for (DataRule one : values()) if (one.name().equals(kept)) return one; return NEVER; }

    /** Whether one message may go to such a provider. A private chat never does. */
    boolean lets(boolean privateChat, boolean free) { return !privateChat && (this == ALL || this == FREE && free); }

    /** Letting more providers in needs the warning again. Letting fewer in happens at once. */
    boolean warnsFor(DataRule next) { return next.ordinal() > ordinal(); }
}
