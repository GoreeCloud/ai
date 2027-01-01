package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A spreadsheet that a model wrote as Markdown tables. It is worked out here, so that every total is there before a program
 * opens the file. Only the functions below exist. A formula with anything else in it stays words and never runs anywhere.
 */
final class Workbook {
    static final int MAX_SHEETS = 12, MAX_ROWS = 2_000, MAX_COLUMNS = 40, MAX_CELLS = 20_000;
    private static final int MAX_STEPS = 2_000_000, MAX_DEPTH = 64;
    enum Kind { EMPTY, TEXT, NUMBER, FORMULA }
    enum Look { PLAIN, COUNT, TWO, DOLLAR, EURO, POUND, PERCENT, PERCENT_ONE, DATE }

    static final class Cell {
        final Kind kind; final String text; final double number; final Look look; final boolean bold;
        private final Node formula;
        /** Double, String, Boolean or Wrong once it was worked out. */
        Object value;
        private boolean busy;
        private Cell(Kind kind, String text, double number, Look look, boolean bold, Node formula) { this.kind = kind; this.text = text; this.number = number; this.look = look; this.bold = bold; this.formula = formula; if (kind == Kind.TEXT) value = text; else if (kind == Kind.NUMBER) value = number; }
    }
    static final class Sheet {
        final String name; final List<List<Cell>> rows = new ArrayList<>();
        private Sheet(String name) { this.name = name; }
        Cell at(int row, int column) { return row < rows.size() && column < rows.get(row).size() ? rows.get(row).get(column) : NOTHING; }
        int columns() { int most = 0; for (List<Cell> row : rows) most = Math.max(most, row.size()); return most; }
    }
    /** A mistake in a sum, as spreadsheets say it. */
    static final class Wrong { final String says; Wrong(String says) { this.says = says; } @Override public String toString() { return says; } }
    private static final class Bad extends RuntimeException { private static final long serialVersionUID = 1L; final Wrong what; Bad(String says) { super(says, null, false, false); what = new Wrong(says); } }

    private static final Cell NOTHING = new Cell(Kind.EMPTY, "", 0, Look.PLAIN, false, null);
    final List<Sheet> sheets = new ArrayList<>();
    /** Formulas that were left as words, for telling the person. */
    int refused;
    private final Map<String, Sheet> named = new HashMap<>();
    private int steps;

    private static final Pattern NUMBER = Pattern.compile("([-+\u2212]?)([$\u20ac\u00a3]?)([-+\u2212]?)((?:\\d{1,3}(?:,\\d{3})+|\\d{1,15})(?:\\.\\d{1,10})?|\\.\\d{1,10})(%?)");
    private static final Pattern DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");

    /** Null when there is no table in it. A heading names the sheet of the table after it. */
    static Workbook read(String markdown, String title) {
        Workbook book = new Workbook();
        String heading = null; int cells = 0;
        String[] lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int i = 0; i < lines.length && book.sheets.size() < MAX_SHEETS; i++) {
            String line = lines[i].trim();
            Matcher head = Pattern.compile("#{1,6}[ \\t]+(.*?)[ \\t]*#*").matcher(line);
            if (head.matches()) { heading = head.group(1); continue; }
            if (!line.startsWith("|")) continue;
            Sheet sheet = new Sheet(book.free(heading == null ? book.sheets.isEmpty() ? title : "Sheet " + (book.sheets.size() + 1) : heading));
            heading = null;
            for (; i < lines.length && lines[i].trim().startsWith("|"); i++) {
                String row = lines[i].trim();
                if (row.matches("\\|?[ \\t]*:?-+:?[ \\t]*(\\|[ \\t]*:?-+:?[ \\t]*)*\\|?")) continue;
                if (sheet.rows.size() == MAX_ROWS) continue;
                List<Cell> now = new ArrayList<>();
                for (String one : split(row)) if (now.size() < MAX_COLUMNS && cells < MAX_CELLS) { now.add(book.cell(one, sheet.rows.isEmpty())); cells++; }
                sheet.rows.add(now);
            }
            i--;
            book.sheets.add(sheet); book.named.put(sheet.name.toLowerCase(Locale.ROOT), sheet);
        }
        if (book.sheets.isEmpty()) return null;
        for (Sheet sheet : book.sheets) for (List<Cell> row : sheet.rows) for (Cell one : row) book.value(sheet, one, 0);
        return book;
    }

    /** Names of sheets are short, have none of the signs that formulas need, and are there once. */
    private String free(String wanted) {
        StringBuilder plain = new StringBuilder();
        for (InlineMarks.Span span : InlineMarks.parse(wanted == null ? "" : wanted)) plain.append(span.text);
        String name = McpTool.line(plain.toString().replaceAll("[\\\\/?*\\[\\]:']", " "), 28).trim();
        if (name.isEmpty()) name = "Sheet";
        String free = name;
        for (int i = 2; named.containsKey(free.toLowerCase(Locale.ROOT)); i++) free = name.substring(0, Math.min(name.length(), 25)) + " " + i;
        return free;
    }

    private static List<String> split(String row) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        for (int i = 1; i < row.length(); i++) {
            char c = row.charAt(i);
            if (c == '\\' && i + 1 < row.length() && row.charAt(i + 1) == '|') { cell.append('|'); i++; }
            else if (c == '|') { cells.add(cell.toString().trim()); cell.setLength(0); }
            else cell.append(c);
        }
        if (cell.toString().trim().length() > 0) cells.add(cell.toString().trim());
        return cells;
    }

    private Cell cell(String said, boolean head) {
        boolean bold = head;
        String text = said;
        if (text.length() > 4 && text.startsWith("**") && text.endsWith("**")) { bold = true; text = text.substring(2, text.length() - 2).trim(); }
        if (text.isEmpty()) return new Cell(Kind.EMPTY, "", 0, Look.PLAIN, bold, null);
        if (text.length() > 2 && text.startsWith("`") && text.endsWith("`")) text = text.substring(1, text.length() - 1);
        if (text.startsWith("=") && text.length() > 1) {
            try { return new Cell(Kind.FORMULA, text, 0, Look.PLAIN, bold, new Reader(text).whole()); } catch (Bad no) { refused++; return new Cell(Kind.TEXT, text, 0, Look.PLAIN, bold, null); }
        }
        if (!head) {
            Matcher number = NUMBER.matcher(text), date = DATE.matcher(text);
            if (number.matches() && (number.group(1).isEmpty() || number.group(3).isEmpty()) && !(number.group(4).matches("0\\d+") && number.group(2).isEmpty())) {
                double value = Double.parseDouble(number.group(4).replace(",", ""));
                if (!(number.group(1) + number.group(3)).replace("+", "").isEmpty()) value = -value;
                String money = number.group(2); boolean part = number.group(4).indexOf('.') >= 0;
                if (number.group(5).equals("%")) return new Cell(Kind.NUMBER, text, value / 100, part ? Look.PERCENT_ONE : Look.PERCENT, bold, null);
                return new Cell(Kind.NUMBER, text, value, money.equals("$") ? Look.DOLLAR : money.equals("\u20ac") ? Look.EURO : money.equals("\u00a3") ? Look.POUND
                    : number.group(4).matches(".*\\.\\d\\d") ? Look.TWO : number.group(4).indexOf(',') >= 0 ? Look.COUNT : Look.PLAIN, bold, null);
            }
            if (date.matches()) try {
                long day = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.of(1899, 12, 30), java.time.LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3))));
                if (day > 60) return new Cell(Kind.NUMBER, text, day, Look.DATE, bold, null);
            } catch (java.time.DateTimeException notADay) { }
        }
        StringBuilder plain = new StringBuilder();
        for (InlineMarks.Span span : InlineMarks.parse(text)) plain.append(span.text);
        String words = plain.toString().replaceAll("[\\x00-\\x1f]", " ");
        return new Cell(Kind.TEXT, words.length() > 8_000 ? words.substring(0, 8_000) : words, 0, Look.PLAIN, bold, null);
    }

    /** A total of dollars is dollars: a formula without a look of its own takes the one of what it reads. */
    Look look(Sheet sheet, Cell cell) {
        if (cell.kind != Kind.FORMULA) return cell.look;
        return cell.formula.look(this, sheet, 0);
    }
    /** The formula for a file, without the sign in front. */
    static String formula(Cell cell) { return cell.formula.write(0); }
    /** Numbers as they are shown when a program has no look of its own. */
    static String shown(Object value, Look look) {
        if (!(value instanceof Double)) return value == null ? "" : value instanceof Boolean ? (Boolean) value ? "TRUE" : "FALSE" : value.toString();
        double n = (Double) value;
        switch (look) {
            case DOLLAR: case EURO: case POUND: return (n < 0 ? "-" : "") + (look == Look.DOLLAR ? "$" : look == Look.EURO ? "\u20ac" : "\u00a3") + String.format(Locale.US, "%,.2f", Math.abs(n));
            case PERCENT: return String.format(Locale.US, "%.0f%%", n * 100);
            case PERCENT_ONE: return String.format(Locale.US, "%.1f%%", n * 100);
            case TWO: return String.format(Locale.US, "%,.2f", n);
            case COUNT: return String.format(Locale.US, "%,.0f", n);
            case DATE: return java.time.LocalDate.of(1899, 12, 30).plusDays((long) n).toString();
            default: return plain(n);
        }
    }
    static String plain(double n) {
        if (n == Math.rint(n) && Math.abs(n) < 1e15) return Long.toString((long) n);
        return new java.math.BigDecimal(n).round(new java.math.MathContext(12)).stripTrailingZeros().toPlainString();
    }

    // ---------------------------------------------------------------- Working out

    private Object value(Sheet sheet, Cell cell, int depth) {
        if (cell.kind != Kind.FORMULA || cell.value != null) return cell.value;
        if (cell.busy || depth > MAX_DEPTH) return new Wrong("#REF!");
        cell.busy = true;
        Object found;
        try { found = cell.formula.of(this, sheet, depth + 1); if (found == null) found = 0.0; } catch (Bad no) { found = no.what; }
        if (found instanceof Double && (((Double) found).isNaN() || ((Double) found).isInfinite())) found = new Wrong("#NUM!");
        cell.busy = false;
        return cell.value = found;
    }
    private void step() { if (++steps > MAX_STEPS) throw new Bad("#NUM!"); }

    private abstract static class Node {
        abstract Object of(Workbook book, Sheet here, int depth);
        /** Written anew from what was understood, so nothing else can get into a file. [tight] is how strongly the signs around it bind. */
        abstract String write(int tight);
        Look look(Workbook book, Sheet here, int depth) { return Look.PLAIN; }
        /** Everything it stands for: a range gives each of its cells. */
        List<Object> all(Workbook book, Sheet here, int depth) { List<Object> one = new ArrayList<>(); one.add(of(book, here, depth)); return one; }
    }
    private static double number(Object value) {
        if (value instanceof Double) return (Double) value;
        if (value == null) return 0;
        if (value instanceof Boolean) return (Boolean) value ? 1 : 0;
        if (value instanceof Wrong) throw new Bad(((Wrong) value).says);
        throw new Bad("#VALUE!");
    }
    private static boolean truth(Object value) { if (value instanceof Boolean) return (Boolean) value; return number(value) != 0; }
    private static String words(Object value) { if (value instanceof Wrong) throw new Bad(((Wrong) value).says); return shown(value, Look.PLAIN); }
    private static int compare(Object a, Object b) {
        if (a instanceof Wrong) throw new Bad(((Wrong) a).says);
        if (b instanceof Wrong) throw new Bad(((Wrong) b).says);
        if (a instanceof String || b instanceof String) {
            if (a == null) a = ""; if (b == null) b = "";
            if (!(a instanceof String)) return -1;
            if (!(b instanceof String)) return 1;
            return ((String) a).compareToIgnoreCase((String) b);
        }
        return Double.compare(number(a), number(b));
    }

    private static final class Fixed extends Node { final Object value; Fixed(Object value) { this.value = value; }
        @Override String write(int tight) { return value instanceof String ? "\"" + ((String) value).replace("\"", "\"\"") + "\"" : value instanceof Boolean ? (Boolean) value ? "TRUE" : "FALSE" : plain((Double) value); } @Override Object of(Workbook book, Sheet here, int depth) { return value; } }
    private static final class Ref extends Node {
        final String sheet; final int r1, c1, r2, c2; final boolean range;
        Ref(String sheet, int[] a, int[] b) { this.sheet = sheet; range = b != null; if (b == null) b = a; r1 = Math.min(a[0], b[0]); r2 = Math.max(a[0], b[0]); c1 = Math.min(a[1], b[1]); c2 = Math.max(a[1], b[1]); }
        @Override String write(int tight) { return (sheet == null ? "" : "'" + sheet + "'!") + Workbook.name(c1) + (r1 + 1) + (range ? ":" + Workbook.name(c2) + (r2 + 1) : ""); }
        private Sheet where(Workbook book, Sheet here) { if (sheet == null) return here; Sheet other = book.named.get(sheet.toLowerCase(Locale.ROOT)); if (other == null) throw new Bad("#REF!"); return other; }
        @Override Object of(Workbook book, Sheet here, int depth) { if (range) throw new Bad("#VALUE!"); book.step(); Sheet on = where(book, here); return book.value(on, on.at(r1, c1), depth); }
        @Override List<Object> all(Workbook book, Sheet here, int depth) {
            Sheet on = where(book, here); List<Object> all = new ArrayList<>();
            for (int r = r1; r <= Math.min(r2, on.rows.size() - 1); r++) for (int c = c1; c <= Math.min(c2, MAX_COLUMNS - 1); c++) { book.step(); all.add(book.value(on, on.at(r, c), depth)); }
            return all;
        }
        @Override Look look(Workbook book, Sheet here, int depth) {
            Sheet on; try { on = where(book, here); } catch (Bad no) { return Look.PLAIN; }
            for (int r = r1; r <= Math.min(r2, on.rows.size() - 1); r++) for (int c = c1; c <= Math.min(c2, MAX_COLUMNS - 1); c++) {
                Cell one = on.at(r, c);
                if (one.kind == Kind.NUMBER && one.look != Look.PLAIN) return one.look;
                if (one.kind == Kind.FORMULA && depth < 6) { Look its = one.formula.look(book, on, depth + 1); if (its != Look.PLAIN) return its; }
            }
            return Look.PLAIN;
        }
    }
    private static final class Sum extends Node {
        final String sign; final Node a, b; Sum(String sign, Node a, Node b) { this.sign = sign; this.a = a; this.b = b; }
        @Override String write(int tight) {
            int its = sign.equals("^") ? 5 : sign.equals("*") || sign.equals("/") ? 4 : sign.equals("+") || sign.equals("-") ? 3 : sign.equals("&") ? 2 : 1;
            String all = a.write(its) + sign + b.write(its + 1);
            return its < tight ? "(" + all + ")" : all;
        }
        @Override Object of(Workbook book, Sheet here, int depth) {
            book.step();
            Object x = a.of(book, here, depth), y = b.of(book, here, depth);
            switch (sign) {
                case "+": return number(x) + number(y); case "-": return number(x) - number(y); case "*": return number(x) * number(y);
                case "/": if (number(y) == 0) throw new Bad("#DIV/0!"); return number(x) / number(y);
                case "^": return Math.pow(number(x), number(y)); case "&": return words(x) + words(y);
                case "=": return compare(x, y) == 0; case "<>": return compare(x, y) != 0; case "<": return compare(x, y) < 0;
                case ">": return compare(x, y) > 0; case "<=": return compare(x, y) <= 0; default: return compare(x, y) >= 0;
            }
        }
        @Override Look look(Workbook book, Sheet here, int depth) {
            if ("+-*/".indexOf(sign) < 0) return Look.PLAIN;
            Look x = a.look(book, here, depth), y = b.look(book, here, depth);
            // Dollars divided by dollars are a share, and dollars times a share are dollars.
            if (sign.equals("/")) return money(x) && money(y) ? Look.PERCENT_ONE : money(x) ? x : Look.PLAIN;
            if (sign.equals("*")) return money(x) ? x : money(y) ? y : Look.PLAIN;
            return x == Look.DATE && y == Look.DATE ? Look.PLAIN : x != Look.PLAIN ? x : y;
        }
        private static boolean money(Look one) { return one == Look.DOLLAR || one == Look.EURO || one == Look.POUND; }
    }
    private static final class Minus extends Node { final Node a; final boolean percent; Minus(Node a, boolean percent) { this.a = a; this.percent = percent; }
        @Override String write(int tight) { return percent ? a.write(7) + "%" : tight > 6 ? "(-" + a.write(6) + ")" : "-" + a.write(6); }
        @Override Object of(Workbook book, Sheet here, int depth) { double n = number(a.of(book, here, depth)); return percent ? n / 100 : -n; }
        @Override Look look(Workbook book, Sheet here, int depth) { return percent ? Look.PLAIN : a.look(book, here, depth); } }

    private static final Map<String, int[]> KNOWN = new LinkedHashMap<>();
    static {
        Object[][] all = {{"SUM", 1, 30}, {"AVERAGE", 1, 30}, {"MIN", 1, 30}, {"MAX", 1, 30}, {"COUNT", 1, 30}, {"COUNTA", 1, 30}, {"PRODUCT", 1, 30}, {"ROUND", 2, 2}, {"ROUNDUP", 2, 2}, {"ROUNDDOWN", 2, 2}, {"ABS", 1, 1}, {"SQRT", 1, 1}, {"MOD", 2, 2},
            {"IF", 2, 3}, {"IFERROR", 2, 2}, {"AND", 1, 30}, {"OR", 1, 30}, {"NOT", 1, 1}, {"SUMIF", 2, 3}, {"COUNTIF", 2, 2}, {"SUMPRODUCT", 2, 2}, {"PMT", 3, 3}};
        for (Object[] one : all) KNOWN.put((String) one[0], new int[]{(Integer) one[1], (Integer) one[2]});
    }
    /** For telling a model what it may use. */
    static String functions() { return String.join(", ", KNOWN.keySet()); }

    private static final class Call extends Node {
        final String name; final List<Node> with; Call(String name, List<Node> with) { this.name = name; this.with = with; }
        @Override String write(int tight) { StringBuilder all = new StringBuilder(name).append('('); for (int i = 0; i < with.size(); i++) all.append(i == 0 ? "" : ",").append(with.get(i).write(0)); return all.append(')').toString(); }
        private List<Double> numbers(Workbook book, Sheet here, int depth) {
            List<Double> all = new ArrayList<>();
            for (Node one : with) for (Object value : one.all(book, here, depth)) { if (value instanceof Wrong) throw new Bad(((Wrong) value).says); if (value instanceof Double) all.add((Double) value); }
            return all;
        }
        private double n(Workbook book, Sheet here, int depth, int i) { return number(with.get(i).of(book, here, depth)); }
        @Override Object of(Workbook book, Sheet here, int depth) {
            if (depth > MAX_DEPTH) throw new Bad("#REF!");
            book.step();
            switch (name) {
                case "SUM": { double all = 0; for (double one : numbers(book, here, depth)) all += one; return clean(all); }
                case "PRODUCT": { double all = 1; for (double one : numbers(book, here, depth)) all *= one; return all; }
                case "AVERAGE": { List<Double> all = numbers(book, here, depth); if (all.isEmpty()) throw new Bad("#DIV/0!"); double sum = 0; for (double one : all) sum += one; return sum / all.size(); }
                case "MIN": case "MAX": { List<Double> all = numbers(book, here, depth); return all.isEmpty() ? 0.0 : name.equals("MIN") ? java.util.Collections.min(all) : java.util.Collections.max(all); }
                case "COUNT": return (double) numbers(book, here, depth).size();
                case "COUNTA": { int all = 0; for (Node one : with) for (Object value : one.all(book, here, depth)) if (value != null) all++; return (double) all; }
                case "ROUND": case "ROUNDUP": case "ROUNDDOWN": {
                    int places = (int) Math.max(-12, Math.min(12, n(book, here, depth, 1)));
                    return java.math.BigDecimal.valueOf(n(book, here, depth, 0)).setScale(places, name.equals("ROUND") ? java.math.RoundingMode.HALF_UP : name.equals("ROUNDUP") ? java.math.RoundingMode.UP : java.math.RoundingMode.DOWN).doubleValue(); }
                case "ABS": return Math.abs(n(book, here, depth, 0));
                case "SQRT": if (n(book, here, depth, 0) < 0) throw new Bad("#NUM!"); return Math.sqrt(n(book, here, depth, 0));
                case "MOD": { double by = n(book, here, depth, 1), x = n(book, here, depth, 0); if (by == 0) throw new Bad("#DIV/0!"); return x - by * Math.floor(x / by); }
                case "IF": return truth(with.get(0).of(book, here, depth)) ? with.get(1).of(book, here, depth) : with.size() > 2 ? with.get(2).of(book, here, depth) : (Object) Boolean.FALSE;
                case "IFERROR": try { Object first = with.get(0).of(book, here, depth); if (!(first instanceof Wrong)) return first; } catch (Bad no) { } return with.get(1).of(book, here, depth);
                case "AND": case "OR": { boolean and = name.equals("AND"), now = and; for (Node one : with) for (Object value : one.all(book, here, depth)) if (value != null) now = and ? now & truth(value) : now | truth(value); return now; }
                case "NOT": return !truth(with.get(0).of(book, here, depth));
                case "COUNTIF": case "SUMIF": {
                    List<Object> look = with.get(0).all(book, here, depth), add = with.size() > 2 ? with.get(2).all(book, here, depth) : look;
                    Object rule = with.get(1).of(book, here, depth); double all = 0;
                    for (int i = 0; i < look.size(); i++) if (fits(look.get(i), rule)) { if (name.equals("COUNTIF")) all++; else if (i < add.size() && add.get(i) instanceof Double) all += (Double) add.get(i); }
                    return clean(all); }
                case "SUMPRODUCT": {
                    List<Object> x = with.get(0).all(book, here, depth), y = with.get(1).all(book, here, depth); if (x.size() != y.size()) throw new Bad("#VALUE!");
                    double all = 0; for (int i = 0; i < x.size(); i++) all += (x.get(i) instanceof Double ? (Double) x.get(i) : 0) * (y.get(i) instanceof Double ? (Double) y.get(i) : 0); return clean(all); }
                default: { // PMT: what a loan costs each time
                    double rate = n(book, here, depth, 0), times = n(book, here, depth, 1), loan = n(book, here, depth, 2); if (times == 0) throw new Bad("#NUM!");
                    return rate == 0 ? -loan / times : -loan * rate / (1 - Math.pow(1 + rate, -times)); }
            }
        }
        /** 0.1 + 0.2 is 0.3 to a person. */
        private static double clean(double n) { return n == 0 || Double.isNaN(n) || Double.isInfinite(n) ? n : new java.math.BigDecimal(n).round(new java.math.MathContext(15)).doubleValue(); }
        private static boolean fits(Object value, Object rule) {
            if (!(rule instanceof String)) return value != null && !(value instanceof Wrong) && compare(value, rule) == 0;
            Matcher sign = Pattern.compile("(<=|>=|<>|<|>|=)?(.*)", Pattern.DOTALL).matcher((String) rule); if (!sign.matches()) return false;
            Object with; try { with = Double.valueOf(sign.group(2).trim()); } catch (NumberFormatException words) { with = sign.group(2); }
            String how = sign.group(1) == null ? "=" : sign.group(1);
            if (value == null || value instanceof Wrong || (value instanceof String) != (with instanceof String)) return how.equals("<>");
            int side = compare(value, with);
            switch (how) { case "=": return side == 0; case "<>": return side != 0; case "<": return side < 0; case ">": return side > 0; case "<=": return side <= 0; default: return side >= 0; }
        }
        @Override Look look(Workbook book, Sheet here, int depth) {
            if (name.startsWith("COUNT") || name.equals("AND") || name.equals("OR") || name.equals("NOT") || name.equals("SQRT") || name.equals("PRODUCT")) return Look.PLAIN;
            int from = name.equals("IF") || name.equals("PMT") ? with.size() - 1 : name.equals("SUMIF") ? with.size() == 3 ? 2 : 0 : 0;
            if (name.equals("SUMPRODUCT")) { Look x = with.get(0).look(book, here, depth); return x != Look.PLAIN ? x : with.get(1).look(book, here, depth); }
            Look last = with.get(from).look(book, here, depth);
            return last != Look.PLAIN || !name.equals("IF") ? last : with.get(1).look(book, here, depth);
        }
    }

    // ---------------------------------------------------------------- Reading a formula

    private static final Pattern CELL = Pattern.compile("\\$?([A-Za-z]{1,2})\\$?([1-9][0-9]{0,4})(?![A-Za-z0-9_(])");
    private static final class Reader {
        private final String s; private int i = 1, depth;
        Reader(String s) { this.s = s; if (s.length() > 1_000) throw new Bad("#NAME?"); }
        Node whole() { Node all = compared(); space(); if (i != s.length()) throw new Bad("#NAME?"); return all; }
        private void space() { while (i < s.length() && s.charAt(i) == ' ') i++; }
        private boolean take(String what) { space(); if (!s.startsWith(what, i)) return false; i += what.length(); return true; }
        private Node compared() {
            if (++depth > MAX_DEPTH) throw new Bad("#NAME?");
            Node left = joined();
            for (;;) { String sign = null; for (String one : new String[]{"<=", ">=", "<>", "=", "<", ">"}) if (take(one)) { sign = one; break; } if (sign == null) { depth--; return left; } left = new Sum(sign, left, joined()); }
        }
        private Node joined() { Node left = added(); while (take("&")) left = new Sum("&", left, added()); return left; }
        private Node added() { Node left = times(); for (;;) { if (take("+")) left = new Sum("+", left, times()); else if (take("-") || take("\u2212")) left = new Sum("-", left, times()); else return left; } }
        private Node times() { Node left = power(); for (;;) { if (take("*")) left = new Sum("*", left, power()); else if (take("/")) left = new Sum("/", left, power()); else return left; } }
        private Node power() { Node left = signed(); while (take("^")) left = new Sum("^", left, signed()); return left; }
        private Node signed() { if (++depth > MAX_DEPTH) throw new Bad("#NAME?"); try { if (take("-") || take("\u2212")) return new Minus(signed(), false); if (take("+")) return signed(); Node one = one(); while (take("%")) one = new Minus(one, true); return one; } finally { depth--; } }
        private Node one() {
            space();
            if (i >= s.length()) throw new Bad("#NAME?");
            char c = s.charAt(i);
            if (take("(")) { Node in = compared(); if (!take(")")) throw new Bad("#NAME?"); return in; }
            if (c == '"') { StringBuilder text = new StringBuilder(); for (i++; ; i++) { if (i >= s.length()) throw new Bad("#NAME?"); if (s.charAt(i) == '"') { if (i + 1 < s.length() && s.charAt(i + 1) == '"') i++; else break; } text.append(s.charAt(i)); } i++; return new Fixed(text.toString()); }
            Matcher number = Pattern.compile("\\d{1,15}(?:\\.\\d{0,15})?|\\.\\d{1,15}").matcher(s).region(i, s.length());
            if (number.lookingAt()) { i = number.end(); return new Fixed(Double.valueOf(number.group())); }
            Matcher sheet = Pattern.compile("(?:'([^'\\n]{1,60})'|([A-Za-z][A-Za-z0-9_]{0,30}))!").matcher(s).region(i, s.length());
            String on = null;
            if (sheet.lookingAt()) { on = sheet.group(1) != null ? sheet.group(1) : sheet.group(2); i = sheet.end(); }
            Matcher cell = CELL.matcher(s).region(i, s.length()).useTransparentBounds(true);
            if (cell.lookingAt()) {
                int[] from = at(cell); i = cell.end();
                if (!take(":")) return new Ref(on, from, null);
                space(); Matcher to = CELL.matcher(s).region(i, s.length()).useTransparentBounds(true);
                if (!to.lookingAt()) throw new Bad("#NAME?");
                i = to.end(); return new Ref(on, from, at(to));
            }
            if (on != null) throw new Bad("#NAME?");
            Matcher name = Pattern.compile("[A-Za-z]{1,20}").matcher(s).region(i, s.length());
            if (!name.lookingAt()) throw new Bad("#NAME?");
            String called = name.group().toUpperCase(Locale.ROOT); i = name.end();
            if (called.equals("TRUE") || called.equals("FALSE")) { if (take("(") && !take(")")) throw new Bad("#NAME?"); return new Fixed(called.equals("TRUE")); }
            int[] count = KNOWN.get(called);
            if (count == null || !take("(")) throw new Bad("#NAME?");
            List<Node> with = new ArrayList<>();
            if (!take(")")) {
                do with.add(compared()); while (take(",") || take(";"));
                if (!take(")")) throw new Bad("#NAME?");
            }
            if (with.size() < count[0] || with.size() > count[1]) throw new Bad("#NAME?");
            return new Call(called, with);
        }
        private static int[] at(Matcher cell) {
            int column = 0; for (char c : cell.group(1).toUpperCase(Locale.ROOT).toCharArray()) column = column * 26 + c - 'A' + 1;
            int row = Integer.parseInt(cell.group(2));
            if (column > 702 || row > 99_999) throw new Bad("#REF!");
            return new int[]{row - 1, column - 1};
        }
    }

    static String name(int column) { return column < 26 ? String.valueOf((char) ('A' + column)) : (char) ('A' + column / 26 - 1) + "" + (char) ('A' + column % 26); }
}
