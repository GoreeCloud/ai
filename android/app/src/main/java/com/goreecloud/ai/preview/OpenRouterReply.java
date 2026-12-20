package com.goreecloud.ai.preview;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Bounded text-only OpenRouter SSE decoder. Tool calls and incomplete turns fail closed. */
final class OpenRouterReply {
    private OpenRouterReply() {}
    private static final class Frame {
        String content = "";
        boolean stop, usageOnly;
    }

    static LocalGatewayReply.Result read(Reader source, String selectedModel,
            BooleanSupplier cancelled, LocalSseReader.EventSink sink) {
        boolean[] stopped = {false}, usage = {false}, invalid = {false};
        LocalSseReader.Result result = LocalSseReader.read(source, cancelled, payload -> {
            Frame frame;
            try {
                frame = frame(payload, selectedModel);
                if (frame.usageOnly) {
                    require(stopped[0] && !usage[0]);
                    usage[0] = true;
                    return true;
                }
                require(!stopped[0]);
                stopped[0] = frame.stop;
            } catch (IOException | RuntimeException rejected) {
                invalid[0] = true;
                return false;
            }
            return frame.content.isEmpty() || sink.onData(frame.content);
        });
        if (invalid[0]) return LocalGatewayReply.Result.INVALID_REPLY;
        switch (result) {
            case COMPLETE: return stopped[0] ? LocalGatewayReply.Result.COMPLETE : LocalGatewayReply.Result.INCOMPLETE;
            case LIMIT: return LocalGatewayReply.Result.LIMIT;
            case STOPPED: return LocalGatewayReply.Result.STOPPED;
            case TIMED_OUT: return LocalGatewayReply.Result.TIMED_OUT;
            case READ_FAILED: return LocalGatewayReply.Result.READ_FAILED;
            default: return LocalGatewayReply.Result.INCOMPLETE;
        }
    }

    private static Frame frame(String payload, String selectedModel) throws IOException {
        Frame frame = new Frame();
        boolean choicesSeen = false, modelSeen = false, usageSeen = false;
        Set<String> seen = new HashSet<>();
        try (JsonReader json = new JsonReader(new StringReader(payload))) {
            json.setLenient(false);
            json.beginObject();
            while (json.hasNext()) {
                String name = json.nextName();
                require(seen.add(name));
                switch (name) {
                    case "model":
                        require(json.peek() == JsonToken.STRING && selectedModel.equals(json.nextString()));
                        modelSeen = true;
                        break;
                    case "choices":
                        choicesSeen = true;
                        json.beginArray();
                        if (!json.hasNext()) frame.usageOnly = true;
                        else choice(json, frame);
                        require(!json.hasNext());
                        json.endArray();
                        break;
                    case "usage":
                        usageSeen = json.peek() == JsonToken.BEGIN_OBJECT;
                        json.skipValue();
                        break;
                    case "error":
                        throw new IOException("Provider error");
                    case "id": case "object": case "created": case "provider":
                    case "system_fingerprint": case "service_tier":
                        // Metadata is untrusted; do not display, execute, or persist it.
                        require(json.peek() != JsonToken.BEGIN_ARRAY && json.peek() != JsonToken.BEGIN_OBJECT);
                        json.skipValue();
                        break;
                    default:
                        throw new IOException("Unsupported response field");
                }
            }
            json.endObject();
            require(json.peek() == JsonToken.END_DOCUMENT && choicesSeen && modelSeen);
            if (frame.usageOnly) require(usageSeen);
        }
        return frame;
    }

    private static void choice(JsonReader json, Frame frame) throws IOException {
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
                    delta(json, frame);
                    break;
                case "finish_reason":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else {
                        require(json.peek() == JsonToken.STRING && "stop".equals(json.nextString()));
                        frame.stop = true;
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

    private static void delta(JsonReader json, Frame frame) throws IOException {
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
                default:
                    // No tool calls, reasoning payloads, arbitrary components, or refusal envelopes.
                    throw new IOException("Unsupported delta");
            }
        }
        json.endObject();
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid OpenRouter text stream");
    }
}
