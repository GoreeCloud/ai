package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

/** Finished files inside a reply: found where they are, named safely, and made only of what is in them. */
public class MadeFileTest {
    private static final String BUDGET = "| Item | Count | Price | Total |\n|---|---|---|---|\n| Soil | 4 | $8.50 | =B2*C2 |\n| Seeds | 6 | $2.25 | =B3*C3 |\n| Sum | | | =SUM(D2:D3) |";
    private static final String REPLY = "All three are ready.\n\n````xlsx Garden budget\n## Costs\n" + BUDGET + "\n\n## Notes\n| Note |\n|---|\n| Order early |\n````\n\n````pdf Letter to the town.pdf\nDear Sir or Madam,\n\nWe would like a garden.\n````\n````pptx \"Garden plan\"\n# Our garden\n- Beds\n# Costs\n| A | B |\n|---|---|\n| 1 | 2 |\n````\nSay what to change.";

    @Test public void filesAreFoundInOrderBetweenTheWords() throws Exception {
        List<MadeFile.Piece> all = MadeFile.split(REPLY);
        assertEquals(5, all.size());
        assertEquals("All three are ready.", all.get(0).words.trim()); assertEquals("Say what to change.", all.get(4).words);
        assertEquals("Garden budget.xlsx", all.get(1).file.name()); assertEquals("Letter to the town.pdf", all.get(2).file.name()); assertEquals("Garden plan.pptx", all.get(3).file.name());
        for (int i = 1; i < 4; i++) assertTrue(all.get(i).file.whole);
        assertEquals("2 sheets", all.get(1).file.make().said); assertEquals("2 slides", all.get(3).file.make().said);
        assertEquals("$47.50", sum(all.get(1).file)); assertEquals("a letter has no title of its own", "", all.get(2).file.draft().title);
        assertTrue(MadeFile.in(REPLY));
    }
    private static String sum(MadeFile file) { Workbook book = Workbook.read(file.text, file.title); Workbook.Sheet sheet = book.sheets.get(0); Workbook.Cell cell = sheet.at(3, 3); return Workbook.shown(cell.value, book.look(sheet, cell)); }

    @Test public void codeInsideAFileDoesNotEndIt() throws Exception {
        String body = "# Setup\n\n```sh\nmake all\n```\n\nThen rest.";
        for (String fence : new String[]{"````", "```", "~~~~"}) {
            List<MadeFile.Piece> all = MadeFile.split(fence + "docx Setup\n" + body + "\n" + fence + "\nDone");
            assertEquals(fence, 2, all.size()); assertEquals(body, all.get(0).file.text); assertEquals("Setup", all.get(0).file.draft().title); assertEquals("Word document", all.get(0).file.make().said);
        }
    }

    @Test public void anExampleInsideCodeIsNotAFile() {
        assertFalse(MadeFile.in("Write it so:\n~~~markdown\n```xlsx Name\n| A |\n```\n~~~\n")); assertFalse(MadeFile.in("```python\nprint(1)\n```")); assertFalse(MadeFile.in("Excel files end in xlsx.")); assertFalse(MadeFile.in("```xlsxreader\nx\n```"));
        String code = "```python\nprint(1)\n```\nEnd"; assertEquals(code, MadeFile.split(code).get(0).words);
    }

    @Test public void aFileThatIsStillWrittenOrWasCutOffIsNotWhole() {
        List<MadeFile.Piece> all = MadeFile.split("Here:\n````xlsx Budget\n| A | B |\n|---|---|\n| 1 |");
        assertEquals(2, all.size()); assertFalse(all.get(1).file.whole); assertEquals("Budget.xlsx", all.get(1).file.name());
        assertTrue("a cut off file is not listed", Made.find("````xlsx Budget\n| A |").isEmpty());
        for (int i = 0; i <= REPLY.length(); i++) MadeFile.split(REPLY.substring(0, i));
    }

    @Test public void namesAreSafeAndNeverEmpty() {
        String[][] all = {{"xlsx ../../etc/passwd", "etcpasswd.xlsx"}, {"docx", "Document.docx"}, {"xlsx", "Workbook.xlsx"}, {"pptx  ", "Slides.pptx"}, {"PDF name=\"My letter.PDF\"", "My letter.pdf"}, {"pdf a/b\\c:d", "abcd.pdf"}, {"docx \u202Egpj.exe", "gpjexe.docx"}};
        for (String[] one : all) assertEquals(one[0], one[1], MadeFile.split("```" + one[0] + "\nx\n```").get(0).file.name());
        assertTrue(MadeFile.split("```pdf " + new String(new char[400]).replace('\0', 'a') + "\nx\n```").get(0).file.name().length() <= 52);
    }

    @Test public void nothingIsMadeOfNothing() throws Exception {
        for (String end : new String[]{"xlsx", "docx", "pptx"}) assertNull(end, MadeFile.split("```" + end + " Empty\n\n```").get(0).file.make());
        assertNull("no table", MadeFile.split("```xlsx Words\nOnly words\n```").get(0).file.make());
        assertEquals("1 sheet, one formula kept as words", MadeFile.split("```xlsx A\n| A |\n|---|\n| =WEBSERVICE(\"http://x\") |\n```").get(0).file.make().said);
    }

    @Test public void onlySoManyFilesComeOutOfOneReply() {
        StringBuilder many = new StringBuilder(); for (int i = 0; i < 40; i++) many.append("```pdf A").append(i).append("\nx\n```\n");
        int files = 0; for (MadeFile.Piece one : MadeFile.split(many.toString())) if (one.file != null) files++;
        assertEquals(MadeFile.MOST, files);
    }

    @Test public void theAppKnowsWhenAFileIsWanted() {
        for (String yes : new String[]{"Make a budget for the garden in Excel", "I need an invoice as a PDF", "Turn this into slides", "write five slides for the family", "put it in Word", "Create a spreadsheet of my bills"}) { assertTrue(yes, MadeFile.wanted(yes)); assertTrue(yes, MadeFile.about(yes)); assertEquals(yes, SmartRouter.Kind.FILES, SmartRouter.kind(yes, 0, null)); }
        for (String no : new String[]{"How do I make a chart in Excel?", "Summarize this PDF", "Give me the main points of this PDF", "What is in the spreadsheet?", "Hello", "In other words, no"}) { assertFalse(no, MadeFile.wanted(no)); assertNotEquals(no, SmartRouter.Kind.FILES, SmartRouter.kind(no, 0, null)); }
        for (String may : new String[]{"Write a letter to the town", "Make me a checklist"}) assertTrue(may, MadeFile.about(may));
        for (String no : new String[]{"Hello", "What is four plus four?", "a word of thanks"}) assertFalse(no, MadeFile.about(no));
        assertEquals("a change belongs with the file", SmartRouter.Kind.FILES, SmartRouter.kind("Add 10 percent", 0, SmartRouter.Kind.FILES));
        assertTrue(MadeFile.split(MadeFile.GUIDE).get(1).file.whole);
    }

    @Test public void aReplyWithAFileCanBecomeADocument() {
        Doc.Draft one = Doc.kept("Here it is.\n````docx Packing list\n- Tent\n- Lamp\n````", "Trip"); assertEquals("Packing list", one.title); assertEquals("Here it is.\n\n- Tent\n- Lamp", one.body);
        assertEquals("Trip", Doc.kept(REPLY, "Trip").title); assertTrue(Doc.kept(REPLY, "Trip").body.contains("| Soil | 4 |"));
        assertEquals("nothing changes without one", "Plain.", Doc.kept("Plain.", "Trip").body);
    }

    @Test public void listsAndTheVoiceNameFilesInsteadOfReadingThem() {
        List<Made> made = Made.find(REPLY); assertEquals(3, made.size());
        assertEquals(Made.Kind.FILE, made.get(0).kind); assertEquals("Garden budget", made.get(0).title); assertEquals(MadeFile.Type.EXCEL, made.get(0).type);
        assertEquals("All three are ready. Say what to change.", Made.gist(REPLY));
        String said = Spoken.plain(REPLY); assertTrue(said, said.contains("Garden budget is on the screen, as a file for Excel.")); assertFalse(said, said.contains("Soil"));
        assertTrue(Spoken.plain("```iui\ninterface A {}\n```").contains("something to try"));
    }
}
