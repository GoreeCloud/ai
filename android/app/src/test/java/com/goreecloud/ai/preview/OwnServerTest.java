package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** Messages for a person's own GoreeCloud AI server. The answers below were given by the real server with a stand-in model. */
public class OwnServerTest {
    private static final String HEL = "data: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {\"content\": \"Hel\"}, \"finish_reason\": null}]}\n\n",
            LO = ": waiting\n\ndata: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {\"content\": \"lo \\u00fc \\\"q\\\"\"}, \"finish_reason\": null}]}\n\n",
            END = "data: {\"object\": \"chat.completion.chunk\", \"model\": \"Qwen3-4B.gguf\", \"choices\": [{\"index\": 0, \"delta\": {}, \"finish_reason\": \"stop\"}], \"usage\": {\"prompt_tokens\": 11, \"completion_tokens\": 5, \"total_tokens\": 16}}\n\n",
            DONE = "data: [DONE]\n\n";
    private static LocalTurnController.Snapshot said(long id, String prompt, String reply) { return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, reply, null); }
    private static Map<String, Object> body(OpenRouterRequest request) throws Exception { return Json.object(new String(request.body(), StandardCharsets.UTF_8)); }
    private static OpenRouterRequest ask(String prompt, OpenRouterHistory history, OpenRouterRequest.Extras extras) {
        return OpenRouterRequest.forServer("Qwen3-4B.gguf", prompt, history, "", Collections.<OpenRouterRequest.Source>emptyList(), extras, "");
    }

    @Test public void onlyWhatTheServerAcceptsIsSent() throws Exception {
        byte[] words = "Rent is due on the first.".getBytes(StandardCharsets.UTF_8);
        Attachment file = Attachment.words("Lease.txt", "txt", "Rent is due on the first."), picture = new Attachment(ChatLibrary.newId(), "Door.jpg", Attachment.PICTURE, 900, 10, 10);
        Map<String, byte[]> contents = new HashMap<>(); contents.put(file.id, words);
        OpenRouterHistory history = OpenRouterHistory.empty().appendNext(said(1, "What is this?", "A door."), null, Collections.singletonList(picture));
        OpenRouterRequest request = OpenRouterRequest.forServer("Qwen3-4B.gguf", "When is rent due?", history, "Be brief.", Collections.<OpenRouterRequest.Source>emptyList(),
                new OpenRouterRequest.Extras(Collections.singletonList(file), contents), "");
        Map<String, Object> body = body(request);
        assertEquals(new HashSet<>(Arrays.asList("model", "messages", "stream", "max_tokens")), body.keySet());
        assertEquals("Qwen3-4B.gguf", body.get("model")); assertEquals(true, body.get("stream"));
        List<Object> messages = Json.list(body.get("messages")); assertEquals(4, messages.size());
        for (Object one : messages) { assertEquals(new HashSet<>(Arrays.asList("role", "content")), Json.object(one).keySet()); assertTrue(Json.object(one).get("content") instanceof String); }
        assertEquals("system", Json.object(messages.get(0)).get("role"));
        assertTrue(((String) Json.object(messages.get(1)).get("content")).contains("no longer included: Door.jpg"));
        assertTrue(((String) Json.object(messages.get(3)).get("content")).contains("Rent is due on the first."));
        String text = new String(request.body(), StandardCharsets.UTF_8);
        for (String never : new String[]{"openrouter", "max_price", "provider", "plugins", "session_id", "tools"}) assertFalse(never, text.contains(never));
        assertTrue(request.own); assertFalse(request.isAutomatic());
        assertThrows(IllegalArgumentException.class, () -> request.routedBy(RouterMode.SMART, "", false));
        assertFalse(body(OpenRouterRequest.forServer("", "Hi", OpenRouterHistory.empty(), "", Collections.<OpenRouterRequest.Source>emptyList(), OpenRouterRequest.Extras.NONE, "")).containsKey("model"));
        byte[] jpeg = new byte[900]; jpeg[0] = (byte) 0xFF; jpeg[1] = (byte) 0xD8; jpeg[2] = (byte) 0xFF; contents.put(picture.id, jpeg);
        assertThrows(IllegalArgumentException.class, () -> ask("Look", OpenRouterHistory.empty(), new OpenRouterRequest.Extras(Collections.singletonList(picture), contents)));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.forServer("a b", "Hi", OpenRouterHistory.empty(), "", Collections.<OpenRouterRequest.Source>emptyList(), OpenRouterRequest.Extras.NONE, ""));
    }

    @Test public void aLongChatStaysWithinTheServersLimits() throws Exception {
        OpenRouterHistory history = OpenRouterHistory.empty();
        for (int i = 1; i <= 200; i++) history = history.append(said(i, "q" + i, "a" + i));
        List<Object> messages = Json.list(body(ask("Next", history, OpenRouterRequest.Extras.NONE)).get("messages"));
        assertEquals(253, messages.size()); assertEquals("user", Json.object(messages.get(0)).get("role")); assertEquals("q75", Json.object(messages.get(0)).get("content"));
    }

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
        OpenRouterHistory kept = OpenRouterHistory.empty().append(said(1, "Hi", "Hello"), run[0]);
        try { assertEquals("Qwen3-4B.gguf", OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(kept)).exchanges().get(0).run.shortModel()); } catch (java.io.IOException e) { throw new AssertionError(e); }
    }

    @Test public void theListOfModelsIsReadAndRemembered() {
        List<ServerModels.Model> models = ServerModels.read("{\"object\": \"list\", \"data\": [{\"id\": \"small\", \"object\": \"model\", \"context_length\": 4096}, {\"id\": \"Qwen3-4B.gguf\", \"object\": \"model\", \"context_length\": null}, {\"id\": \"small\"}, {\"id\": \"a b\"}, {\"id\": 5}]}");
        assertEquals(2, models.size()); assertEquals(4096, models.get(0).view); assertEquals(0, models.get(1).view);
        List<ServerModels.Model> again = ServerModels.kept(ServerModels.write(models));
        assertEquals("Qwen3-4B.gguf", ServerModels.chosen(again, "Qwen3-4B.gguf").id); assertEquals("small", ServerModels.chosen(again, "gone").id); assertNull(ServerModels.chosen(ServerModels.kept(null), "x"));
        for (String bad : new String[]{"", "[]", "{\"data\": {}}", "nothing"}) assertTrue(bad, ServerModels.read(bad).isEmpty());
        assertTrue(ServerModels.kept("x\n12\n9999999999 a\n5 b\u0007").isEmpty());
        assertEquals(6_144, ServerModels.room(4_096)); assertEquals(OpenRouterHistory.MAX_CONTEXT_BYTES, ServerModels.room(262_144)); assertEquals(OpenRouterHistory.AUTOMATIC_CONTEXT_BYTES, ServerModels.room(0));
    }

    @Test public void tokensOfAServerAreCheckedButNotGuessed() {
        assertEquals("Bearer gcai_a.b~c+/=", OpenRouterTurnCall.serverAuthorization("gcai_a.b~c+/=".toCharArray()));
        for (String bad : new String[]{"short", "line\nbreak1", "with space", "ümlaut-token"}) assertThrows(bad, IllegalArgumentException.class, () -> OpenRouterTurnCall.serverAuthorization(bad.toCharArray()));
    }
}
