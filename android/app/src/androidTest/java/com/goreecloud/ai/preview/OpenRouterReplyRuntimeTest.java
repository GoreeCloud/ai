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

    // The answers of a person's own server were given by the real one with a stand-in model.
    private static final String HEL = "data: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {\"content\": \"Hel\"}, \"finish_reason\": null}]}\n\n",
            LO = ": waiting\n\ndata: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {\"content\": \"lo \\u00fc \\\"q\\\"\"}, \"finish_reason\": null}]}\n\n",
            END = "data: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {}, \"finish_reason\": \"stop\"}], \"usage\": {\"prompt_tokens\": 11, \"completion_tokens\": 5, \"total_tokens\": 16}}\n\n";
    @Test public void theServersAnswerIsRead() {
        StringBuilder text = new StringBuilder(); OpenRouterRun[] run = {null}; String[] model = {null};
        assertEquals(LocalGatewayReply.Result.COMPLETE, OpenRouterReply.readOwn(new StringReader(HEL + LO + END + DONE), () -> false, part -> { text.append(part); return true; }, m -> model[0] = m, r -> run[0] = r));
        assertEquals("Hello \u00fc \"q\"", text.toString());
        assertEquals("Qwen3-4B.gguf", run[0].shortModel()); assertEquals(5, run[0].outputTokens); assertEquals("", run[0].price());
        assertTrue(ServerModels.from(model[0])); assertFalse(ServerModels.from("qwen/qwen3-4b"));
        // Without the last line the answer was cut off, and an error in the middle is never shown as an answer.
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, OpenRouterReply.readOwn(new StringReader(HEL + END), () -> false, part -> true, m -> { }, r -> { }));
        assertEquals(LocalGatewayReply.Result.INVALID_REPLY, OpenRouterReply.readOwn(new StringReader(HEL + "data: {\"error\": {\"code\": 502, \"message\": \"The model did not finish its answer\"}}\n\n"), () -> false, part -> true, m -> { }, r -> { }));
        assertEquals(LocalGatewayReply.Result.LIMIT, OpenRouterReply.readOwn(new StringReader(HEL + END.replace("stop", "length") + DONE), () -> false, part -> true, m -> { }, r -> { }));
        // OpenRouter's answers still need a vendor's name.
        assertEquals(LocalGatewayReply.Result.INVALID_REPLY, OpenRouterReply.read(new StringReader(HEL + END + DONE), null, () -> false, part -> true, m -> { }));
        OpenRouterHistory kept = OpenRouterHistory.empty().append(new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Hi", "Hello", null), run[0]);
        try { assertEquals("Qwen3-4B.gguf", OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(kept)).exchanges().get(0).run.shortModel()); } catch (java.io.IOException e) { throw new AssertionError(e); }
    }
}
