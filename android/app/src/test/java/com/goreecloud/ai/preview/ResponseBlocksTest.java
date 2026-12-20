package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;

public final class ResponseBlocksTest {
    private static void preserved(String input, List<ResponseBlocks.Block> blocks) {
        StringBuilder out = new StringBuilder();
        for (ResponseBlocks.Block b : blocks) out.append(b.source);
        assertEquals(input, out.toString());
    }
    @Test public void headingsListsAndFencesPreserveOriginal() {
        String text = "# Heading\nParagraph\n- One\n2. Two\n```kotlin\n# literal\nval x = 1\n```\nEnd\n";
        List<ResponseBlocks.Block> b = ResponseBlocks.parse(text);
        assertEquals(6,b.size());
        assertEquals(ResponseBlocks.Kind.HEADING,b.get(0).kind);
        assertEquals("Heading",b.get(0).text);
        assertEquals(ResponseBlocks.Kind.LIST,b.get(2).kind);
        assertEquals(ResponseBlocks.Kind.CODE,b.get(4).kind);
        assertEquals("kotlin",b.get(4).language);
        assertEquals("# literal\nval x = 1",b.get(4).text);
        preserved(text,b);
    }
    @Test public void unclosedOrUnsupportedFencesRemainLiteral() {
        for (String s : new String[]{"```python\n# never format inside", "```lang extra\n# literal\n```", "a\r\n# b"}) {
            List<ResponseBlocks.Block> b=ResponseBlocks.parse(s);
            assertEquals(1,b.size());
            assertEquals(ResponseBlocks.Kind.TEXT,b.get(0).kind);
            assertEquals(s,b.get(0).text);
        }
        String text="~~~sh\n# literal\n~~~\n";
        assertEquals(ResponseBlocks.Kind.CODE, ResponseBlocks.parse(text).get(0).kind);
        preserved(text,ResponseBlocks.parse(text));
    }
    @Test public void linksHtmlAndTablesAreInertText() {
        String text="[click](https://example.invalid)\n![image](https://example.invalid/a.png)\n<script>alert(1)</script>\n| a | b |\n|---|---|\n**bold**";
        List<ResponseBlocks.Block> b=ResponseBlocks.parse(text);
        assertEquals(1,b.size());
        assertEquals(text,b.get(0).text);
        preserved(text,b);
    }
    @Test public void extremeInputsFallBackWithoutTruncation() {
        for (String s : new String[]{"# h\n".repeat(300), "\n".repeat(5000), "x".repeat(65537)}) {
            List<ResponseBlocks.Block> b=ResponseBlocks.parse(s);
            assertEquals(1,b.size());
            assertEquals(ResponseBlocks.Kind.TEXT,b.get(0).kind);
            preserved(s,b);
        }
        assertEquals("",ResponseBlocks.parse("").get(0).text);
    }
}
