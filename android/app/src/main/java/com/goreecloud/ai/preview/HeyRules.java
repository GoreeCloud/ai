package com.goreecloud.ai.preview;

/** When the microphone may wait for "Hey GoreeCloud", and what it may do behind a locked screen. Off until the person turns it on. */
final class HeyRules {
    enum When {
        CHARGING("While charging"), ALWAYS("Always"), OPEN("Only while the app is open");
        final String said;
        When(String said) { this.said = said; }
        static When named(String name) { for (When one : values()) if (one.name().equals(name)) return one; return CHARGING; }
    }
    enum Locked {
        GENERAL("General questions only"), NOTHING("Nothing until I unlock");
        final String said;
        Locked(String said) { this.said = said; }
        static Locked named(String name) { for (Locked one : values()) if (one.name().equals(name)) return one; return GENERAL; }
    }
    enum Now {
        OFF("Off"), LISTENS("Listening for your call"), POWER("Waiting until the phone charges"), APP("Listening while the app is open"), SAVER("Waiting until Battery Saver is off"),
        MICROPHONE("The microphone is off for this app"), ASSISTANT("GoreeCloud AI is not this phone's assistant yet"), REFUSED("Android stopped it. Open the app to start it again"), BROKEN("This phone cannot recognize the call");
        final String said;
        Now(String said) { this.said = said; }
        boolean needsPerson() { return this == MICROPHONE || this == ASSISTANT || this == REFUSED || this == BROKEN; }
    }

    private HeyRules() {}

    /**
     * Only the phone's assistant may wait for a call after a restart or while other apps are open. Without that role the
     * choice is not quietly made smaller: the page says what is missing.
     */
    static Now now(boolean on, When when, boolean microphone, boolean assistant, boolean charging, boolean saver, boolean appOpen) {
        if (!on) return Now.OFF;
        if (!microphone) return Now.MICROPHONE;
        if (when == When.OPEN) return appOpen ? Now.LISTENS : Now.APP;
        if (!assistant) return Now.ASSISTANT;
        if (when == When.CHARGING) return charging ? Now.LISTENS : Now.POWER;
        return saver && !charging ? Now.SAVER : Now.LISTENS;
    }

    /** Whether a call is answered at all. */
    static boolean answers(boolean locked, Locked rule) { return !locked || rule == Locked.GENERAL; }

    /** Said to the model. Behind a locked screen anybody may be asking, so it is told nothing and may assume nothing. */
    static String guide(String time, boolean locked) {
        return Spoken.GUIDE + "It is now " + time + " where they are.\n"
                + (locked ? "The phone is locked, so anybody could be asking. Answer general questions only. You know nothing about the owner of this phone, and if you are asked about them or their things, say that the phone has to be unlocked first.\n" : "");
    }
}
