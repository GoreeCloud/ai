package com.goreecloud.ai.preview;

import static com.goreecloud.ai.preview.LocalSseReader.Result.*;
import static org.junit.Assert.*;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class LocalSseReaderTest {
    @Test public void readsGatewayFramesAndRequiresAnExplicitDoneEvent() {
        List<String> frames = new ArrayList<>();
        assertEquals(COMPLETE, read("data: {\"text\":\"one\"}\n\ndata: {\"text\":\"two\"}\n\ndata: [DONE]\n\nignored", frames));
        assertEquals(List.of("{\"text\":\"one\"}", "{\"text\":\"two\"}"), frames);
    }

    @Test public void preservesMultilinePayloadAndHandlesMixedLineEndings() {
        List<String> frames = new ArrayList<>();
        assertEquals(COMPLETE, read("\uFEFF: heartbeat\r\nevent: message\rdata: first\r\ndata:  second\n\rdata: [DONE]\r\r", frames));
        assertEquals(List.of("first\n second"), frames);
    }

    @Test public void refusesEofBeforeTheDoneEventIsDelimited() {
        List<String> frames = new ArrayList<>();
        assertEquals(INCOMPLETE, read("data: partial\n\ndata: [DONE]\n", frames));
        assertEquals(List.of("partial"), frames);
        assertEquals(INCOMPLETE, read("data: [DONE]", new ArrayList<>()));
    }

    @Test public void capsLineEventAndEvenIgnoredInput() {
        assertEquals(LIMIT, read("data: " + "x".repeat(LocalSseReader.MAX_LINE_CHARS), new ArrayList<>()));
        assertEquals(LIMIT, read(("data:" + "a".repeat(8192) + "\n").repeat(9), new ArrayList<>()));
        assertEquals(LIMIT, read(": ignore\n".repeat(LocalSseReader.MAX_STREAM_CHARS / 9 + 2), new ArrayList<>()));
    }

    @Test public void cancellationOrSinkStopPreventsAnotherCallback() {
        List<String> frames = new ArrayList<>();
        assertEquals(STOPPED, LocalSseReader.read(new StringReader("data: no\n\n"), () -> true, frames::add));
        assertEquals(List.of(), frames);
        assertEquals(STOPPED, LocalSseReader.read(new StringReader("data: first\n\ndata: ignored\n\n"), () -> false,
            text -> { frames.add(text); return false; }));
        assertEquals(List.of("first"), frames);
    }

    @Test public void reportsReadErrorsWithoutLeakingTransportMessages() {
        Reader reader = new Reader() {
            @Override public int read(char[] dest, int offset, int len) throws IOException {
                throw new IOException("synthetic transport detail");
            }
            @Override public void close() {}
        };
        assertEquals(READ_FAILED, LocalSseReader.read(reader, () -> false, text -> true));
    }

    private static LocalSseReader.Result read(String text, List<String> frames) {
        return LocalSseReader.read(new StringReader(text), () -> false, frames::add);
    }
}
