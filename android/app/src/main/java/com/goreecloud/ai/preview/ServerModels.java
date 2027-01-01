package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The models that a person's own GoreeCloud AI server offers, and how much each can keep in view. */
final class ServerModels {
    static final int MAX = 32, MAX_NAME = 120, MAX_ANSWER_BYTES = 64 * 1024;
    /** Marks an answer that came from the person's own server, in its saved details. */
    private static final String FROM = "your-server/";

    static final class Model {
        final String id;
        /** In tokens, or 0 when the server does not say. */
        final int view;
        Model(String id, int view) { this.id = id; this.view = view; }
    }

    private ServerModels() {}

    static boolean valid(String id) {
        return id != null && !id.isEmpty() && id.length() <= MAX_NAME && id.chars().allMatch(c -> c > 32 && c < 127 && c != '"' && c != '\\');
    }

    /** What an answer keeps about its model. A name with unusual characters is not kept. */
    static String answered(String id) {
        String kept = FROM + id.substring(id.lastIndexOf('/') + 1);
        return OpenRouterReply.validModel(kept) ? kept : FROM + "model";
    }
    static boolean from(String model) { return model != null && model.startsWith(FROM); }

    /** A file name such as Qwen3-4B-Q4_K_M.gguf as people say it. */
    static String said(String id) {
        String name = id.substring(id.lastIndexOf('/') + 1).replaceFirst("(?i)\\.gguf$", "").replaceFirst("(?i)[-._](i?q[0-9]+(_[a-z0-9]+)*|b?f(16|32))$", "").replace('-', ' ').replace('_', ' ').trim();
        return name.isEmpty() ? id : name;
    }

    /** What the server's computer has left. A long chat and a large model both need it. */
    static final class Memory {
        final String state; final int percent;
        Memory(String state, int percent) { this.state = state; this.percent = percent; }
        boolean scarce() { return !state.equals("ok"); }
        String said() { return state.equals("critical") ? "Almost none" : state.equals("low") ? "Low" : "Plenty"; }
    }
    /** Null when the server does not say. */
    static Memory memory(String answer) {
        try {
            java.util.Map<String, Object> memory = Json.object(Json.object(Json.object(answer).get("data")).get("memory"));
            Object state = memory.get("state"), free = memory.get("available_percent");
            int percent = free instanceof Json.Num ? Integer.parseInt(Json.write(free)) : -1;
            return percent >= 0 && percent <= 100 && java.util.Arrays.asList("ok", "low", "critical").contains(state) ? new Memory((String) state, percent) : null;
        } catch (RuntimeException unreadable) { return null; }
    }

    /** Reads the server's own list. Anything unexpected gives an empty list, so the server's first model is used. */
    static List<Model> read(String answer) {
        List<Model> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            for (Object one : Json.list(Json.object(answer).get("data"))) {
                java.util.Map<String, Object> model = Json.object(one);
                Object id = model.get("id"), view = model.get("context_length");
                if (!(id instanceof String) || !valid((String) id) || !seen.add((String) id)) continue;
                double tokens = view instanceof Json.Num ? Double.parseDouble(Json.write(view)) : 0;
                out.add(new Model((String) id, tokens >= 512 && tokens <= 10_000_000 ? (int) tokens : 0));
                if (out.size() == MAX) break;
            }
        } catch (RuntimeException unreadable) { return Collections.emptyList(); }
        return Collections.unmodifiableList(out);
    }

    /** One line for each model, to remember them between visits. They are names and numbers, never keys. */
    static String write(List<Model> models) {
        StringBuilder out = new StringBuilder();
        for (Model one : models) out.append(one.view).append(' ').append(one.id).append('\n');
        return out.toString();
    }
    static List<Model> kept(String text) {
        List<Model> out = new ArrayList<>();
        if (text != null) for (String line : text.split("\n")) {
            int gap = line.indexOf(' ');
            if (gap < 1 || out.size() == MAX || !line.substring(0, gap).matches("[0-9]{1,8}") || !valid(line.substring(gap + 1))) continue;
            out.add(new Model(line.substring(gap + 1), Integer.parseInt(line.substring(0, gap))));
        }
        return Collections.unmodifiableList(out);
    }

    /** The one to use: the person's choice while it is still offered, otherwise the first. Null when none is known. */
    static Model chosen(List<Model> models, String wanted) {
        for (Model one : models) if (one.id.equals(wanted)) return one;
        return models.isEmpty() ? null : models.get(0);
    }

    /**
     * How much of a chat goes along, in bytes. Half of what the model can keep in view, at about three letters for each
     * token, leaves room for project files, the answer and a model's thinking.
     */
    static int room(int view) {
        if (view <= 0) return OpenRouterHistory.AUTOMATIC_CONTEXT_BYTES;
        return (int) Math.max(1_024, Math.min(OpenRouterHistory.MAX_CONTEXT_BYTES, view * 3L / 2));
    }
}
