package com.goreecloud.ai.preview;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Strict decoder for the GoreeCloud development gateway's single-choice SSE response. */
final class LocalGatewayReply {
    enum Result { COMPLETE, INVALID_REPLY, INCOMPLETE, LIMIT, STOPPED, TIMED_OUT, READ_FAILED }

    private LocalGatewayReply() {}

    static Result read(Reader source, BooleanSupplier cancelled, LocalSseReader.EventSink onText) {
        Objects.requireNonNull(onText);
        boolean[] sawStop = {false};
        boolean[] invalid = {false};
        LocalSseReader.Result result = LocalSseReader.read(source, cancelled, data -> {
            final String content;
            try {
                if (sawStop[0]) throw new IOException("Event after stop");
                content = readFrame(data);
            } catch (IOException | IllegalStateException ignored) {
                invalid[0] = true;
                return false;
            }
            if (content == null) {
                sawStop[0] = true;
                return true;
            }
            return onText.onData(content);
        });
        if (invalid[0]) return Result.INVALID_REPLY;
        switch (result) {
            case COMPLETE: return sawStop[0] ? Result.COMPLETE : Result.INCOMPLETE;
            case LIMIT: return Result.LIMIT;
            case STOPPED: return Result.STOPPED;
            case TIMED_OUT: return Result.TIMED_OUT;
            case READ_FAILED: return Result.READ_FAILED;
            default: return Result.INCOMPLETE;
        }
    }

    // Returns null only for the gateway's terminal stop event.
    private static String readFrame(String data) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(data))) {
            reader.setLenient(false);
            reader.beginObject();
            require("choices".equals(reader.nextName()));
            reader.beginArray();
            reader.beginObject();
            boolean indexSeen = false;
            boolean deltaSeen = false;
            boolean reasonSeen = false;
            boolean finished = false;
            String content = null;
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "index":
                        require(!indexSeen && reader.peek() == JsonToken.NUMBER);
                        require("0".equals(reader.nextString()));
                        indexSeen = true;
                        break;
                    case "delta":
                        require(!deltaSeen);
                        deltaSeen = true;
                        reader.beginObject();
                        if (reader.hasNext()) {
                            require("content".equals(reader.nextName()) && reader.peek() == JsonToken.STRING);
                            content = reader.nextString();
                            require(isWellFormedText(content));
                            require(!reader.hasNext());
                        }
                        reader.endObject();
                        break;
                    case "finish_reason":
                        require(!reasonSeen);
                        reasonSeen = true;
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull();
                        } else {
                            require(reader.peek() == JsonToken.STRING);
                            require("stop".equals(reader.nextString()));
                            finished = true;
                        }
                        break;
                    default:
                        throw new IOException("Unexpected field");
                }
            }
            require(indexSeen && deltaSeen && reasonSeen && (finished == (content == null)));
            reader.endObject();
            reader.endArray();
            reader.endObject();
            require(reader.peek() == JsonToken.END_DOCUMENT);
            return content;
        }
    }

    // Android's JSON decoder can return a lone escaped surrogate as a Java char.
    static boolean isWellFormedText(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    private static void require(boolean expected) throws IOException {
        if (!expected) throw new IOException("Invalid gateway reply");
    }
}
