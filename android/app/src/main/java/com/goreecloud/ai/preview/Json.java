package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small strict JSON for tool servers and tool calls: objects, lists, text, true, false, null and numbers kept as written. */
final class Json {
    static final int MAX_DEPTH = 32;
    /** A number exactly as it was written, so nothing is rounded on the way through. */
    static final class Num {
        final String text;
        Num(String text) { this.text = text; }
        @Override public String toString() { return text; }
        @Override public boolean equals(Object other) { return other instanceof Num && ((Num) other).text.equals(text); }
        @Override public int hashCode() { return text.hashCode(); }
    }
    static final class Bad extends IllegalArgumentException { Bad(String why) { super(why); } }

    private final String in;
    private int at;
    private Json(String in) { this.in = in; }

    static Object parse(String text) {
        Json json = new Json(text);
        json.space();
        Object value = json.value(0);
        json.space();
        if (json.at != text.length()) throw new Bad("Text after the end");
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map)) throw new Bad("Expected an object");
        return (Map<String, Object>) value;
    }
    static Map<String, Object> object(String text) { return object(parse(text)); }
    @SuppressWarnings("unchecked")
    static List<Object> list(Object value) {
        if (!(value instanceof List)) throw new Bad("Expected a list");
        return (List<Object>) value;
    }
    /** The text under a name, or null when there is none or it is something else. */
    static String text(Map<String, Object> from, String name) {
        Object value = from.get(name);
        return value instanceof String ? (String) value : null;
    }

    private char next() {
        if (at >= in.length()) throw new Bad("Ended early");
        return in.charAt(at++);
    }
    private void space() {
        while (at < in.length()) { char c = in.charAt(at); if (c != ' ' && c != '\n' && c != '\t' && c != '\r') return; at++; }
    }
    private Object word(String word, Object value) {
        if (!in.startsWith(word, at)) throw new Bad("Unknown word");
        at += word.length();
        return value;
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) throw new Bad("Too deep");
        if (at >= in.length()) throw new Bad("Ended early");
        char c = in.charAt(at);
        switch (c) {
            case '{': {
                at++;
                Map<String, Object> map = new LinkedHashMap<>();
                space();
                if (at < in.length() && in.charAt(at) == '}') { at++; return map; }
                while (true) {
                    space();
                    if (next() != '"') throw new Bad("Expected a name");
                    String name = string();
                    space();
                    if (next() != ':') throw new Bad("Expected a colon");
                    space();
                    if (map.containsKey(name)) throw new Bad("Name used twice");
                    map.put(name, value(depth + 1));
                    space();
                    char end = next();
                    if (end == '}') return map;
                    if (end != ',') throw new Bad("Expected a comma");
                }
            }
            case '[': {
                at++;
                List<Object> list = new ArrayList<>();
                space();
                if (at < in.length() && in.charAt(at) == ']') { at++; return list; }
                while (true) {
                    space();
                    list.add(value(depth + 1));
                    space();
                    char end = next();
                    if (end == ']') return list;
                    if (end != ',') throw new Bad("Expected a comma");
                }
            }
            case '"': at++; return string();
            case 't': return word("true", Boolean.TRUE);
            case 'f': return word("false", Boolean.FALSE);
            case 'n': return word("null", null);
            default: return number();
        }
    }

    private Num number() {
        int start = at;
        while (at < in.length() && "+-.0123456789eE".indexOf(in.charAt(at)) >= 0) at++;
        String text = in.substring(start, at);
        if (text.length() > 64 || !text.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) throw new Bad("Not a number");
        return new Num(text);
    }

    private String string() {
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') break;
            if (c < 0x20) throw new Bad("Control character");
            if (c != '\\') { out.append(c); continue; }
            char e = next();
            switch (e) {
                case '"': case '\\': case '/': out.append(e); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u': {
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        int digit = Character.digit(next(), 16);
                        if (digit < 0) throw new Bad("Bad escape");
                        code = code * 16 + digit;
                    }
                    out.append((char) code);
                    break;
                }
                default: throw new Bad("Bad escape");
            }
        }
        return out.toString();
    }

    static String write(Object value) { StringBuilder out = new StringBuilder(); write(value, out); return out.toString(); }

    private static void write(Object value, StringBuilder out) {
        if (value == null) out.append("null");
        else if (value instanceof String) quote((String) value, out);
        else if (value instanceof Boolean || value instanceof Num || value instanceof Integer || value instanceof Long) out.append(value);
        else if (value instanceof Map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> one : object(value).entrySet()) {
                if (!first) out.append(',');
                first = false;
                quote(one.getKey(), out); out.append(':'); write(one.getValue(), out);
            }
            out.append('}');
        } else if (value instanceof List) {
            out.append('[');
            boolean first = true;
            for (Object one : list(value)) { if (!first) out.append(','); first = false; write(one, out); }
            out.append(']');
        } else throw new Bad("Unknown value");
    }

    static String quote(String value) { StringBuilder out = new StringBuilder(); quote(value, out); return out.toString(); }

    /** Half of a character pair cannot be sent, so it becomes the usual replacement mark. */
    private static void quote(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\n') out.append("\\n");
            else if (c == '\t') out.append("\\t");
            else if (c == '\r') out.append("\\r");
            else if (c < 0x20) out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            else if (Character.isHighSurrogate(c) && i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))) out.append(c).append(value.charAt(++i));
            else if (Character.isSurrogate(c)) out.append('\uFFFD');
            else out.append(c);
        }
        out.append('"');
    }
}
