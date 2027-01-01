package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Collects what a model asks tools to do while its reply arrives in pieces. Asking is not doing. */
final class ToolCalls {
    static final int MAX_CALLS = 16, MAX_ARGUMENTS = 65_536, MAX_THINKING = 524_288;

    static final class Call {
        final String id, name, arguments;
        Call(String id, String name, String arguments) { this.id = id; this.name = name; this.arguments = arguments; }
    }
    /** One step: what the model said and asked for, and what each tool gave back, in the same order. */
    static final class Round {
        final String text, thinking; final List<Call> calls; final List<String> results;
        Round(String text, String thinking, List<Call> calls, List<String> results) {
            if (calls.isEmpty() || calls.size() != results.size()) throw new IllegalArgumentException("Every call needs one result");
            this.text = text; this.thinking = thinking; this.calls = calls; this.results = results;
        }
    }
    private static final class Part { String id, name; final StringBuilder arguments = new StringBuilder(); }

    private final TreeMap<Integer, Part> parts = new TreeMap<>();
    // Some models refuse the next step unless their own notes come back unchanged. They are not shown or kept.
    private final Map<String, Map<String, Object>> notes = new LinkedHashMap<>();
    private int thinking;

    boolean any() { return !parts.isEmpty(); }

    /** The "tool_calls" of one piece. */
    void add(Object pieces) {
        for (Object one : Json.list(pieces)) {
            Map<String, Object> piece = Json.object(one);
            Object at = piece.get("index");
            int index = at instanceof Json.Num ? Integer.parseInt(at.toString()) : parts.size();
            if (index < 0 || index >= MAX_CALLS) throw new Json.Bad("Too many tool calls");
            Part part = parts.get(index);
            if (part == null) parts.put(index, part = new Part());
            String id = Json.text(piece, "id"), type = Json.text(piece, "type");
            if (type != null && !type.equals("function")) throw new Json.Bad("Unknown tool call");
            if (id != null && !id.isEmpty()) part.id = id;
            if (piece.get("function") == null) continue;
            Map<String, Object> function = Json.object(piece.get("function"));
            String name = Json.text(function, "name"), arguments = Json.text(function, "arguments");
            if (name != null && !name.isEmpty()) part.name = name;
            if (arguments != null) part.arguments.append(arguments);
            if (part.arguments.length() > MAX_ARGUMENTS) throw new Json.Bad("Tool call too long");
        }
    }

    /** The "reasoning_details" of one piece. Pieces of the same note are joined. */
    void think(Object pieces) {
        for (Object one : Json.list(pieces)) {
            Map<String, Object> piece = Json.object(one);
            thinking += Json.write(piece).length();
            if (thinking > MAX_THINKING) throw new Json.Bad("Notes too long");
            Object index = piece.get("index");
            String key = index == null ? "alone " + notes.size() : index + " " + piece.get("type");
            Map<String, Object> note = notes.get(key);
            if (note == null) { notes.put(key, new LinkedHashMap<>(piece)); continue; }
            for (Map.Entry<String, Object> field : piece.entrySet()) {
                Object old = note.get(field.getKey()), value = field.getValue();
                boolean grows = field.getKey().equals("text") || field.getKey().equals("summary") || field.getKey().equals("data");
                if (value == null) continue;
                note.put(field.getKey(), grows && old instanceof String && value instanceof String ? (String) old + value : value);
            }
        }
    }

    String thinking() { return notes.isEmpty() ? "" : Json.write(new ArrayList<Object>(notes.values())); }

    List<Call> calls() {
        List<Call> result = new ArrayList<>();
        for (Map.Entry<Integer, Part> one : parts.entrySet()) {
            Part part = one.getValue();
            if (part.name == null || part.name.length() > 128) throw new Json.Bad("Tool call without a name");
            String id = part.id == null || part.id.length() > 256 ? "call_" + one.getKey() : part.id;
            result.add(new Call(id, part.name, part.arguments.toString()));
        }
        return result;
    }

    /** What the model wants to send, or null when it cannot be read. Nothing is guessed. */
    static Map<String, Object> arguments(String text) {
        if (text.trim().isEmpty()) return new LinkedHashMap<>();
        try { return Json.object(text); } catch (Json.Bad unreadable) { return null; }
    }
}
