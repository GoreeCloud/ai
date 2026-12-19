package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SaveReceiptTest {
    @Test public void generatedIdentifiersAreCanonicalAndDistinct() {
        String a=PersonalConversationStore.newReceiptId(), b=PersonalConversationStore.newReceiptId();
        assertEquals(a,PersonalConversationStore.validateReceiptId(a));
        assertEquals(b,PersonalConversationStore.validateReceiptId(b));
        assertNotEquals(a,b);
    }
    @Test public void rejectMalformedNonCanonicalAndNonRandomIdentifiers() {
        String[] invalid={null,"","bad","00000000-0000-0000-0000-000000000000",
            "12345678-1234-1234-9234-123456789abc","12345678-1234-4234-1234-123456789abc",
            "ABCDEFAB-1234-4234-9234-123456789abc"," 12345678-1234-4234-9234-123456789abc"};
        for(String value:invalid)
            assertThrows(IllegalArgumentException.class,()->PersonalConversationStore.validateReceiptId(value));
    }
}
