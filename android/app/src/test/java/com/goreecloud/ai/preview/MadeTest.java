package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class MadeTest {
    @Test public void interactiveAnswersAndPagesAreNamed() {
        List<Made> made = Made.find("Try it:\n\n```iui\ninterface SplitBill version \"1.0\" {\n view { Heading(\"Split the \\\"bill\\\"\") }\n}\n```\n\nAnd a page:\n"
                + "```html\n<!doctype html>\n<html><head><title>Bake  sale</title></head></html>\n```\nDone");
        assertEquals(2, made.size());
        assertEquals(Made.Kind.INTERACTIVE, made.get(0).kind);
        assertEquals("Split the \"bill\"", made.get(0).title);
        assertEquals(Made.Kind.PAGE, made.get(1).kind);
        assertEquals("Bake sale", made.get(1).title);
    }

    @Test public void aNameStandsInForAMissingHeading() {
        assertEquals("Loan payment", Made.find("```iui\ninterface LoanPayment version \"1.0\" {}\n```").get(0).title);
        assertEquals("Web page", Made.find("```html\n<html></html>\n```").get(0).title);
    }

    @Test public void ordinaryCodeWordsAndCutOffAnswersAreNotMadeThings() {
        assertTrue(Made.find("```python\nprint('<html')\n```").isEmpty());
        assertTrue(Made.find("```html\n<b>Only a piece</b>\n```").isEmpty());
        assertTrue(Made.find("```iui\ninterface Never { view {").isEmpty());
        assertTrue(Made.find("Plain words about an interface.").isEmpty());
    }

    @Test public void theGistIsPlainWordsOnOneLine() {
        assertEquals("You need 14 boxes. White or gray grout?", Made.gist("## You need **14 boxes**.\n\n- White or `gray` grout?\n\n```iui\ninterface A {}\n```\n"));
        assertEquals("", Made.gist("```python\nprint(1)"));
        String gist = Made.gist("word ".repeat(100));
        assertTrue(gist.length() <= 161 && gist.endsWith("word\u2026"));
        assertEquals("snake_case stays 2 * 3", Made.gist("snake_case stays 2 * 3"));
    }
}
