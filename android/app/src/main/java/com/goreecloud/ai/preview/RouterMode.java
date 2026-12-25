package com.goreecloud.ai.preview;

/**
 * How a message is routed. One OpenRouter key works for every mode. The person can choose one, or leave it on
 * PICK, and then the mode follows from the message alone, on this phone.
 */
enum RouterMode {
    PICK("Pick for me", "The best mode for each message", null),
    SMART("Smart Router", "Questions, writing and planning", "openrouter/auto"),
    CODE("Code Router", "Code, websites and apps", "openrouter/auto-code"),
    FREE("Free Router", "Costs nothing, but has limits", "openrouter/free"),
    IMAGE("Image Router", "Makes and changes pictures", null);

    final String label, does;
    /** What OpenRouter calls it. Pictures use their own address, and PICK is never sent. */
    final String slug;
    RouterMode(String label, String does, String slug) { this.label = label; this.does = does; this.slug = slug; }

    /** The mode for one message. A choice the person made always wins; the day limit only steers PICK. */
    RouterMode forMessage(SmartRouter.Kind kind, boolean wantsPicture, boolean dayLimitReached) {
        return forMessage(kind, wantsPicture, dayLimitReached, false);
    }

    /** The free router takes words and pictures only, so sound and video go to a low-cost model instead. */
    RouterMode forMessage(SmartRouter.Kind kind, boolean wantsPicture, boolean dayLimitReached, boolean media) {
        if (this != PICK) return this;
        if (dayLimitReached) return media ? SMART : FREE;
        if (wantsPicture) return IMAGE;
        return kind == SmartRouter.Kind.CODE || kind == SmartRouter.Kind.BUILD ? CODE : SMART;
    }

    /** Where to go when the free models are busy, or none fits the privacy limits. Only when the person left the choice to the app. */
    RouterMode instead(RouterMode chosen) { return this == FREE && chosen == PICK ? SMART : null; }

    static RouterMode named(String name) {
        for (RouterMode mode : values()) if (mode.name().equals(name)) return mode;
        return PICK;
    }

    static boolean routes(String model) {
        for (RouterMode mode : values()) if (mode.slug != null && mode.slug.equals(model)) return true;
        return false;
    }

    /**
     * Lets OpenRouter see that messages belong to one chat, so that it keeps a model that is doing well and reuses
     * what it has already read. It is a fingerprint made for this purpose and says nothing about the chat's own name.
     */
    static String session(String chat) {
        try {
            byte[] sum = java.security.MessageDigest.getInstance("SHA-256").digest(("goreecloud-ai-session:" + chat).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("gcai-");
            for (int i = 0; i < 16; i++) out.append(String.format(java.util.Locale.ROOT, "%02x", sum[i] & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
