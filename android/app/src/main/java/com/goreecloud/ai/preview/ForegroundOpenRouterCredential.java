package com.goreecloud.ai.preview;

import java.util.Arrays;

/** Opt-in foreground-only key custody; not account identity, persistence, or authorization. */
final class ForegroundOpenRouterCredential implements AutoCloseable {
    private char[] retained;

    synchronized boolean configured() { return retained != null; }

    /** Takes ownership of the supplied array, even when validation fails. */
    synchronized void remember(char[] owned) {
        if (owned == null) throw new IllegalArgumentException("Enter an OpenRouter key");
        try {
            EphemeralOpenRouterCredential.validate(owned);
        } catch (RuntimeException invalid) {
            Arrays.fill(owned, '\0');
            throw invalid;
        }
        // Avoid aliasing even in a misuse of the ownership contract.
        if (retained == owned) return;
        close();
        retained = owned;
    }

    /** A new disposable lease for exactly one separately reviewed request. */
    synchronized EphemeralOpenRouterCredential lease() {
        if (retained == null) throw new IllegalStateException("No session key");
        return new EphemeralOpenRouterCredential(retained.clone());
    }

    @Override public synchronized void close() {
        if (retained != null) {
            Arrays.fill(retained, '\0');
            retained = null;
        }
    }
}
