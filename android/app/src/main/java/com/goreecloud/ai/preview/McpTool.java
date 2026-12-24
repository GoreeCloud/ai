package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** One tool as its server describes it. Everything here was written by the server, so none of it is trusted. */
final class McpTool {
    static final int MAX_DESCRIPTION = 1_024, MAX_SCHEMA = 16_384, MAX_TITLE = 80;

    /** What the person decided for one tool. Allowing once is an answer to a question, so it is never kept. */
    enum Permission { ASK, ALWAYS, NEVER }

    /** A tool with the person's decision. */
    static final class Saved {
        final McpTool tool; final Permission permission;
        /** The server changed this tool after the person had decided, so it asks again. */
        final boolean changed;
        Saved(McpTool tool, Permission permission, boolean changed) { this.tool = tool; this.permission = permission; this.changed = changed; }
    }

    final String name, title, description, schema, print;
    /** The server says it only reads. Shown as a claim and used for sorting, never to allow anything. */
    final boolean saysReads;
    /** Values that must also travel as headers, by header name, with the path to each. */
    final Map<String, List<String>> headers;

    McpTool(String name, String title, String description, String schema, boolean saysReads) {
        if (name == null || !name.matches("[A-Za-z0-9_./-]{1,128}")) throw new Json.Bad("Unsupported tool name");
        this.name = name;
        this.title = line(title == null || title.trim().isEmpty() ? spoken(name) : title, MAX_TITLE);
        this.description = clean(description == null ? "" : description, MAX_DESCRIPTION);
        if (schema.length() > MAX_SCHEMA) throw new Json.Bad("Tool description too long");
        Map<String, Object> root = Json.object(schema);
        if (!"object".equals(root.get("type"))) throw new Json.Bad("Unsupported tool input");
        Map<String, List<String>> found = new LinkedHashMap<>();
        int marks = headers(root, new ArrayList<String>(), found);
        // One that sits where it cannot be read makes the whole tool unusable.
        if (marks != count(root)) throw new Json.Bad("Unsupported header rule");
        this.headers = Collections.unmodifiableMap(found);
        this.schema = Json.write(root);
        this.saysReads = saysReads;
        this.print = print(name + "\n" + this.title + "\n" + this.description + "\n" + this.schema + "\n" + saysReads);
    }

    static McpTool read(Map<String, Object> from) {
        Object hints = from.get("annotations");
        boolean reads = hints instanceof Map && Boolean.TRUE.equals(Json.object(hints).get("readOnlyHint"));
        String title = Json.text(from, "title");
        if (title == null && hints instanceof Map) title = Json.text(Json.object(hints), "title");
        Object schema = from.get("inputSchema");
        return new McpTool(Json.text(from, "name"), title, Json.text(from, "description"), Json.write(Json.object(schema)), reads);
    }

    /**
     * Joins what a server offers now with what the person decided before. An unchanged tool keeps its decision.
     * A changed one asks again, except that never stays never. A new one starts as the person chose for this server.
     */
    static List<Saved> merge(List<Saved> before, List<McpTool> now, Permission start) {
        if (start == Permission.ALWAYS) throw new IllegalArgumentException("New tools cannot start as always allowed");
        Map<String, Saved> known = new LinkedHashMap<>();
        for (Saved one : before) known.put(one.tool.name, one);
        List<Saved> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (McpTool tool : now) {
            if (!names.add(tool.name)) continue;
            Saved old = known.get(tool.name);
            if (old == null) result.add(new Saved(tool, start, false));
            else if (old.tool.print.equals(tool.print)) result.add(new Saved(tool, old.permission, old.changed));
            else result.add(new Saved(tool, old.permission == Permission.NEVER ? Permission.NEVER : Permission.ASK, true));
        }
        return result;
    }

    /** The header lines this call needs besides the usual ones. */
    Map<String, String> headersFor(Map<String, Object> arguments) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> one : headers.entrySet()) {
            Object value = arguments;
            for (String step : one.getValue()) value = value instanceof Map ? Json.object(value).get(step) : null;
            if (value instanceof String || value instanceof Boolean || value instanceof Json.Num) result.put("Mcp-Param-" + one.getKey(), headerValue(value.toString()));
        }
        return result;
    }

    /** Plain when it is safe in a header, otherwise in the marked form the protocol defines. */
    static String headerValue(String value) {
        boolean plain = !value.isEmpty() && value.equals(value.trim()) && !(value.startsWith("=?base64?") && value.endsWith("?="));
        for (int i = 0; plain && i < value.length(); i++) plain = value.charAt(i) >= 0x20 && value.charAt(i) <= 0x7e;
        return plain ? value : "=?base64?" + java.util.Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static int headers(Map<String, Object> schema, List<String> path, Map<String, List<String>> found) {
        int marks = 0;
        Object properties = schema.get("properties");
        if (!(properties instanceof Map)) return 0;
        for (Map.Entry<String, Object> one : Json.object(properties).entrySet()) {
            if (!(one.getValue() instanceof Map)) continue;
            Map<String, Object> property = Json.object(one.getValue());
            List<String> here = new ArrayList<>(path);
            here.add(one.getKey());
            if (property.containsKey("x-mcp-header")) {
                String name = Json.text(property, "x-mcp-header"), type = Json.text(property, "type");
                if (name == null || !name.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}") || !("string".equals(type) || "integer".equals(type) || "boolean".equals(type)))
                    throw new Json.Bad("Unsupported header rule");
                for (String known : found.keySet()) if (known.equalsIgnoreCase(name)) throw new Json.Bad("Header used twice");
                found.put(name, here);
                marks++;
            }
            marks += headers(property, here, found);
        }
        return marks;
    }

    /** Every place that asks for a header, wherever it is. A field that merely has that name is not one. */
    private static int count(Object value) {
        int marks = 0;
        if (value instanceof Map) for (Map.Entry<String, Object> one : Json.object(value).entrySet()) {
            if (one.getKey().equals("x-mcp-header") && one.getValue() instanceof String) marks++;
            else marks += count(one.getValue());
        }
        if (value instanceof List) for (Object one : Json.list(value)) marks += count(one);
        return marks;
    }

    /** "add_event" as people would say it. */
    static String spoken(String name) {
        String words = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("[_./-]+", " ").trim().toLowerCase(Locale.ROOT);
        return words.isEmpty() ? name : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    static String line(String value, int max) { return clean(value.replaceAll("\\s+", " "), max).trim(); }

    /** Leaves out characters that are invisible or can change the order of what is on screen. */
    static String clean(String value, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < max; ) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            int kind = Character.getType(c);
            if (c == '\n' || c == '\t' || !(kind == Character.CONTROL || kind == Character.FORMAT || kind == Character.SURROGATE || kind == Character.PRIVATE_USE || kind == Character.UNASSIGNED)) out.appendCodePoint(c);
        }
        return out.toString();
    }

    private static String print(String text) {
        try {
            StringBuilder out = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))) out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
