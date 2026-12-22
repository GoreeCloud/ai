package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** Synthetic fixtures shaped after OpenRouter's published chat completion chunk schema. */
public final class OpenRouterReplyRuntimeTest {
    private static final String MODEL = "example/test-model";
    private static final String PREFIX = "data: {\"id\":\"fixture\",\"model\":\"example/test-model\",\"choices\":[{\"index\":0,\"delta\":";
    private static final String START = frame("{\"role\":\"assistant\",\"content\":\"\"}", "null");
    private static final String TEXT = frame("{\"content\":\"Synthetic reply\"}", "null");
    private static final String STOP = frame("{}", "\"stop\"");
    private static final String LENGTH = frame("{\"content\":\"\"}", "\"length\"");
    private static final String DONE = "data: [DONE]\n\n";
    // OpenAI-style accounting: no choice at all.
    private static final String USAGE = "data: {\"model\":\"example/test-model\",\"choices\":[],\"usage\":{\"completion_tokens\":2}}\n\n";
    private static final String BAD_ERROR = "data: {\"model\":\"example/test-model\",\"error\":{\"message\":\"Synthetic error\"},\"choices\":[]}\n\n";

    private static String frame(String delta, String reason) {
        return PREFIX + delta + ",\"finish_reason\":" + reason + "}]}\n\n";
    }

    // OpenRouter-style accounting: one content-free choice repeating the terminal reason.
    private static String accounting(String content, String reason) {
        return "data: {\"id\":\"fixture\",\"provider\":\"Synthetic\",\"model\":\"example/test-model\","
                + "\"object\":\"chat.completion.chunk\",\"created\":1,\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},\"finish_reason\":" + reason
                + ",\"native_finish_reason\":" + reason + "}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,"
                + "\"cost\":0.0001,\"completion_tokens_details\":{\"reasoning_tokens\":0}}}\n\n";
    }

    private static void rejected(String stream) {
        assertEquals(stream, LocalGatewayReply.Result.INVALID_REPLY, read(stream + DONE, new ArrayList<>()));
    }

    @Test public void textOnlyStreamRequiresSelectedModelAndCompleteStop() {
        List<String> output = new ArrayList<>();
        assertEquals(LocalGatewayReply.Result.COMPLETE,
                read(": OPENROUTER PROCESSING\n\n"+START+TEXT+STOP+USAGE+DONE, output));
        assertEquals(List.of("Synthetic reply"), output);
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, read(TEXT+DONE, new ArrayList<>()));
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, read(TEXT+STOP, new ArrayList<>()));
        assertEquals(LocalGatewayReply.Result.STOPPED,
                OpenRouterReply.read(new StringReader(TEXT+STOP+DONE), MODEL, () -> true, text -> { fail(); return true; }));
        for (String bad : new String[]{
                TEXT.replace(MODEL, "other/model"), TEXT.replace("\"index\":0", "\"index\":1"),
                TEXT.replace("\"index\":0", "\"index\":0,\"index\":0"),
                frame("{\"tool_calls\":[]}", "null"), frame("{\"unknown\":\"private\"}", "null"),
                frame("{}", "\"tool_calls\""), frame("{}", "\"error\""), frame("{}", "\"content_filter\""),
                BAD_ERROR, USAGE+TEXT, STOP+TEXT, STOP+USAGE+USAGE, "data: {not-json}\n\n"}) {
            rejected(bad);
        }
    }

    @Test public void publishedAccountingChunkCompletesTheReplyOnce() {
        List<String> output = new ArrayList<>();
        assertEquals(LocalGatewayReply.Result.COMPLETE,
                read(START+TEXT+STOP+accounting("", "\"stop\"")+DONE, output));
        assertEquals(List.of("Synthetic reply"), output);
        rejected(TEXT+STOP+accounting("late text", "\"stop\""));
        rejected(TEXT+STOP+accounting("", "\"length\""));
        rejected(TEXT+STOP+accounting("", "null"));
        rejected(TEXT+STOP+STOP);
        rejected(TEXT+STOP+accounting("", "\"stop\"")+accounting("", "\"stop\""));
        rejected(TEXT+STOP+accounting("", "\"stop\"")+TEXT);
    }

    @Test public void automaticRoutingReportsTheAnsweringModel() {
        List<String> output = new ArrayList<>(), models = new ArrayList<>();
        String stream = (START+TEXT+STOP+accounting("", "\"stop\"")).replace(MODEL, "vendor/chosen-model:exact") + DONE;
        assertEquals(LocalGatewayReply.Result.COMPLETE, OpenRouterReply.read(
                new StringReader(stream), null, () -> false, output::add, models::add));
        assertEquals(List.of("Synthetic reply"), output);
        assertEquals("vendor/chosen-model:exact", models.get(models.size() - 1));
        rejected(stream.replace(DONE, ""));
        List<String> none = new ArrayList<>();
        assertEquals(LocalGatewayReply.Result.INVALID_REPLY, OpenRouterReply.read(
                new StringReader(TEXT.replace(MODEL, "not a model") + DONE), null, () -> false, output::add, none::add));
        assertTrue(none.isEmpty());
    }

    @Test public void outputLimitIsReportedAndNeverComplete() {
        List<String> output = new ArrayList<>();
        assertEquals(LocalGatewayReply.Result.LIMIT,
                read(TEXT+LENGTH+accounting("", "\"length\"")+DONE, output));
        assertEquals(List.of("Synthetic reply"), output);
        assertEquals(LocalGatewayReply.Result.LIMIT, read(TEXT+LENGTH+DONE, new ArrayList<>()));
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, read(TEXT+LENGTH, new ArrayList<>()));
    }

    @Test public void reasoningIsDiscardedAndActionableDeltasFailClosed() {
        List<String> output = new ArrayList<>();
        String reasoning = frame("{\"role\":\"assistant\",\"content\":null,\"reasoning\":\"hidden\","
                + "\"reasoning_details\":[{\"type\":\"reasoning.text\",\"text\":\"hidden\"}],\"refusal\":null}", "null");
        assertEquals(LocalGatewayReply.Result.COMPLETE,
                read(reasoning+TEXT+STOP+accounting("", "\"stop\"")+DONE, output));
        assertEquals(List.of("Synthetic reply"), output);
        String metadata = TEXT.replace("\"choices\":", "\"openrouter_metadata\":{\"a\":[1]},\"service_tier\":null,\"choices\":");
        assertEquals(LocalGatewayReply.Result.COMPLETE, read(metadata+STOP+DONE, new ArrayList<>()));
        rejected(frame("{\"refusal\":\"Synthetic refusal\"}", "null"));
        rejected(frame("{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"run\"}}]}", "null"));
        rejected(frame("{\"audio\":{\"data\":\"AA\"}}", "null"));
        rejected(frame("{\"reasoning\":{\"nested\":true}}", "null"));
    }

    @Test public void approvedOutputLimitFitsTheBoundedStream() {
        // One token per chunk at the maximum approved output, with realistic repeated metadata.
        String chunk = TEXT.replace("Synthetic reply", "word ").replace("\"id\":\"fixture\"",
                "\"id\":\"" + "g".repeat(160) + "\"");
        StringBuilder stream = new StringBuilder();
        for (int i = 0; i < OpenRouterRequest.MAX_OUTPUT_TOKENS; i++) stream.append(chunk);
        assertTrue(stream.length() > LocalSseReader.MAX_STREAM_CHARS);
        int[] pieces = {0};
        assertEquals(LocalGatewayReply.Result.COMPLETE, OpenRouterReply.read(
                new StringReader(stream + STOP + accounting("", "\"stop\"") + DONE), MODEL, () -> false,
                text -> { pieces[0]++; return true; }));
        assertEquals(OpenRouterRequest.MAX_OUTPUT_TOKENS, pieces[0]);
        assertEquals(LocalGatewayReply.Result.LIMIT, OpenRouterReply.read(
                new StringReader(": " + "x".repeat(OpenRouterReply.MAX_LINE_CHARS) + "\n\n"), MODEL,
                () -> false, text -> { fail(); return true; }));
    }

    private static LocalGatewayReply.Result read(String source, List<String> out) {
        return OpenRouterReply.read(new StringReader(source), MODEL, () -> false, out::add);
    }
}
