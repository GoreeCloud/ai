package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public final class ForegroundOpenRouterCredentialTest {
    private static char[] fixture() { return "sk-or-v1-synthetic-not-a-real-key".toCharArray(); }

    @Test public void eachReviewGetsAnIndependentSingleUseLease() {
        ForegroundOpenRouterCredential owner = new ForegroundOpenRouterCredential();
        assertFalse(owner.configured());
        assertThrows(IllegalStateException.class, owner::lease);
        char[] retained = fixture();
        owner.remember(retained);
        assertTrue(owner.configured());
        try (EphemeralOpenRouterCredential a = owner.lease(); EphemeralOpenRouterCredential b = owner.lease()) {
            char[] x = a.acquire(), y = b.acquire();
            assertNotSame(x, y);
            assertNotSame(retained, x);
            assertArrayEquals(retained, x);
            Arrays.fill(x, '\0');
            assertArrayEquals(retained, y);
            assertThrows(IllegalStateException.class, a::acquire);
            Arrays.fill(y, '\0');
        }
        owner.close();
        assertFalse(owner.configured());
        assertThrows(IllegalStateException.class, owner::lease);
        for (char c : retained) assertEquals('\0', c);
    }
    @Test public void replacementAndDenialClearOwnedArrays() {
        ForegroundOpenRouterCredential owner = new ForegroundOpenRouterCredential();
        char[] first = fixture(), second = "sk-or-v1-another-synthetic-key".toCharArray();
        owner.remember(first);
        char[] invalid = "gcai-test-not-admitted".toCharArray();
        assertThrows(IllegalArgumentException.class, () -> owner.remember(invalid));
        for (char c : invalid) assertEquals('\0', c);
        assertTrue(owner.configured());
        owner.remember(second);
        for (char c : first) assertEquals('\0', c);
        try (EphemeralOpenRouterCredential lease = owner.lease()) {
            lease.close();
            assertThrows(IllegalStateException.class, lease::acquire);
        }
        owner.close();
        owner.close();
        for (char c : second) assertEquals('\0', c);
    }
}
