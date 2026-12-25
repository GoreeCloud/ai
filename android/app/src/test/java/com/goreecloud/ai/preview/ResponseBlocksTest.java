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
    @Test public void linksHtmlAndImagesAreInertText() {
        String text="[click](https://example.invalid)\n![image](https://example.invalid/a.png)\n<script>alert(1)</script>\n**bold**";
        List<ResponseBlocks.Block> b=ResponseBlocks.parse(text);
        assertEquals(1,b.size());
        assertEquals(text,b.get(0).text);
        preserved(text,b);
    }
    @Test public void tablesQuotesRulesAndNestedListsKeepTheirSource() {
        String text="| Plan | Cost |\n|:---|---:|\n| A \\| B | $1 |\nAfter\n> quoted\n> more\n---\n- One\n  - Two\n3) Three\n";
        List<ResponseBlocks.Block> b=ResponseBlocks.parse(text);
        preserved(text,b);
        assertEquals(ResponseBlocks.Kind.TABLE,b.get(0).kind);
        assertEquals(List.of("A | B","$1"),ResponseBlocks.cells(b.get(0).text.split("\n")[1]));
        assertEquals("quoted\nmore",b.get(2).text);
        assertEquals(ResponseBlocks.Kind.RULE,b.get(3).kind);
        assertEquals("One",b.get(4).text); assertEquals("",b.get(4).language);
        assertEquals(1,b.get(5).level);
        assertEquals("3.",b.get(6).language);
        assertEquals(ResponseBlocks.Kind.TEXT,ResponseBlocks.parse("a | b\nnot a table").get(0).kind);
    }
    @Test public void codeInsideListItemsLosesOnlyItsIndent() {
        String text="1. Run\n   ```sh\n   if true; then\n     echo hi\n   fi\n   ```\n2. Done";
        List<ResponseBlocks.Block> b=ResponseBlocks.parse(text);
        assertEquals(3,b.size());
        assertEquals("if true; then\n  echo hi\nfi",b.get(1).text);
        assertEquals("sh",b.get(1).language);
        preserved(text,b);
    }
    @Test public void openFencesShowAsCodeOnlyWhileStreaming() {
        String text="Look:\n```kotlin\nval x = 1";
        List<ResponseBlocks.Block> live=ResponseBlocks.parse(text,true);
        assertEquals(ResponseBlocks.Kind.CODE,live.get(1).kind);
        assertEquals("val x = 1",live.get(1).text);
        preserved(text,live);
        assertEquals(1,ResponseBlocks.parse(text).size());
    }
    private static String marks(String s) {
        StringBuilder out=new StringBuilder();
        for (InlineMarks.Span x : InlineMarks.parse(s)) out.append(x.bold?"B":"").append(x.italic?"I":"")
                .append(x.code?"C":"").append(x.muted?"M":"").append('[').append(x.text).append(']');
        return out.toString();
    }
    @Test public void inlineMarksAreConservative() {
        assertEquals("[a ]B[bold][ ]I[it]C[x*y]",marks("a **bold** *it*`x*y`"));
        assertEquals("BI[both]",marks("***both***"));
        assertEquals("B[a ]BI[b]B[ c]",marks("**a *b* c**"));
        assertEquals("[2 * 3 * 4 and snake_case_name]",marks("2 * 3 * 4 and snake_case_name"));
        assertEquals("[open **never closed]",marks("open **never closed"));
        assertEquals("[see ][docs]M[ (example.invalid)]",marks("see [docs](https://example.invalid/a?b=c)"));
        assertEquals("[[x](javascript:alert(1))]",marks("[x](javascript:alert(1))"));
        assertEquals("[*literal*]",marks("\\*literal\\*"));
        assertEquals(1,InlineMarks.parse("*".repeat(20_000)).size());
        StringBuilder all=new StringBuilder();
        for (InlineMarks.Span x : InlineMarks.parse("*a ".repeat(5_000))) all.append(x.text);
        assertEquals("*a ".repeat(5_000),all.toString());
    }
    @Test public void codeTonesCoverTokensInOrderWithoutOverlap() {
        String code="def f(x):  # don't\n    return \"a#b\" + str(12)";
        List<CodeTones.Span> spans=CodeTones.of(code,"python");
        int last=0; StringBuilder seen=new StringBuilder();
        for (CodeTones.Span s : spans) { assertTrue(s.start>=last && s.end<=code.length()); last=s.end; seen.append(s.tone.name().charAt(0)); }
        assertEquals("KCKSN",seen.toString());
        assertTrue(CodeTones.of(code,"").isEmpty());
        assertTrue(CodeTones.of("x".repeat(30_000),"java").isEmpty());
        assertEquals(1,CodeTones.of("'unclosed \\","js").size()==0?1:0);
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
