package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class FileTextTest {
    private static FileText read(String name, byte[] bytes) throws Exception { return FileText.read(new ByteArrayInputStream(bytes), name); }
    private static byte[] utf(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Test public void plainTextKeepsItsWordsExactly() throws Exception {
        FileText file = read("Plan.MD", utf("\uFEFF# Plan\r\nKeep 3 copies \uD83D\uDE00\rDone\f\tEnd"));
        assertEquals("# Plan\nKeep 3 copies \uD83D\uDE00\nDone\n\tEnd", file.text);
        assertEquals("md", file.kind);
        assertEquals("a b", FileText.clean("a\u0007 b\uD800"));
        WorkspaceRules.text(file.text, FileText.MAX_TEXT, true);
    }

    @Test public void kindComesFromTheName() {
        String[][] cases = {{"a.md", "md"}, {"b.TSV", "csv"}, {"c.py", "code"}, {"d.json", "code"}, {"e", "txt"}, {"f.log", "txt"}};
        for (String[] each : cases) assertEquals(each[0], each[1], FileText.kind(each[0]));
    }

    @Test public void filesThatAreNotTextAreRefusedNotGuessedAt() {
        byte[][] bad = {{(byte) 0x89, 'P', 'N', 'G', (byte) 0xFF}, {'a', 0, 'b'}, {}, utf(" \n\t ")};
        for (byte[] bytes : bad) assertThrows(FileText.Refused.class, () -> read("photo.txt", bytes));
        assertThrows(FileText.Refused.class, () -> read("big.txt", new byte[FileText.MAX_INPUT + 1]));
        byte[] wordy = new byte[FileText.MAX_TEXT + 1];
        java.util.Arrays.fill(wordy, (byte) 'a');
        assertThrows(FileText.Refused.class, () -> read("wordy.txt", wordy));
        // A zip that is not a Word file, and one that is cut short.
        assertThrows(FileText.Refused.class, () -> read("x.zip", utf("PK\u0003\u0004 not really a zip")));
    }

    @Test public void namesAreMadeSafeToShowAndSend() {
        assertEquals("a b c.txt", ProjectFiles.name("a\nb\"c.txt"));
        assertEquals("File", ProjectFiles.name(" \u0000 "));
        assertTrue(ProjectFiles.name("\uD83D\uDE00".repeat(100)).getBytes(StandardCharsets.UTF_8).length <= ProjectFiles.MAX_NAME_BYTES);
        assertEquals(1, ProjectFiles.pagesFor(1));
        assertEquals(24, ProjectFiles.pagesFor(OpenRouterRequest.MAX_SOURCE_BYTES));
    }
}
