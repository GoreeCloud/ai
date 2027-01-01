package com.goreecloud.ai.preview;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Bounded OpenRouter SSE decoder. Refusals and incomplete turns fail closed, and so do tool calls unless tools were offered.
 * Follows the published chat completion chunk schema, including OpenRouter's accounting chunk,
 * which carries one content-free choice repeating the terminal finish_reason.
 */
final class OpenRouterReply {
    // Per-token chunks repeat metadata, so wire size far exceeds the visible reply.
    // LocalTurnController separately bounds the text that is actually retained.
    static final int MAX_LINE_CHARS = LocalSseReader.MAX_EVENT_CHARS;
    static final int MAX_STREAM_CHARS = 4 * 1024 * 1024;

    private OpenRouterReply() {}
    private static final class Frame {
        String content = "", reason, model;
        boolean usage, emptyChoices;
        long inputTokens = OpenRouterRun.UNKNOWN, outputTokens = OpenRouterRun.UNKNOWN;
        double cost = OpenRouterRun.UNKNOWN;
    }

    static LocalGatewayReply.Result read(Reader source, String selectedModel,
            BooleanSupplier cancelled, LocalSseReader.EventSink sink) {
        return read(source, java.util.Objects.requireNonNull(selectedModel), cancelled, sink, model -> {});
    }

    /** A null selectedModel admits any well-formed model ID, because automatic routing chooses it. */
    static LocalGatewayReply.Result read(Reader source, String selectedModel,
            BooleanSupplier cancelled, LocalSseReader.EventSink sink, Consumer<String> onModel) {
        return read(source, selectedModel, cancelled, sink, onModel, run -> {});
    }

    /** The answer of the person's own server. It names a model from its own list, not a vendor's. */
    static LocalGatewayReply.Result readOwn(Reader source, BooleanSupplier cancelled, LocalSseReader.EventSink sink, Consumer<String> onModel, Consumer<OpenRouterRun> onUsage) {
        return read(source, null, cancelled, sink, onModel, onUsage, null, true);
    }

    /** Usage is reported at most once, with its model and without timing. It never affects acceptance. */
    static LocalGatewayReply.Result read(Reader source, String selectedModel, BooleanSupplier cancelled,
            LocalSseReader.EventSink sink, Consumer<String> onModel, Consumer<OpenRouterRun> onUsage) {
        return read(source, selectedModel, cancelled, sink, onModel, onUsage, null);
    }

    /** With tools offered, what the model asks for is collected in [calls]. Without them any tool call is refused. */
    static LocalGatewayReply.Result read(Reader source, String selectedModel, BooleanSupplier cancelled,
            LocalSseReader.EventSink sink, Consumer<String> onModel, Consumer<OpenRouterRun> onUsage, ToolCalls calls) {
        return read(source, selectedModel, cancelled, sink, onModel, onUsage, calls, false);
    }

    private static LocalGatewayReply.Result read(Reader source, String selectedModel, BooleanSupplier cancelled,
            LocalSseReader.EventSink sink, Consumer<String> onModel, Consumer<OpenRouterRun> onUsage, ToolCalls calls, boolean own) {
        String[] terminal = {null};
        boolean[] accounted = {false}, invalid = {false};
        LocalSseReader.Result result = LocalSseReader.read(source, cancelled, payload -> {
            Frame frame;
            try {
                frame = frame(payload, selectedModel, calls, own);
                onModel.accept(frame.model);
                if (frame.usage) onUsage.accept(new OpenRouterRun(frame.model, frame.inputTokens,
                        frame.outputTokens, frame.cost, OpenRouterRun.UNKNOWN));
                require(!accounted[0]);
                if (terminal[0] != null) {
                    // Only one accounting chunk may follow the terminal reason, never more text.
                    require(frame.usage && frame.content.isEmpty()
                            && (frame.emptyChoices || terminal[0].equals(frame.reason)));
                    accounted[0] = true;
                    return true;
                }
                require(!frame.emptyChoices);
                terminal[0] = frame.reason;
            } catch (IOException | RuntimeException rejected) {
                invalid[0] = true;
                return false;
            }
            return frame.content.isEmpty() || sink.onData(frame.content);
        }, MAX_LINE_CHARS, MAX_STREAM_CHARS);
        if (invalid[0]) return LocalGatewayReply.Result.INVALID_REPLY;
        switch (result) {
            case COMPLETE:
                if ("stop".equals(terminal[0]) || "tool_calls".equals(terminal[0]) && calls != null && calls.any()) return LocalGatewayReply.Result.COMPLETE;
                // A reply cut at the approved output limit is never recorded as complete.
                return "length".equals(terminal[0]) ? LocalGatewayReply.Result.LIMIT
                        : LocalGatewayReply.Result.INCOMPLETE;
            case LIMIT: return LocalGatewayReply.Result.LIMIT;
            case STOPPED: return LocalGatewayReply.Result.STOPPED;
            case TIMED_OUT: return LocalGatewayReply.Result.TIMED_OUT;
            case READ_FAILED: return LocalGatewayReply.Result.READ_FAILED;
            default: return LocalGatewayReply.Result.INCOMPLETE;
        }
    }

    private static Frame frame(String payload, String selectedModel, ToolCalls calls, boolean own) throws IOException {
        Frame frame = new Frame();
        boolean choicesSeen = false, modelSeen = false;
        Set<String> seen = new HashSet<>();
        try (JsonReader json = new JsonReader(new StringReader(payload))) {
            json.setLenient(false);
            json.beginObject();
            while (json.hasNext()) {
                String name = json.nextName();
                require(seen.add(name));
                switch (name) {
                    case "model":
                        require(json.peek() == JsonToken.STRING);
                        frame.model = json.nextString();
                        if (own) { require(ServerModels.valid(frame.model)); frame.model = ServerModels.answered(frame.model); }
                        else require(selectedModel == null ? validModel(frame.model) : selectedModel.equals(frame.model));
                        modelSeen = true;
                        break;
                    case "choices":
                        choicesSeen = true;
                        json.beginArray();
                        if (!json.hasNext()) frame.emptyChoices = true;
                        else choice(json, frame, calls);
                        require(!json.hasNext());
                        json.endArray();
                        break;
                    case "usage":
                        frame.usage = json.peek() == JsonToken.BEGIN_OBJECT;
                        if (frame.usage) usage(json, frame); else json.skipValue();
                        break;
                    case "error":
                        throw new IOException("Provider error");
                    case "id": case "object": case "created": case "provider":
                    case "system_fingerprint": case "service_tier":
                        // Metadata is untrusted; do not display, execute, or persist it.
                        require(json.peek() != JsonToken.BEGIN_ARRAY && json.peek() != JsonToken.BEGIN_OBJECT);
                        json.skipValue();
                        break;
                    case "openrouter_metadata": case "safeguard_results": case "alignment":
                        // Documented structured metadata, discarded unread within the event bound.
                        json.skipValue();
                        break;
                    default:
                        throw new IOException("Unsupported response field");
                }
            }
            json.endObject();
            require(json.peek() == JsonToken.END_DOCUMENT && choicesSeen && modelSeen);
            if (frame.emptyChoices) require(frame.usage);
        }
        return frame;
    }

    // Tolerant on purpose: unusual accounting must never turn a delivered reply into a failure.
    private static void usage(JsonReader json, Frame frame) throws IOException {
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            if (json.peek() != JsonToken.NUMBER) { json.skipValue(); continue; }
            double value;
            try { value = Double.parseDouble(json.nextString()); }
            catch (NumberFormatException unusual) { continue; }
            if (!(value >= 0 && value < 1e12)) continue;
            switch (name) {
                case "prompt_tokens": frame.inputTokens = (long) value; break;
                case "completion_tokens": frame.outputTokens = (long) value; break;
                case "cost": frame.cost = value; break;
                default: break;
            }
        }
        json.endObject();
    }

    private static void choice(JsonReader json, Frame frame, ToolCalls calls) throws IOException {
        Set<String> seen = new HashSet<>();
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            require(seen.add(name));
            switch (name) {
                case "index":
                    require(json.peek() == JsonToken.NUMBER && "0".equals(json.nextString()));
                    break;
                case "delta":
                    delta(json, frame, calls);
                    break;
                case "finish_reason":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else {
                        require(json.peek() == JsonToken.STRING);
                        String reason = json.nextString();
                        // content_filter, error and unknown reasons are not replies. A tool call is one only when tools were offered.
                        require("stop".equals(reason) || "length".equals(reason) || calls != null && "tool_calls".equals(reason));
                        frame.reason = reason;
                    }
                    break;
                case "native_finish_reason": case "logprobs":
                    // Only unused scalar metadata is admitted in this narrow text slice.
                    require(json.peek() != JsonToken.BEGIN_OBJECT && json.peek() != JsonToken.BEGIN_ARRAY);
                    json.skipValue();
                    break;
                default: throw new IOException("Unsupported choice");
            }
        }
        json.endObject();
        require(seen.contains("index") && seen.contains("delta") && seen.contains("finish_reason"));
    }

    private static void delta(JsonReader json, Frame frame, ToolCalls calls) throws IOException {
        Set<String> seen = new HashSet<>();
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            require(seen.add(name));
            switch (name) {
                case "role":
                    require(json.peek() == JsonToken.STRING && "assistant".equals(json.nextString()));
                    break;
                case "content":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else {
                        require(json.peek() == JsonToken.STRING);
                        frame.content = json.nextString();
                        require(LocalGatewayReply.isWellFormedText(frame.content));
                    }
                    break;
                case "reasoning":
                    // Reasoning is never shown, stored, or resent; only the visible reply is used.
                    require(json.peek() == JsonToken.NULL || json.peek() == JsonToken.STRING);
                    json.skipValue();
                    break;
                case "reasoning_details":
                    require(json.peek() == JsonToken.NULL || json.peek() == JsonToken.BEGIN_ARRAY);
                    if (calls == null || json.peek() == JsonToken.NULL) json.skipValue(); else calls.think(tree(json, 0));
                    break;
                case "tool_calls":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else { require(calls != null); calls.add(tree(json, 0)); }
                    break;
                case "refusal": case "audio":
                    // Explicit nulls are ordinary schema fields. Any actual value fails closed.
                    require(json.peek() == JsonToken.NULL);
                    json.nextNull();
                    break;
                default:
                    throw new IOException("Unsupported delta");
            }
        }
        json.endObject();
    }

    /** Reads one value whole. Numbers stay as written. */
    private static Object tree(JsonReader json, int depth) throws IOException {
        require(depth <= Json.MAX_DEPTH);
        switch (json.peek()) {
            case BEGIN_OBJECT: {
                java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
                json.beginObject();
                while (json.hasNext()) { String name = json.nextName(); require(!map.containsKey(name)); map.put(name, tree(json, depth + 1)); }
                json.endObject();
                return map;
            }
            case BEGIN_ARRAY: {
                java.util.List<Object> list = new java.util.ArrayList<>();
                json.beginArray();
                while (json.hasNext()) list.add(tree(json, depth + 1));
                json.endArray();
                return list;
            }
            case STRING: return json.nextString();
            case BOOLEAN: return json.nextBoolean();
            case NUMBER: return new Json.Num(json.nextString());
            case NULL: json.nextNull(); return null;
            default: throw new IOException("Unsupported value");
        }
    }

    static boolean validModel(String id) {
        return id.length() <= 160 && id.matches("~?[a-z0-9][a-z0-9._-]*/[a-zA-Z0-9][a-zA-Z0-9._:-]*");
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid OpenRouter text stream");
    }
}
