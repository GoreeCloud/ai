package com.goreecloud.ai.preview;

import java.util.Arrays;

/** Single-use RAM-only lease. It is not account authentication or secure memory erasure. */
final class EphemeralOpenRouterCredential implements OpenRouterTurnCall.CredentialLease, AutoCloseable {
    private char[] pending;

    EphemeralOpenRouterCredential(char[] owned) {
        if (owned == null) throw new IllegalArgumentException("Enter an OpenRouter API key");
        try {
            validate(owned);
            pending = owned;
        } catch (RuntimeException rejected) {
            Arrays.fill(owned, '\0');
            throw rejected;
        }
    }

    private static void validate(char[] value) {
        if (value.length < 24 || value.length > 512)
            throw new IllegalArgumentException("Enter a valid-format OpenRouter API key");
        String prefix = "sk-or-v1-";
        for (int i = 0; i < prefix.length(); i++)
            if (value[i] != prefix.charAt(i))
                throw new IllegalArgumentException("Use an OpenRouter API key beginning sk-or-v1-");
        for (char c : value)
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                    (c >= '0' && c <= '9') || c == '-' || c == '_'))
                throw new IllegalArgumentException("Invalid API key characters");
    }

    @Override public synchronized char[] acquire() {
        if (pending == null) throw new IllegalStateException("Credential lease is no longer available");
        char[] result = pending;
        pending = null;
        return result;
    }

    @Override public synchronized void close() {
        if (pending != null) {
            Arrays.fill(pending, '\0');
            pending = null;
        }
    }
}
