package com.goreecloud.ai.preview;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read-only catalog metadata. Never creates a request, grants a tool, or selects a provider. */
final class OpenRouterCatalog {
    static final int MAX_ROWS = 1000;
    static final int MAX_BYTES = 4 * 1024 * 1024;

    static final class Model {
        final String id;
        final long context;
        final String promptPerMillion, completionPerMillion;
        Model(String id, long context, String prompt, String completion) {
            this.id = id;
            this.context = context;
            this.promptPerMillion = prompt;
            this.completionPerMillion = completion;
        }
    }

    static List<Model> parse(Reader source) throws IOException {
        List<Model> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        try (JsonReader json = new JsonReader(source)) {
            json.setLenient(false);
            json.beginObject();
            if (!json.hasNext() || !"data".equals(json.nextName())) throw invalid();
            json.beginArray();
            int rows = 0;
            while (json.hasNext()) {
                if (++rows > MAX_ROWS) throw invalid();
                Model model = row(json);
                if (model != null) {
                    if (!ids.add(model.id)) throw invalid();
                    result.add(model);
                }
            }
            json.endArray();
            if (json.hasNext()) throw invalid();
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT) throw invalid();
        }
        result.sort((a,b) -> a.id.compareTo(b.id));
        return Collections.unmodifiableList(result);
    }

    private static Model row(JsonReader json) throws IOException {
        String id = null, prompt = null, completion = null;
        long context = 0;
        boolean textIn = false, textOut = false;
        Set<String> seen = new HashSet<>();
        json.beginObject();
        while (json.hasNext()) {
            String key = json.nextName();
            if (!seen.add(key)) throw invalid();
            switch (key) {
                case "id":
                    if (json.peek() != JsonToken.STRING) throw invalid();
                    id = json.nextString();
                    break;
                case "context_length":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else {
                        if (json.peek() != JsonToken.NUMBER) throw invalid();
                        context = json.nextLong();
                    }
                    break;
                case "architecture":
                    json.beginObject();
                    Set<String> architecture = new HashSet<>();
                    while (json.hasNext()) {
                        String field = json.nextName();
                        if (!architecture.add(field)) throw invalid();
                        if ("input_modalities".equals(field)) textIn = hasText(json);
                        else if ("output_modalities".equals(field)) textOut = hasText(json);
                        else json.skipValue();
                    }
                    json.endObject();
                    break;
                case "pricing":
                    if (json.peek() == JsonToken.NULL) { json.nextNull(); break; }
                    json.beginObject();
                    Set<String> pricing = new HashSet<>();
                    while (json.hasNext()) {
                        String field = json.nextName();
                        if (!pricing.add(field)) throw invalid();
                        if ("prompt".equals(field)) prompt = price(json);
                        else if ("completion".equals(field)) completion = price(json);
                        else json.skipValue();
                    }
                    json.endObject();
                    break;
                default: json.skipValue();
            }
        }
        json.endObject();
        if (id == null) throw invalid();
        // Same narrow ID syntax as the existing transport. Routers and variants are not admitted.
        if (id.length() > 128 || id.startsWith("openrouter/")
                || !id.matches("[a-z0-9][a-z0-9._-]*/[a-zA-Z0-9][a-zA-Z0-9._-]*")
                || !textIn || !textOut || context < 1 || context > 100_000_000L) return null;
        return new Model(id, context, prompt, completion);
    }

    private static boolean hasText(JsonReader json) throws IOException {
        boolean found = false;
        if (json.peek() == JsonToken.NULL) { json.nextNull(); return false; }
        json.beginArray();
        int n = 0;
        while (json.hasNext()) {
            if (++n > 32 || json.peek() != JsonToken.STRING) throw invalid();
            found |= "text".equals(json.nextString());
        }
        json.endArray();
        return found;
    }

    private static String price(JsonReader json) throws IOException {
        if (json.peek() == JsonToken.NULL) { json.nextNull(); return null; }
        if (json.peek() != JsonToken.STRING && json.peek() != JsonToken.NUMBER) throw invalid();
        String s = json.nextString();
        // Negative/sentinel, exotic, missing and excessively precise prices are unknown.
        if (s.length() > 32 || !s.matches("[0-9]{1,8}(\\.[0-9]{1,20})?")) return null;
        return new BigDecimal(s).movePointRight(6).stripTrailingZeros().toPlainString();
    }

    private static IOException invalid() { return new IOException("Invalid catalog response"); }
}
