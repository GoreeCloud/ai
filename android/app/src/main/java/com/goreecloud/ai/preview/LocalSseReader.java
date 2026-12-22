package com.goreecloud.ai.preview;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Frames an already open development SSE response without choosing or opening an endpoint. */
final class LocalSseReader {
    static final int MAX_LINE_CHARS = 16_384;
    static final int MAX_EVENT_CHARS = 65_536;
    static final int MAX_STREAM_CHARS = 524_288;

    enum Result { COMPLETE, INCOMPLETE, LIMIT, STOPPED, TIMED_OUT, READ_FAILED }

    interface EventSink {
        /** Returns false to stop reading. Payloads still need validation by the provider adapter. */
        boolean onData(String data);
    }

    private LocalSseReader() {}

    /** The caller owns the reader and must close the transport to interrupt a blocked read. */
    static Result read(Reader source, BooleanSupplier cancelled, EventSink sink) {
        return read(source, cancelled, sink, MAX_LINE_CHARS, MAX_STREAM_CHARS);
    }

    /** Provider adapters may set other finite wire limits; the event limit is shared. */
    static Result read(Reader source, BooleanSupplier cancelled, EventSink sink,
            int maxLineChars, int maxStreamChars) {
        if (maxLineChars < 1 || maxStreamChars < 1) throw new IllegalArgumentException("Invalid stream limit");
        Objects.requireNonNull(source);
        Objects.requireNonNull(cancelled);
        Objects.requireNonNull(sink);
        Reader input = source instanceof BufferedReader ? source : new BufferedReader(source);
        StringBuilder line = new StringBuilder();
        StringBuilder event = new StringBuilder();
        int chars = 0;
        boolean skipLf = false;
        boolean hasData = false;
        try {
            while (!cancelled.getAsBoolean()) {
                int next = input.read();
                if (cancelled.getAsBoolean()) return Result.STOPPED;
                if (next < 0) return Result.INCOMPLETE;
                if (++chars > maxStreamChars) return Result.LIMIT;
                if (chars == 1 && next == '\uFEFF') continue;
                if (skipLf && next == '\n') {
                    skipLf = false;
                    continue;
                }
                skipLf = next == '\r';
                if (next != '\r' && next != '\n') {
                    if (line.length() == maxLineChars) return Result.LIMIT;
                    line.append((char) next);
                    continue;
                }
                if (line.length() == 0) {
                    if (hasData) {
                        String payload = event.toString();
                        if ("[DONE]".equals(payload)) return Result.COMPLETE;
                        if (!sink.onData(payload)) return Result.STOPPED;
                        event.setLength(0);
                        hasData = false;
                    }
                } else if (line.toString().equals("data") || line.indexOf("data:") == 0) {
                    int from = Math.min(5, line.length());
                    if (from < line.length() && line.charAt(from) == ' ') from++;
                    int extra = line.length() - from + (hasData ? 1 : 0);
                    if (extra > MAX_EVENT_CHARS - event.length()) return Result.LIMIT;
                    if (hasData) event.append('\n');
                    event.append(line, from, line.length());
                    hasData = true;
                }
                line.setLength(0);
            }
            return Result.STOPPED;
        } catch (SocketTimeoutException ignored) {
            return cancelled.getAsBoolean() ? Result.STOPPED : Result.TIMED_OUT;
        } catch (IOException ignored) {
            return cancelled.getAsBoolean() ? Result.STOPPED : Result.READ_FAILED;
        }
    }
}
