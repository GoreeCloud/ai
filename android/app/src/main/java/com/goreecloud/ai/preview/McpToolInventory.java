package com.goreecloud.ai.preview;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Inventory only. Discovered names are untrusted text, never executable grants or schemas. */
final class McpToolInventory {
    static final String VERSION = "2026-07-28";
    static final String METHOD = "tools/list";
    static final String REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientInfo\":{\"name\":\"GoreeCloud AI\",\"version\":\"candidate\"},\"io.modelcontextprotocol/clientCapabilities\":{}}}}";
    static final int MAX_BYTES = 262144, MAX_TOOLS = 128;
    final List<String> names;
    final boolean more;

    private McpToolInventory(List<String> names, boolean more) {
        this.names = Collections.unmodifiableList(names);
        this.more = more;
    }

    static McpToolInventory parse(String source) throws IOException {
        if (source == null || source.length() > MAX_BYTES) throw invalid();
        try (JsonReader in = new JsonReader(new StringReader(source))) {
            in.setLenient(false);
            in.beginObject();
            Set<String> fields = new HashSet<>();
            boolean protocol = false, id = false;
            McpToolInventory inventory = null;
            while (in.hasNext()) {
                String key = unique(in, fields);
                switch (key) {
                    case "jsonrpc": protocol = "2.0".equals(string(in)); break;
                    case "id": id = in.peek() == JsonToken.NUMBER && "1".equals(in.nextString()); if (!id) throw invalid(); break;
                    case "result": inventory = result(in); break;
                    case "error": case "method": throw invalid();
                    default: skip(in, 0);
                }
            }
            in.endObject();
            if (!protocol || !id || inventory == null || in.peek() != JsonToken.END_DOCUMENT) throw invalid();
            return inventory;
        } catch (IllegalStateException rejected) { throw invalid(); }
    }

    private static McpToolInventory result(JsonReader in) throws IOException {
        in.beginObject();
        Set<String> fields = new HashSet<>(), known = new HashSet<>();
        List<String> names = new ArrayList<>();
        boolean complete = false, tools = false, more = false;
        while (in.hasNext()) {
            switch (unique(in, fields)) {
                case "resultType": complete = "complete".equals(string(in)); break;
                case "nextCursor":
                    if (in.peek() == JsonToken.NULL) in.nextNull();
                    else { String cursor = string(in); if (cursor.isEmpty() || cursor.length() > 4096) throw invalid(); more = true; }
                    break;
                case "tools":
                    tools = true;
                    in.beginArray();
                    while (in.hasNext()) {
                        if (names.size() >= MAX_TOOLS) throw invalid();
                        String name = tool(in);
                        if (!known.add(name)) throw invalid();
                        names.add(name);
                    }
                    in.endArray();
                    break;
                default: skip(in, 0);
            }
        }
        in.endObject();
        if (!complete || !tools) throw invalid();
        return new McpToolInventory(names, more);
    }

    private static String tool(JsonReader in) throws IOException {
        in.beginObject();
        Set<String> fields = new HashSet<>();
        String name = null;
        boolean schema = false;
        while (in.hasNext()) {
            switch (unique(in, fields)) {
                case "name":
                    name = string(in);
                    if (!name.matches("[A-Za-z0-9_.-]{1,128}")) throw invalid();
                    break;
                case "inputSchema":
                    if (in.peek() != JsonToken.BEGIN_OBJECT) throw invalid();
                    schema = true; skip(in, 0); break;
                default: skip(in, 0);
            }
        }
        in.endObject();
        if (name == null || !schema) throw invalid();
        return name;
    }

    private static String unique(JsonReader in, Set<String> seen) throws IOException {
        String value = in.nextName();
        if (value.length() > 256 || seen.size() >= 512 || !seen.add(value)) throw invalid();
        return value;
    }
    private static String string(JsonReader in) throws IOException {
        if (in.peek() != JsonToken.STRING) throw invalid();
        return in.nextString();
    }
    private static void skip(JsonReader in, int depth) throws IOException {
        if (depth > 24) throw invalid();
        if (in.peek() == JsonToken.BEGIN_OBJECT) {
            in.beginObject();
            Set<String> seen = new HashSet<>();
            while (in.hasNext()) { unique(in, seen); skip(in, depth + 1); }
            in.endObject();
        } else if (in.peek() == JsonToken.BEGIN_ARRAY) {
            in.beginArray();
            int count = 0;
            while (in.hasNext()) { if (++count > 1024) throw invalid(); skip(in, depth + 1); }
            in.endArray();
        } else in.skipValue();
    }
    private static IOException invalid() { return new IOException("Unsupported MCP inventory response"); }
}
