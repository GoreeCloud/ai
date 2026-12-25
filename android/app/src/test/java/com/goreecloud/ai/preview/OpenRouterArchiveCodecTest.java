package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

public final class OpenRouterArchiveCodecTest {
    private static LocalTurnController.Snapshot completed(long id, String prompt, String reply) {
        return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, reply, null);
    }

    @Test public void roundTripRebasesArchivedIdsAndPreservesUnicode() throws Exception {
        OpenRouterHistory original = OpenRouterHistory.empty()
                .append(completed(19, "Synthetic prompt 😀", "First response\nsecond line"))
                .append(completed(24, "Follow-up", "Result"));
        byte[] encoded = OpenRouterArchiveCodec.encode(original);
        OpenRouterHistory decoded = OpenRouterArchiveCodec.decode(encoded);
        assertEquals(2, decoded.exchanges().size());
        assertEquals(1, decoded.exchanges().get(0).id);
        assertEquals("Synthetic prompt 😀", decoded.exchanges().get(0).prompt);
        assertEquals("First response\nsecond line", decoded.exchanges().get(0).reply);
        assertArrayEquals(encoded, OpenRouterArchiveCodec.encode(decoded));
        OpenRouterHistory resumed = decoded.appendNext(completed(1, "Restarted process", "New answer"));
        assertEquals(3, resumed.exchanges().get(2).id);
        assertEquals(2, decoded.exchanges().size());
        assertThrows(IllegalArgumentException.class, () -> decoded.appendNext(
                new LocalTurnController.Snapshot(1, LocalTurnController.Phase.FAILED, "q", "partial", null)));
    }

    @Test public void runsRoundTripAndTheFirstFormatStillOpens() throws Exception {
        OpenRouterRun run = new OpenRouterRun("vendor/model-1:exact", 412, 88, 0.00031, 2140);
        OpenRouterHistory saved = OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(
                OpenRouterHistory.empty().append(completed(1, "q", "a"), run).append(completed(2, "q2", "a2"))));
        assertEquals("vendor/model-1:exact", saved.exchanges().get(0).run.model);
        assertEquals(88, saved.exchanges().get(0).run.outputTokens);
        assertEquals(0.00031, saved.exchanges().get(0).run.cost, 0);
        assertNull(saved.exchanges().get(1).run);
        byte[] first = ByteBuffer.allocate(18).putInt(1).putInt(1).putInt(1).put((byte) 'q').putInt(1).put((byte) 'a').array();
        assertEquals("a", OpenRouterArchiveCodec.decode(first).exchanges().get(0).reply);
        assertNull(OpenRouterArchiveCodec.decode(first).exchanges().get(0).run);
        assertEquals("model-1:exact", run.shortModel());
        assertEquals("2.1 s", run.time());
        assertEquals("$0.0003", run.price());
        assertEquals("Free", new OpenRouterRun("a/b", 1, 1, 0, 1).price());
        assertEquals("", new OpenRouterRun(null, -5, -5, Double.NaN, -5).price());
        assertEquals("Model not reported", new OpenRouterRun("not a model", 1, 1, 1, 1).shortModel());
    }

    @Test public void rejectsEmptyMalformedTruncatedAndOversizedArchive() throws Exception {
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.encode(OpenRouterHistory.empty()));
        byte[] valid = OpenRouterArchiveCodec.encode(OpenRouterHistory.empty().append(completed(1,"q","a")));
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(Arrays.copyOf(valid, valid.length-1)));
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(Arrays.copyOf(valid, valid.length+1)));
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(new byte[OpenRouterArchiveCodec.MAX_BYTES+1]));
        byte[] version = valid.clone(); ByteBuffer.wrap(version).putInt(3);
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(version));
        byte[] count = valid.clone(); ByteBuffer.wrap(count).putInt(4, 9);
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(count));
        byte[] length = valid.clone(); ByteBuffer.wrap(length).putInt(8, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(length));
        byte[] invalidUtf8 = valid.clone(); invalidUtf8[12] = (byte) 0xFF;
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(invalidUtf8));
        byte[] invalidText = valid.clone(); invalidText[12] = 0;
        assertThrows(IOException.class, () -> OpenRouterArchiveCodec.decode(invalidText));
    }
}
