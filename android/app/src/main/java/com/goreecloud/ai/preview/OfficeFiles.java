package com.goreecloud.ai.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Word, Excel and PowerPoint files, written on the phone from words and tables. No program is asked for them and nothing
 * leaves the phone. They hold no macros, no links to other files and nothing about the phone or the person.
 */
final class OfficeFiles {
    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n", OFFICE = "http://schemas.openxmlformats.org/", REL = OFFICE + "officeDocument/2006/relationships";
    static final String GREEN = "0E5C40", INK = "0F241B", SOFT = "50655B", LINE = "C9D9D0", MIST = "EEF5F0";
    private OfficeFiles() { }

    /** Text for a file. Signs that XML cannot hold are left out. */
    static String xml(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i); i += Character.charCount(c);
            switch (c) {
                case '&': out.append("&amp;"); break; case '<': out.append("&lt;"); break; case '>': out.append("&gt;"); break; case '"': out.append("&quot;"); break;
                default: if (c >= 0x20 && c < 0xD800 || c == '\n' || c == '\t' || c >= 0xE000 && c <= 0xFFFD || c >= 0x10000) out.appendCodePoint(c);
            }
        }
        return out.toString();
    }

    private static byte[] zip(Map<String, String> parts) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        long day = new java.util.GregorianCalendar(1980, 0, 1).getTimeInMillis(); // Says nothing about when it was made.
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> part : parts.entrySet()) {
                ZipEntry entry = new ZipEntry(part.getKey());
                entry.setTime(day); // Files keep the time on the clock, so a fixed moment would tell the time zone.
                zip.putNextEntry(entry); zip.write((HEAD + part.getValue()).getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    private static String types(String... all) {
        StringBuilder out = new StringBuilder("<Types xmlns=\"" + OFFICE + "package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>");
        for (int i = 0; i < all.length; i += 2) out.append("<Override PartName=\"/").append(all[i]).append("\" ContentType=\"application/vnd.openxmlformats-officedocument.").append(all[i + 1]).append("+xml\"/>");
        return out.append("</Types>").toString();
    }
    private static String links(String... all) {
        StringBuilder out = new StringBuilder("<Relationships xmlns=\"" + OFFICE + "package/2006/relationships\">");
        for (int i = 0; i < all.length; i += 3) out.append("<Relationship Id=\"").append(all[i]).append("\" Type=\"" + REL + "/").append(all[i + 1]).append("\" Target=\"").append(all[i + 2]).append("\"/>");
        return out.append("</Relationships>").toString();
    }
    private static String times(String what, int often) { StringBuilder out = new StringBuilder(); for (int i = 0; i < often; i++) out.append(what); return out.toString(); }

    // ---------------------------------------------------------------- Excel

    static byte[] excel(Workbook book) throws IOException {
        Map<String, String> parts = new LinkedHashMap<>();
        List<String> types = new ArrayList<>(), links = new ArrayList<>();
        StringBuilder sheets = new StringBuilder();
        Workbook.Look[] looks = Workbook.Look.values();
        types.add("xl/workbook.xml"); types.add("spreadsheetml.sheet.main"); types.add("xl/styles.xml"); types.add("spreadsheetml.styles");
        for (int i = 0; i < book.sheets.size(); i++) {
            String file = "worksheets/sheet" + (i + 1) + ".xml";
            types.add("xl/" + file); types.add("spreadsheetml.worksheet");
            links.add("rId" + (i + 1)); links.add("worksheet"); links.add(file);
            sheets.append("<sheet name=\"").append(xml(book.sheets.get(i).name)).append("\" sheetId=\"").append(i + 1).append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        links.add("rId" + (book.sheets.size() + 1)); links.add("styles"); links.add("styles.xml");
        parts.put("[Content_Types].xml", types(types.toArray(new String[0])));
        parts.put("_rels/.rels", links("rId1", "officeDocument", "xl/workbook.xml"));
        parts.put("xl/workbook.xml", "<workbook xmlns=\"" + OFFICE + "spreadsheetml/2006/main\" xmlns:r=\"" + REL + "\"><sheets>" + sheets + "</sheets><calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", links(links.toArray(new String[0])));
        // Every look once plain and once bold, and the row with the names of the columns at the end.
        StringBuilder styles = new StringBuilder();
        int[] formats = {0, 3, 4, 170, 171, 172, 9, 173, 174};
        for (int bold = 0; bold < 2; bold++) for (int format : formats) styles.append("<xf numFmtId=\"").append(format).append("\" fontId=\"").append(bold).append("\" fillId=\"0\" borderId=\"").append(bold).append("\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment vertical=\"top\" wrapText=\"1\"/></xf>");
        for (String side : new String[]{"left", "right"}) styles.append("<xf numFmtId=\"0\" fontId=\"2\" fillId=\"2\" borderId=\"0\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyAlignment=\"1\"><alignment horizontal=\"").append(side).append("\" vertical=\"center\" wrapText=\"1\"/></xf>");
        String font = "<sz val=\"11\"/><color rgb=\"FF%s\"/><name val=\"Calibri\"/><family val=\"2\"/>";
        parts.put("xl/styles.xml", "<styleSheet xmlns=\"" + OFFICE + "spreadsheetml/2006/main\"><numFmts count=\"5\"><numFmt numFmtId=\"170\" formatCode=\"&quot;$&quot;#,##0.00\"/><numFmt numFmtId=\"171\" formatCode=\"[$\u20ac-2]#,##0.00\"/><numFmt numFmtId=\"172\" formatCode=\"[$\u00a3-809]#,##0.00\"/><numFmt numFmtId=\"173\" formatCode=\"0.0%\"/><numFmt numFmtId=\"174\" formatCode=\"yyyy\\-mm\\-dd\"/></numFmts>"
            + "<fonts count=\"3\"><font>" + font.replace("%s", INK) + "</font><font><b/>" + font.replace("%s", INK) + "</font><font><b/>" + font.replace("%s", "FFFFFF") + "</font></fonts>"
            + "<fills count=\"3\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill><fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF" + GREEN + "\"/><bgColor indexed=\"64\"/></patternFill></fill></fills>"
            + "<borders count=\"2\"><border><left/><right/><top/><bottom/><diagonal/></border><border><left/><right/><top style=\"thin\"><color rgb=\"FF" + GREEN + "\"/></top><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
            + "<cellXfs count=\"" + (2 * formats.length + 2) + "\">" + styles + "</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>");
        for (int i = 0; i < book.sheets.size(); i++) {
            Workbook.Sheet sheet = book.sheets.get(i);
            StringBuilder rows = new StringBuilder(), columns = new StringBuilder();
            int[] wide = new int[Math.max(1, sheet.columns())];
            for (int r = 0; r < sheet.rows.size(); r++) {
                rows.append("<row r=\"").append(r + 1).append(r == 0 ? "\" ht=\"22\" customHeight=\"1\">" : "\">");
                List<Workbook.Cell> row = sheet.rows.get(r);
                boolean sum = r > 0 && !row.isEmpty() && row.get(0).bold; // The line above a total goes across all of it.
                for (int c = 0; c < (sum ? wide.length : row.size()); c++) {
                    Workbook.Cell cell = sheet.at(r, c);
                    Workbook.Look look = book.look(sheet, cell);
                    String at = Workbook.name(c) + (r + 1);
                    int style = r == 0 ? 2 * formats.length + (numbers(sheet, c) ? 1 : 0) : look.ordinal() + (cell.bold || sum ? looks.length : 0);
                    wide[c] = Math.max(wide[c], Math.min(60, Workbook.shown(cell.value, look).length() + (r == 0 ? 2 : 0)));
                    if (cell.kind == Workbook.Kind.EMPTY) { if (r == 0 || cell.bold || sum) rows.append("<c r=\"").append(at).append("\" s=\"").append(style).append("\"/>"); continue; }
                    rows.append("<c r=\"").append(at).append("\" s=\"").append(style).append('"');
                    if (cell.kind == Workbook.Kind.TEXT) { rows.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(xml(cell.text)).append("</t></is></c>"); continue; }
                    Object value = cell.value;
                    String kind = value instanceof String ? " t=\"str\"" : value instanceof Boolean ? " t=\"b\"" : value instanceof Workbook.Wrong ? " t=\"e\"" : "";
                    rows.append(kind).append('>');
                    if (cell.kind == Workbook.Kind.FORMULA) rows.append("<f>").append(xml(Workbook.formula(cell))).append("</f>");
                    rows.append("<v>").append(value instanceof Double ? Double.toString((Double) value).replace(".0E", "E").replaceAll("\\.0$", "") : value instanceof Boolean ? (Boolean) value ? "1" : "0" : xml(value.toString())).append("</v></c>");
                }
                rows.append("</row>");
            }
            for (int c = 0; c < wide.length; c++) columns.append("<col min=\"").append(c + 1).append("\" max=\"").append(c + 1).append("\" width=\"").append(Math.max(9, wide[c] + 3)).append("\" customWidth=\"1\"/>");
            parts.put("xl/worksheets/sheet" + (i + 1) + ".xml", "<worksheet xmlns=\"" + OFFICE + "spreadsheetml/2006/main\"><sheetPr><pageSetUpPr fitToPage=\"1\"/></sheetPr><sheetViews><sheetView showGridLines=\"" + (sheet.rows.size() > 1 ? 1 : 0) + "\" workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><sheetFormatPr defaultRowHeight=\"15\"/>"
                + "<cols>" + columns + "</cols><sheetData>" + rows + "</sheetData><pageMargins left=\"0.6\" right=\"0.6\" top=\"0.7\" bottom=\"0.7\" header=\"0.3\" footer=\"0.3\"/><pageSetup orientation=\"" + (wide.length > 6 ? "landscape" : "portrait") + "\" fitToWidth=\"1\" fitToHeight=\"0\"/></worksheet>");
        }
        return zip(parts);
    }

    /** True when a column holds numbers, so that its name stands over them on the right. */
    private static boolean numbers(Workbook.Sheet sheet, int column) {
        int yes = 0, no = 0;
        for (int r = 1; r < sheet.rows.size(); r++) { Object value = sheet.at(r, column).value; if (value instanceof Double) yes++; else if (value instanceof String) no++; }
        return yes > no;
    }
    private static final String FIGURE = "[-+\u2212$\u20ac\u00a3]*[\\d.,]+%?";
    private static boolean figures(List<List<String>> rows, int column) {
        int yes = 0, no = 0;
        for (List<String> row : rows.subList(1, rows.size())) { String said = row.get(column).replace("**", ""); if (said.matches(FIGURE)) yes++; else if (!said.isEmpty()) no++; }
        return yes > no;
    }

    // ---------------------------------------------------------------- Word

    static byte[] word(String title, List<Doc.Block> blocks) throws IOException {
        StringBuilder body = new StringBuilder();
        if (title != null && !title.isEmpty()) paragraph(body, "Title", "", title, false);
        int lists = 0; Doc.Kind before = null;
        for (Doc.Block one : blocks) {
            boolean numbers = one.kind == Doc.Kind.NUMBER;
            if (numbers && !(before == Doc.Kind.NUMBER || before == Doc.Kind.BULLET && one.level == 0 && lists > 0 && nested(blocks, one))) lists++;
            switch (one.kind) {
                case BIG: paragraph(body, "Heading1", "", one.text, false); break;
                case SMALL: paragraph(body, "Heading2", "", one.text, false); break;
                case BULLET: paragraph(body, "ListParagraph", "<w:numPr><w:ilvl w:val=\"" + one.level + "\"/><w:numId w:val=\"1\"/></w:numPr>", one.text, false); break;
                case NUMBER: paragraph(body, "ListParagraph", "<w:numPr><w:ilvl w:val=\"" + one.level + "\"/><w:numId w:val=\"" + (1 + lists) + "\"/></w:numPr>", one.text, false); break;
                case TODO: case DONE: paragraph(body, "ListParagraph", "<w:ind w:left=\"" + (360 + 360 * one.level) + "\" w:hanging=\"360\"/>", (one.kind == Doc.Kind.DONE ? "\u2611" : "\u2610") + "\u00a0 " + one.text, false); break;
                case QUOTE: paragraph(body, "Quote", "", one.text, false); break;
                case CODE: for (String line : one.text.split("\n", -1)) paragraph(body, "Code", "", line, true); break;
                case LINE: body.append("<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"" + LINE + "\"/></w:pBdr></w:pPr></w:p>"); break;
                case TABLE: grid(body, one.rows); break;
                default: paragraph(body, "Normal", "", one.text, false);
            }
            before = one.kind;
        }
        Map<String, String> parts = new LinkedHashMap<>();
        String w = " xmlns:w=\"" + OFFICE + "wordprocessingml/2006/main\"";
        parts.put("[Content_Types].xml", types("word/document.xml", "wordprocessingml.document.main", "word/styles.xml", "wordprocessingml.styles", "word/numbering.xml", "wordprocessingml.numbering"));
        parts.put("_rels/.rels", links("rId1", "officeDocument", "word/document.xml"));
        parts.put("word/document.xml", "<w:document" + w + "><w:body>" + body + "<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"1296\" w:right=\"1296\" w:bottom=\"1296\" w:left=\"1296\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");
        parts.put("word/_rels/document.xml.rels", links("rId1", "styles", "styles.xml", "rId2", "numbering", "numbering.xml"));
        StringBuilder numbering = new StringBuilder("<w:numbering" + w + ">");
        for (int kind = 0; kind < 2; kind++) {
            numbering.append("<w:abstractNum w:abstractNumId=\"").append(kind).append("\"><w:multiLevelType w:val=\"hybridMultilevel\"/>");
            for (int level = 0; level <= Doc.MAX_LEVEL; level++) numbering.append("<w:lvl w:ilvl=\"").append(level).append("\"><w:start w:val=\"1\"/><w:numFmt w:val=\"").append(kind == 0 ? "bullet" : level % 2 == 0 ? "decimal" : "lowerLetter").append("\"/><w:lvlText w:val=\"").append(kind == 0 ? level % 2 == 0 ? "\u2022" : "\u2013" : "%" + (level + 1) + ".").append("\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"").append(360 + 360 * level).append("\" w:hanging=\"360\"/></w:pPr></w:lvl>");
            numbering.append("</w:abstractNum>");
        }
        numbering.append("<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>");
        for (int i = 1; i <= lists; i++) numbering.append("<w:num w:numId=\"").append(1 + i).append("\"><w:abstractNumId w:val=\"1\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride></w:num>");
        parts.put("word/numbering.xml", numbering.append("</w:numbering>").toString());
        parts.put("word/styles.xml", "<w:styles" + w + "><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Calibri\"/><w:color w:val=\"" + INK + "\"/><w:sz w:val=\"23\"/><w:szCs w:val=\"23\"/><w:lang w:val=\"en-US\"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after=\"140\" w:line=\"288\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>"
            + style("Normal", "Normal", "", "", true) + style("Title", "Title", "<w:keepNext/><w:spacing w:after=\"240\" w:line=\"240\" w:lineRule=\"auto\"/>", "<w:b/><w:color w:val=\"" + GREEN + "\"/><w:sz w:val=\"48\"/>", false)
            + style("Heading1", "heading 1", "<w:keepNext/><w:keepLines/><w:spacing w:before=\"340\" w:after=\"110\" w:line=\"240\" w:lineRule=\"auto\"/><w:outlineLvl w:val=\"0\"/>", "<w:b/><w:color w:val=\"" + GREEN + "\"/><w:sz w:val=\"32\"/>", false)
            + style("Heading2", "heading 2", "<w:keepNext/><w:keepLines/><w:spacing w:before=\"260\" w:after=\"80\" w:line=\"240\" w:lineRule=\"auto\"/><w:outlineLvl w:val=\"1\"/>", "<w:b/><w:sz w:val=\"26\"/>", false)
            + style("ListParagraph", "List Paragraph", "<w:spacing w:after=\"70\"/>", "", false) + style("Quote", "Quote", "<w:pBdr><w:left w:val=\"single\" w:sz=\"18\" w:space=\"12\" w:color=\"" + LINE + "\"/></w:pBdr><w:ind w:left=\"360\"/>", "<w:i/><w:color w:val=\"" + SOFT + "\"/>", false)
            + style("Code", "Code", "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"" + MIST + "\"/><w:spacing w:after=\"0\" w:line=\"260\" w:lineRule=\"auto\"/>", "<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" w:cs=\"Consolas\"/><w:sz w:val=\"19\"/>", false) + "</w:styles>");
        return zip(parts);
    }
    /** True when this number goes on a list that had bullets under its last number. */
    private static boolean nested(List<Doc.Block> all, Doc.Block now) {
        for (int i = all.indexOf(now) - 1; i >= 0; i--) { Doc.Block one = all.get(i); if (one.kind == Doc.Kind.NUMBER) return true; if (!one.kind.isList() || one.level == 0) return false; }
        return false;
    }
    private static String style(String id, String name, String paragraph, String run, boolean usual) {
        return "<w:style w:type=\"paragraph\"" + (usual ? " w:default=\"1\"" : "") + " w:styleId=\"" + id + "\"><w:name w:val=\"" + name + "\"/>" + (usual ? "" : "<w:basedOn w:val=\"Normal\"/>") + "<w:qFormat/>" + (paragraph.isEmpty() ? "" : "<w:pPr>" + paragraph + "</w:pPr>") + (run.isEmpty() ? "" : "<w:rPr>" + run + "</w:rPr>") + "</w:style>";
    }
    private static void paragraph(StringBuilder out, String style, String more, String text, boolean exact) {
        out.append("<w:p><w:pPr><w:pStyle w:val=\"").append(style).append("\"/>").append(more).append("</w:pPr>");
        runs(out, text, exact, false);
        out.append("</w:p>");
    }
    private static void runs(StringBuilder out, String text, boolean exact, boolean bold) {
        List<InlineMarks.Span> spans = new ArrayList<>();
        if (exact) spans.add(new InlineMarks.Span(text, false, false, false, false)); else spans = InlineMarks.parse(text);
        for (InlineMarks.Span one : spans) if (!one.text.isEmpty()) {
            String look = (one.code ? "<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" w:cs=\"Consolas\"/>" : "") + (one.bold || bold ? "<w:b/>" : "") + (one.italic ? "<w:i/>" : "") + (one.muted ? "<w:color w:val=\"" + SOFT + "\"/>" : "");
            out.append("<w:r>").append(look.isEmpty() ? "" : "<w:rPr>" + look + "</w:rPr>").append("<w:t xml:space=\"preserve\">").append(xml(one.text)).append("</w:t></w:r>");
        }
    }
    private static void grid(StringBuilder out, List<List<String>> rows) {
        int wide = rows.get(0).size(), all = 9_648; int[] most = new int[wide]; long sum = 0;
        for (List<String> row : rows) for (int c = 0; c < wide; c++) most[c] = Math.max(most[c], Math.min(48, row.get(c).length() + 3));
        for (int one : most) sum += Math.max(6, one);
        out.append("<w:tbl><w:tblPr><w:tblW w:w=\"").append(all).append("\" w:type=\"dxa\"/><w:tblBorders><w:top w:val=\"single\" w:sz=\"8\" w:space=\"0\" w:color=\"" + GREEN + "\"/><w:bottom w:val=\"single\" w:sz=\"8\" w:space=\"0\" w:color=\"" + GREEN + "\"/><w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"" + LINE + "\"/></w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:top w:w=\"70\" w:type=\"dxa\"/><w:left w:w=\"90\" w:type=\"dxa\"/><w:bottom w:w=\"70\" w:type=\"dxa\"/><w:right w:w=\"90\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>");
        int[] width = new int[wide];
        for (int c = 0; c < wide; c++) { width[c] = (int) (all * (long) Math.max(6, most[c]) / sum); out.append("<w:gridCol w:w=\"").append(width[c]).append("\"/>"); }
        out.append("</w:tblGrid>");
        for (int r = 0; r < rows.size(); r++) {
            out.append("<w:tr><w:trPr><w:cantSplit/>").append(r == 0 ? "<w:tblHeader/>" : "").append("</w:trPr>");
            for (int c = 0; c < wide; c++) {
                String text = rows.get(r).get(c);
                out.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(width[c]).append("\" w:type=\"dxa\"/>").append(r == 0 ? "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"" + MIST + "\"/>" : "").append("</w:tcPr><w:p><w:pPr><w:spacing w:after=\"0\" w:line=\"252\" w:lineRule=\"auto\"/>").append(figures(rows, c) ? "<w:jc w:val=\"right\"/>" : "").append("</w:pPr>");
                runs(out, text, false, r == 0); out.append("</w:p></w:tc>");
            }
            out.append("</w:tr>");
        }
        out.append("</w:tbl><w:p><w:pPr><w:spacing w:after=\"60\" w:line=\"120\" w:lineRule=\"auto\"/></w:pPr></w:p>");
    }

    // ---------------------------------------------------------------- PowerPoint

    static final class Slide { final String title; final List<Doc.Block> body = new ArrayList<>(); Slide(String title) { this.title = title; } }
    /** Every "# " begins a slide. What comes before the first one is on a slide with the name of the file. */
    static List<Slide> slides(String title, String markdown) {
        List<Slide> all = new ArrayList<>();
        // Only one # begins a slide. Two are a heading on it.
        for (Doc.Block one : Doc.read(markdown.replaceAll("(?m)^##(?=[ \\t])", "###"))) {
            if (one.kind == Doc.Kind.LINE) continue;
            if (one.kind == Doc.Kind.BIG) { if (all.size() == 100) break; all.add(new Slide(one.text)); continue; }
            if (all.isEmpty()) all.add(new Slide(title));
            all.get(all.size() - 1).body.add(one);
        }
        if (all.isEmpty()) all.add(new Slide(title));
        return all;
    }
    private static final int WIDE = 12_192_000, HIGH = 6_858_000, EDGE = 760_000;
    static byte[] slides(List<Slide> slides) throws IOException {
        Map<String, String> parts = new LinkedHashMap<>();
        List<String> types = new ArrayList<>(), links = new ArrayList<>(); StringBuilder ids = new StringBuilder();
        String ns = " xmlns:a=\"" + OFFICE + "drawingml/2006/main\" xmlns:r=\"" + REL + "\" xmlns:p=\"" + OFFICE + "presentationml/2006/main\"";
        String[] fixed = {"ppt/presentation.xml", "presentationml.presentation.main", "ppt/slideMasters/slideMaster1.xml", "presentationml.slideMaster", "ppt/slideLayouts/slideLayout1.xml", "presentationml.slideLayout", "ppt/theme/theme1.xml", "theme"};
        types.addAll(java.util.Arrays.asList(fixed)); links.add("rId1"); links.add("slideMaster"); links.add("slideMasters/slideMaster1.xml");
        for (int i = 0; i < slides.size(); i++) { types.add("ppt/slides/slide" + (i + 1) + ".xml"); types.add("presentationml.slide"); links.add("rId" + (i + 2)); links.add("slide"); links.add("slides/slide" + (i + 1) + ".xml"); ids.append("<p:sldId id=\"").append(256 + i).append("\" r:id=\"rId").append(i + 2).append("\"/>"); }
        parts.put("[Content_Types].xml", types(types.toArray(new String[0])));
        parts.put("_rels/.rels", links("rId1", "officeDocument", "ppt/presentation.xml"));
        parts.put("ppt/presentation.xml", "<p:presentation" + ns + "><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>" + ids + "</p:sldIdLst><p:sldSz cx=\"" + WIDE + "\" cy=\"" + HIGH + "\"/><p:notesSz cx=\"" + HIGH + "\" cy=\"" + WIDE + "\"/></p:presentation>");
        parts.put("ppt/_rels/presentation.xml.rels", links(links.toArray(new String[0])));
        String empty = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>";
        parts.put("ppt/slideMasters/slideMaster1.xml", "<p:sldMaster" + ns + "><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg><p:spTree>" + empty + "</p:spTree></p:cSld><p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/><p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>");
        parts.put("ppt/slideMasters/_rels/slideMaster1.xml.rels", links("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml", "rId2", "theme", "../theme/theme1.xml"));
        parts.put("ppt/slideLayouts/slideLayout1.xml", "<p:sldLayout" + ns + " type=\"obj\" preserve=\"1\"><p:cSld name=\"Title and content\"><p:spTree>" + empty + box(2, "Title", "title", EDGE, 520_000, WIDE - 2 * EDGE, 1_000_000, "b", text("Title", 32, true, INK)) + box(3, "Content", "body\" idx=\"1", EDGE, 1_720_000, WIDE - 2 * EDGE, 4_500_000, "t", text("Content", 20, false, INK)) + "</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>");
        parts.put("ppt/slideLayouts/_rels/slideLayout1.xml.rels", links("rId1", "slideMaster", "../slideMasters/slideMaster1.xml"));
        String[] colors = {"dk1", INK, "lt1", "FFFFFF", "dk2", GREEN, "lt2", MIST, "accent1", GREEN, "accent2", "3F4FA8", "accent3", "B5541C", "accent4", "0B6B7F", "accent5", "8A5A00", "accent6", "7A3E8E", "hlink", GREEN, "folHlink", SOFT};
        StringBuilder scheme = new StringBuilder(); for (int i = 0; i < colors.length; i += 2) scheme.append("<a:").append(colors[i]).append("><a:srgbClr val=\"").append(colors[i + 1]).append("\"/></a:").append(colors[i]).append('>');
        String fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>", stroke = "<a:ln w=\"9525\">" + fill + "</a:ln>", none = "<a:effectStyle><a:effectLst/></a:effectStyle>", face = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>";
        parts.put("ppt/theme/theme1.xml", "<a:theme xmlns:a=\"" + OFFICE + "drawingml/2006/main\" name=\"GoreeCloud\"><a:themeElements><a:clrScheme name=\"GoreeCloud\">" + scheme + "</a:clrScheme><a:fontScheme name=\"GoreeCloud\"><a:majorFont>" + face + "</a:majorFont><a:minorFont>" + face + "</a:minorFont></a:fontScheme><a:fmtScheme name=\"GoreeCloud\"><a:fillStyleLst>" + times(fill, 3) + "</a:fillStyleLst><a:lnStyleLst>" + times(stroke, 3) + "</a:lnStyleLst><a:effectStyleLst>" + times(none, 3) + "</a:effectStyleLst><a:bgFillStyleLst>" + times(fill, 3) + "</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>");
        for (int i = 0; i < slides.size(); i++) {
            parts.put("ppt/slides/slide" + (i + 1) + ".xml", "<p:sld" + ns + ">" + slide(slides.get(i), i == 0, empty) + "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>");
            parts.put("ppt/slides/_rels/slide" + (i + 1) + ".xml.rels", links("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml"));
        }
        return zip(parts);
    }
    private static String slide(Slide one, boolean first, String empty) {
        int letters = 0, lines = 0; List<List<String>> table = null; StringBuilder body = new StringBuilder(); List<Doc.Block> words = new ArrayList<>();
        for (Doc.Block block : one.body) if (block.kind == Doc.Kind.TABLE && table == null) table = block.rows; else words.add(block);
        for (Doc.Block block : words) { int its = block.kind == Doc.Kind.TABLE ? 60 * block.rows.size() : block.text.length(); letters += its; lines += 1 + its / 72; }
        // The first slide stands on green when it says little: it opens the talk.
        boolean opening = first && table == null && lines <= 3 && letters < 220;
        int size = opening ? 24 : lines <= 6 ? 26 : lines <= 9 ? 22 : lines <= 12 ? 19 : lines <= 16 ? 16 : 13;
        String ink = opening ? "FFFFFF" : INK;
        for (Doc.Block block : words) {
            if (block.kind == Doc.Kind.TABLE) { for (List<String> row : block.rows) body.append(text(String.join("   ", row), size, false, ink)); continue; }
            boolean list = block.kind.isList();
            String mark = block.kind == Doc.Kind.NUMBER ? "<a:buFont typeface=\"+mj-lt\"/><a:buAutoNum type=\"arabicPeriod\"/>" : "<a:buClr><a:srgbClr val=\"" + (opening ? "CDF56A" : GREEN) + "\"/></a:buClr><a:buFont typeface=\"Arial\"/><a:buChar char=\"\u2022\"/>";
            int in = 330_000 * (block.level + 1);
            body.append(text((block.kind == Doc.Kind.DONE ? "\u2611 " : block.kind == Doc.Kind.TODO ? "\u2610 " : "") + block.text, block.kind == Doc.Kind.SMALL ? size + 2 : Math.max(12, size - (list ? 2 * block.level : 0)), block.kind == Doc.Kind.SMALL, ink,
                list && block.kind != Doc.Kind.TODO && block.kind != Doc.Kind.DONE ? "<a:pPr marL=\"" + in + "\" indent=\"-330000\"><a:lnSpc><a:spcPct val=\"108000\"/></a:lnSpc><a:spcAft><a:spcPts val=\"" + size * 35 + "\"/></a:spcAft>" + mark + "</a:pPr>"
                    : "<a:pPr marL=\"0\" indent=\"0\"><a:lnSpc><a:spcPct val=\"108000\"/></a:lnSpc><a:spcAft><a:spcPts val=\"" + size * 40 + "\"/></a:spcAft><a:buNone/></a:pPr>"));
        }
        StringBuilder out = new StringBuilder("<p:cSld>");
        if (opening) out.append("<p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"" + GREEN + "\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>");
        out.append("<p:spTree>").append(empty);
        int name = one.title.length() > 70 ? 28 : opening ? 48 : 34;
        out.append(opening ? box(2, "Title", "title", EDGE, 1_500_000, WIDE - 2 * EDGE, 2_000_000, "b", text(one.title, name, true, "FFFFFF")) : box(2, "Title", "title", EDGE, 420_000, WIDE - 2 * EDGE, 1_050_000, "b", text(one.title, name, true, GREEN)));
        int top = opening ? 3_700_000 : 1_680_000, high = opening ? 2_000_000 : HIGH - top - 420_000;
        if (body.length() > 0) { int its = table == null ? high : (int) Math.min(high * .45, 420_000L * lines + 200_000); out.append(box(3, "Content", "body\" idx=\"1", EDGE, top, WIDE - 2 * EDGE, its, "t", body.toString())); top += its + 120_000; high -= its + 120_000; }
        if (table != null) out.append(table(table, top, high));
        return out.append("</p:spTree></p:cSld>").toString();
    }
    private static String box(int id, String name, String place, int x, int y, int w, int h, String anchor, String text) {
        return "<p:sp><p:nvSpPr><p:cNvPr id=\"" + id + "\" name=\"" + name + "\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph type=\"" + place + "\"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x=\"" + x + "\" y=\"" + y + "\"/><a:ext cx=\"" + w + "\" cy=\"" + h + "\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr><p:txBody><a:bodyPr lIns=\"0\" rIns=\"0\" tIns=\"45720\" bIns=\"45720\" anchor=\"" + anchor + "\"><a:normAutofit/></a:bodyPr><a:lstStyle/>" + text + "</p:txBody></p:sp>";
    }
    private static String text(String said, int size, boolean bold, String color) { return text(said, size, bold, color, "<a:pPr marL=\"0\" indent=\"0\"><a:lnSpc><a:spcPct val=\"96000\"/></a:lnSpc><a:buNone/></a:pPr>"); }
    private static String text(String said, int size, boolean bold, String color, String paragraph) {
        StringBuilder out = new StringBuilder("<a:p>").append(paragraph);
        for (InlineMarks.Span one : InlineMarks.parse(said)) if (!one.text.isEmpty()) out.append("<a:r><a:rPr lang=\"en-US\" sz=\"").append(size * 100).append('"').append(one.bold || bold ? " b=\"1\"" : "").append(one.italic ? " i=\"1\"" : "").append("><a:solidFill><a:srgbClr val=\"").append(color).append("\"/></a:solidFill>").append(one.code ? "<a:latin typeface=\"Consolas\"/>" : "").append("</a:rPr><a:t>").append(xml(one.text)).append("</a:t></a:r>");
        return out.append("</a:p>").toString();
    }
    private static String table(List<List<String>> rows, int top, int high) {
        int wide = rows.get(0).size(), all = WIDE - 2 * EDGE, each = Math.min(560_000, high / Math.max(1, rows.size())), size = each >= 480_000 ? 18 : each >= 380_000 ? 15 : each >= 300_000 ? 12 : 10; long sum = 0; int[] most = new int[wide];
        for (List<String> row : rows) for (int c = 0; c < wide; c++) most[c] = Math.max(most[c], Math.min(44, row.get(c).length() + 4));
        for (int one : most) sum += Math.max(6, one);
        StringBuilder out = new StringBuilder("<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"4\" name=\"Table\"/><p:cNvGraphicFramePr><a:graphicFrameLocks noGrp=\"1\"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x=\"" + EDGE + "\" y=\"" + top + "\"/><a:ext cx=\"" + all + "\" cy=\"" + each * rows.size() + "\"/></p:xfrm><a:graphic><a:graphicData uri=\"" + OFFICE + "drawingml/2006/table\"><a:tbl><a:tblPr firstRow=\"1\"/><a:tblGrid>");
        for (int one : most) out.append("<a:gridCol w=\"").append(all * (long) Math.max(6, one) / sum).append("\"/>");
        out.append("</a:tblGrid>");
        String none = "<a:%s w=\"0\"><a:noFill/></a:%s>";
        for (int r = 0; r < rows.size(); r++) {
            out.append("<a:tr h=\"").append(each).append("\">");
            for (int c = 0; c < wide; c++) out.append("<a:tc><a:txBody><a:bodyPr/><a:lstStyle/>").append(text(rows.get(r).get(c), size, r == 0, r == 0 ? "FFFFFF" : INK, "<a:pPr marL=\"0\" indent=\"0\"" + (figures(rows, c) ? " algn=\"r\"" : "") + "><a:buNone/></a:pPr>")).append("</a:txBody><a:tcPr anchor=\"ctr\">").append(none.replace("%s", "lnL")).append(none.replace("%s", "lnR")).append(none.replace("%s", "lnT")).append("<a:lnB w=\"9525\"><a:solidFill><a:srgbClr val=\"" + LINE + "\"/></a:solidFill></a:lnB>").append(r == 0 ? "<a:solidFill><a:srgbClr val=\"" + GREEN + "\"/></a:solidFill>" : "<a:noFill/>").append("</a:tcPr></a:tc>");
            out.append("</a:tr>");
        }
        return out.append("</a:tbl></a:graphicData></a:graphic></p:graphicFrame>").toString();
    }
}
