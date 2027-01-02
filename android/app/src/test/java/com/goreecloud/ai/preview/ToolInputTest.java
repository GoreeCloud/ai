package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class ToolInputTest {
    private static Map<String, List<String>> entered(Object... pairs) {
        Map<String, List<String>> all = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) all.put(ToolInput.key((String) pairs[i]), Arrays.asList((String[]) pairs[i + 1]));
        return all;
    }

    @Test public void comesBackAsItWasKept() throws Exception {
        Map<String, List<String>> all = entered("Paint", new String[]{"{\"a\":1}", "", "Grüße مرحبا 😀"}, "Loan", new String[]{"{}"});
        assertEquals(all, ToolInput.read(ToolInput.write(all)));
        assertEquals(0, ToolInput.write(Collections.emptyMap()).length);
        assertTrue(ToolInput.read(new byte[0]).isEmpty());
    }

    @Test public void aReplyIsFoundOnlyByItsExactWords() {
        assertEquals(64, ToolInput.key("").length());
        assertEquals(ToolInput.key("Paint"), ToolInput.key("Paint"));
        assertNotEquals(ToolInput.key("Paint"), ToolInput.key("Paint "));
    }

    @Test public void theOldestMakesRoom() throws Exception {
        String large = "x".repeat(100_000);
        Map<String, List<String>> back = ToolInput.read(ToolInput.write(entered("1", new String[]{large}, "2", new String[]{large}, "3", new String[]{large})));
        assertEquals(entered("2", new String[]{large}, "3", new String[]{large}), back);
        assertEquals(0, ToolInput.write(entered("1", new String[]{"x".repeat(ToolInput.MAX_BYTES)})).length);
        Map<String, List<String>> many = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) many.put(ToolInput.key("reply " + i), Collections.singletonList("{}"));
        back = ToolInput.read(ToolInput.write(many));
        assertEquals(ToolInput.MAX_REPLIES, back.size());
        assertTrue(back.containsKey(ToolInput.key("reply 199")) && !back.containsKey(ToolInput.key("reply 0")));
    }

    @Test public void damageIsRefusedWhole() throws Exception {
        byte[] good = ToolInput.write(entered("Paint", new String[]{"{\"a\":1}"}, "Loan", new String[]{"{}"}));
        for (int length = 1; length < good.length; length++) {
            byte[] cut = Arrays.copyOf(good, length);
            assertThrows(IOException.class, () -> ToolInput.read(cut));
        }
        assertThrows(IOException.class, () -> ToolInput.read(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IOException.class, () -> ToolInput.read(new byte[ToolInput.MAX_BYTES + 1]));
        byte[] version = good.clone(); version[0] = 2;
        assertThrows(IOException.class, () -> ToolInput.read(version));
        byte[] length = good.clone(); Arrays.fill(length, 36, 40, (byte) 0x7f);
        assertThrows(IOException.class, () -> ToolInput.read(length));
        assertThrows(IllegalArgumentException.class, () -> ToolInput.write(Collections.singletonMap("../chat", Collections.singletonList("{}"))));
        assertThrows(IllegalArgumentException.class, () -> ToolInput.write(entered("Paint", new String[17])));
    }
}
