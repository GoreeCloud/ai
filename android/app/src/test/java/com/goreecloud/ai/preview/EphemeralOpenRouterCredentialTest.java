package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class EphemeralOpenRouterCredentialTest {
    @Test public void ownsOneDisposableCopyAndCannotBeReused() {
        char[] fixture = "sk-or-v1-synthetic-not-a-real-key".toCharArray();
        EphemeralOpenRouterCredential lease = new EphemeralOpenRouterCredential(fixture);
        assertSame(fixture, lease.acquire());
        assertThrows(IllegalStateException.class, lease::acquire);
        lease.close();
        java.util.Arrays.fill(fixture, '\0');
    }
    @Test public void clearsPendingOnCloseAndRejectsInvalidKeys() {
        char[] fixture = "sk-or-v1-synthetic-not-a-real-key".toCharArray();
        EphemeralOpenRouterCredential lease = new EphemeralOpenRouterCredential(fixture);
        lease.close();
        for (char c : fixture) assertEquals('\0', c);
        assertThrows(IllegalStateException.class, lease::acquire);
        for (String invalid : new String[]{"gcai-test-not-a-real-key", "sk-or-v1-bad\nheader-not-valid", "short"}) {
            char[] rejected = invalid.toCharArray();
            assertThrows(IllegalArgumentException.class, () -> new EphemeralOpenRouterCredential(rejected));
            for (char c : rejected) assertEquals('\0', c);
        }
    }
}
