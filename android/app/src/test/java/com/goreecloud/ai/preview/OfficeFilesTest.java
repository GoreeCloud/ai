package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.Test;

/** Files for Word, Excel and PowerPoint: right sums, whole files, and nothing in them that could run or lead somewhere. */
public class OfficeFilesTest {
    private static Workbook sums(String... cells) { StringBuilder all = new StringBuilder("| A | B | C |\n|---|---|---|\n"); for (int i = 0; i < cells.length; i += 3) all.append("| ").append(cells[i]).append(" | ").append(cells[i + 1]).append(" | ").append(cells[i + 2]).append(" |\n"); return Workbook.read(all.toString(), "Test"); }
    private static String at(Workbook book, int row, int column) { Workbook.Sheet sheet = book.sheets.get(0); Workbook.Cell cell = sheet.at(row - 1, column); return Workbook.shown(cell.value, book.look(sheet, cell)); }
    private static String one(String formula) { return at(sums("2", "3", "x", "$10.50", "20%", formula), 3, 2); }

    private static Map<String, String> open(byte[] file) throws Exception {
        Map<String, String> parts = new LinkedHashMap<>();
        javax.xml.parsers.DocumentBuilderFactory reader = javax.xml.parsers.DocumentBuilderFactory.newInstance(); reader.setNamespaceAware(true);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] part = new byte[4096]; for (int n; (n = zip.read(part)) > 0; ) out.write(part, 0, n);
                reader.newDocumentBuilder().parse(new ByteArrayInputStream(out.toByteArray())); // Whole XML, or it throws.
                assertNull("a part twice", parts.put(entry.getName(), out.toString("UTF-8")));
            }
        }
        // Everything that is named is there, and nothing leads out of the file.
        for (Map.Entry<String, String> part : parts.entrySet()) {
            assertFalse(part.getKey(), part.getValue().contains("TargetMode"));
            if (!part.getKey().endsWith(".rels")) continue;
            String folder = part.getKey().replace("_rels/", "").replaceAll("[^/]*$", "");
            java.util.regex.Matcher to = java.util.regex.Pattern.compile("Target=\"([^\"]*)\"").matcher(part.getValue());
            while (to.find()) assertTrue(part.getKey() + " " + to.group(1), parts.containsKey(java.net.URI.create(folder + to.group(1)).normalize().toString()));
        }
        java.util.regex.Matcher named = java.util.regex.Pattern.compile("PartName=\"/([^\"]*)\"").matcher(parts.get("[Content_Types].xml")); while (named.find()) assertTrue(named.group(1), parts.containsKey(named.group(1)));
        return parts;
    }

    @Test public void sumsAreWorkedOutLikeASpreadsheet() {
        String[][] all = {{"=A2+B2*2", "8"}, {"=(A2+B2)*2", "10"}, {"=A3*2", "$21.00"}, {"=A3*B3", "$2.10"}, {"=SUM(A2:B2)", "5"}, {"=AVERAGE(A2:B2)", "2.5"}, {"=MAX(A2,B2,7)", "7"}, {"=ROUND(2.345,2)", "2.35"}, {"=ROUNDDOWN(-2.7,0)", "-2"}, {"=-2^2", "4"}, {"=2^3^2", "64"}, {"=10%", "0.1"},
            {"=0.1+0.2=0.3", "FALSE"}, {"=SUM(0.1,0.2)=0.3", "TRUE"}, {"=IF(A2<B2,\"less\",\"more\")", "less"}, {"=IF(A2>B2,1)", "FALSE"}, {"=\"a\"&\"b \"\"c\"\"\"", "ab \"c\""}, {"=COUNTIF(A2:B2,\">2\")", "1"}, {"=SUMIF(A2:A3,\">5\",B2:B3)", "20%"}, {"=SUMPRODUCT(A2:A3,B2:B3)", "$8.10"}, {"=IFERROR(1/0,\"none\")", "none"},
            {"=1/0", "#DIV/0!"}, {"=A2+C2", "#VALUE!"}, {"=SQRT(-1)", "#NUM!"}, {"=MOD(-3,2)", "1"}, {"=AND(TRUE,A2=2)", "TRUE"}, {"=NOT(A2=2)", "FALSE"}, {"=Z99", "0"}, {"=COUNTA(A2:C2)", "3"}, {"=PMT(0.01;12;1000)", "-88.8487886783"}, {"=Missing!A1", "#REF!"}, {"=$A$2", "2"}, {"=C3", "#REF!"}, {"=SUM(C2:C3)", "#REF!"}};
        for (String[] pair : all) assertEquals(pair[0], pair[1], one(pair[0]));
        assertEquals("a formula written earlier than what it needs", "6", at(sums("=B2+1", "=C2*1", "5"), 2, 0));
        assertEquals("a share", "50.0%", at(sums("$5", "$10", "=A2/B2"), 2, 2)); assertEquals("days", "31", at(sums("2027-01-01", "2027-02-01", "=B2-A2"), 2, 2));
    }

    @Test public void onlyKnownFormulasAreFormulas() throws Exception {
        for (String bad : new String[]{"=HYPERLINK(\"http://x\",\"y\")", "=WEBSERVICE(\"http://x\")", "=cmd|'/c calc'!A1", "=[1]Sheet!A1", "=SUM(A1:A2", "=A1:B2 C3", "=1+", "=NOW()", "=SUM()", "=IF(1)", "=A0", "=ZZZ1", "=\"open", "=INDIRECT(\"A1\")", "==1"}) {
            Workbook book = sums(bad, "1", "2"); assertEquals(bad, Workbook.Kind.TEXT, book.sheets.get(0).at(1, 0).kind); assertEquals(1, book.refused);
            String sheet = open(OfficeFiles.excel(book)).get("xl/worksheets/sheet1.xml"); assertFalse(bad, sheet.contains("<f>")); assertTrue(sheet.contains("inlineStr"));
        }
        assertEquals("not a formula in other programs either", Workbook.Kind.TEXT, sums("+cmd", "@SUM(1)", "-x").sheets.get(0).at(1, 0).kind);
        StringBuilder deep = new StringBuilder("="); for (int i = 0; i < 400; i++) deep.append('('); assertEquals(1, sums(deep + "1", "", "").refused);
        StringBuilder signs = new StringBuilder("="); for (int i = 0; i < 400; i++) signs.append('-'); assertEquals(1, sums(signs + "1", "", "").refused);
    }

    @Test public void aRingOfFormulasAndHugeSumsEnd() {
        assertEquals("#REF!", at(sums("=B2", "=A2", ""), 2, 0));
        String[] chain = new String[900]; for (int i = 0; i < 300; i++) { chain[3 * i] = "=SUM(A1:A2000)+A" + (i + 3); chain[3 * i + 1] = chain[3 * i + 2] = "1"; }
        long start = System.nanoTime(); sums(chain); assertTrue("ends soon", System.nanoTime() - start < 5_000_000_000L);
        StringBuilder huge = new StringBuilder("| A | B | C |\n|---|---|---|\n"); for (int i = 0; i < 1_900; i++) huge.append("| 1 | 1 | =SUM(A1:B2000) |\n");
        assertEquals("too much work ends as a mistake", "#NUM!", at(Workbook.read(huge.toString(), "x"), 1_900, 2));
    }

    @Test public void numbersLookAsTheyWereWritten() {
        String[][] all = {{"1,240", "1,240"}, {"$1,240.5", "$1,240.50"}, {"-$3", "-$3.00"}, {"\u20ac5", "\u20ac5.00"}, {"7.5%", "7.5%"}, {"12%", "12%"}, {"3.14", "3.14"}, {"007", "007"}, {"555-1234", "555-1234"}, {"2027-02-30", "2027-02-30"}, {"1.2.3", "1.2.3"}, {"12 apples", "12 apples"}, {"$007", "$7.00"}, {"**5**", "5"}, {"a \\| b", "a | b"}};
        for (String[] pair : all) assertEquals(pair[0], pair[1], at(sums(pair[0], "", ""), 2, 0));
        assertEquals("a phone number stays words", Workbook.Kind.TEXT, sums("0123456", "", "").sheets.get(0).at(1, 0).kind);
        assertNull(Workbook.read("Only words\n\nand more", "x"));
    }

    @Test public void excelHoldsEverySheetAndEverySum() throws Exception {
        Workbook book = Workbook.read("# Garden: 'plan'?\n| Item | Price |\n|--|--|\n| Soil & <sand> | $5.00 |\n| **Total** | **=SUM(B2:B2)** |\n\n# garden   plan\n| x |\n|--|\n| ='Garden plan'!B3 |\n| =(B2+1)*2-(3-(2-1)) |", "Budget");
        assertEquals("Garden plan", book.sheets.get(0).name.replaceAll(" +", " ")); assertEquals(2, book.sheets.size()); assertNotEquals(book.sheets.get(0).name.toLowerCase(Locale.ROOT), book.sheets.get(1).name.toLowerCase(Locale.ROOT));
        Map<String, String> file = open(OfficeFiles.excel(book));
        String first = file.get("xl/worksheets/sheet1.xml"); assertTrue(first, first.contains("Soil &amp; &lt;sand&gt;")); assertTrue(first, first.contains("<f>SUM(B2:B2)</f><v>5</v>"));
        assertTrue(file.get("xl/worksheets/sheet2.xml"), file.get("xl/worksheets/sheet2.xml").contains("<f>(B2+1)*2-(3-(2-1))</f><v>0</v>"));
        TimeZone here = TimeZone.getDefault();
        try { TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")); byte[] far = OfficeFiles.excel(book); TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago")); assertArrayEquals("nothing about when or where", far, OfficeFiles.excel(book)); } finally { TimeZone.setDefault(here); }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(OfficeFiles.excel(book)))) { Calendar day = Calendar.getInstance(); day.setTimeInMillis(zip.getNextEntry().getTime()); assertEquals(1980, day.get(Calendar.YEAR)); }
    }

    @Test public void wordAndSlidesAreWholeWhateverIsWritten() throws Exception {
        String odd = "# One & <two>\n\nWords \u0001\ud83d\ude80 with **bold** and [a link](https://example.com/?a=1&b=2)\n\n- a\n  - b\n1. c\n2. d\n\n---\n\n1. new\n\n| A | B |\n|--|--|\n| 1 | <x> |\n\n> said\n\n```\n<b>\n```\n\n- [x] done\n- [ ] open\n\n## Small\n\n# Next\n";
        Map<String, String> word = open(OfficeFiles.word("Title \"&\"", Doc.read(odd)));
        String body = word.get("word/document.xml"); assertTrue(body.contains("Title &quot;&amp;&quot;")); assertTrue(body.contains("\ud83d\ude80")); assertTrue(body.contains("<w:numId w:val=\"3\"/>")); assertFalse("no more lists than there are", word.get("word/numbering.xml").contains("w:numId=\"4\""));
        List<OfficeFiles.Slide> slides = OfficeFiles.slides("Talk", odd); assertEquals(2, slides.size()); assertEquals("One & <two>", slides.get(0).title);
        Map<String, String> talk = open(OfficeFiles.slides(slides)); assertTrue(talk.containsKey("ppt/slides/slide2.xml")); assertFalse(talk.containsKey("ppt/slides/slide3.xml")); assertTrue(talk.get("ppt/slides/slide1.xml").contains("<a:tbl>"));
        assertEquals("Talk", OfficeFiles.slides("Talk", "Only words").get(0).title); assertEquals(1, OfficeFiles.slides("Talk", "").size());
        open(OfficeFiles.word("", Doc.read(""))); open(OfficeFiles.slides(OfficeFiles.slides("Empty", "")));
        for (Map<String, String> file : Arrays.asList(word, talk)) for (String part : file.keySet()) assertFalse("nothing about who or when", part.startsWith("docProps"));
    }
}
