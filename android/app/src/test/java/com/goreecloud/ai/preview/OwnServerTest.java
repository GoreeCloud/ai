package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** Messages for a person's own GoreeCloud AI server. OpenRouterReplyRuntimeTest reads its answers. */
public class OwnServerTest {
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

    @Test public void theServersReasonIsUnderstoodAndNothingElseIs() {
        String loading = "{\"error\": {\"code\": 503, \"message\": \"x\", \"type\": \"model_loading\"}}", full = "{\"error\": {\"code\": 400, \"type\": \"context_full\", \"used\": 9000}}";
        assertEquals(LocalTurnController.Failure.MODEL_LOADING, OpenRouterTurnCall.serverFailure(503, loading));
        assertEquals(LocalTurnController.Failure.CONTEXT_FULL, OpenRouterTurnCall.serverFailure(400, full));
        assertEquals(LocalTurnController.Failure.TRANSPORT, OpenRouterTurnCall.serverFailure(400, loading));
        for (String other : new String[]{full, "", "[]", "{\"error\": null}", "{\"error\": {\"code\": 503}}", "{\"error\": {\"type\": \"model_load"})
            assertEquals(other, LocalTurnController.Failure.GATEWAY_UNAVAILABLE, OpenRouterTurnCall.serverFailure(503, other));
    }

    @Test public void littleMemoryIsToldApartFromEnough() {
        String answer = "{\"data\": {\"memory\": {\"state\": \"%s\", \"available_percent\": %d}}}";
        assertFalse(ServerModels.memory(String.format(answer, "ok", 40)).scarce());
        assertTrue(ServerModels.memory(String.format(answer, "low", 7)).scarce());
        assertTrue(ServerModels.memory(String.format(answer, "critical", 3)).scarce());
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

    @Test public void namesAndMemoryAreSaidPlainly() {
        String[][] names = {{"Qwen3-4B-Q4_K_M.gguf", "Qwen3 4B"}, {"qwen2.5-1.5b-instruct-fp16.gguf", "qwen2.5 1.5b instruct fp16"}, {"models/Gemma_3-F16.GGUF", "Gemma 3"}, {"small", "small"}, {"your-server/Qwen3-4B.gguf", "Qwen3 4B"}, {"-", "-"}};
        for (String[] one : names) assertEquals(one[1], ServerModels.said(one[0]));
        ServerModels.Memory left = ServerModels.memory("{\"data\": {\"memory\": {\"state\": \"low\", \"available_percent\": 7}}}");
        assertEquals("Low", left.said()); assertEquals(7, left.percent);
        for (String none : new String[]{"{\"data\": {\"memory\": {\"state\": \"unknown\"}}}", "{\"data\": {\"memory\": {\"state\": \"ok\", \"available_percent\": 460}}}", "{}", ""}) assertNull(ServerModels.memory(none));
    }

    @Test public void tokensOfAServerAreCheckedButNotGuessed() {
        assertEquals("Bearer gcai_a.b~c+/=", OpenRouterTurnCall.serverAuthorization("gcai_a.b~c+/=".toCharArray()));
        for (String bad : new String[]{"short", "line\nbreak1", "with space", "ümlaut-token"}) assertThrows(bad, IllegalArgumentException.class, () -> OpenRouterTurnCall.serverAuthorization(bad.toCharArray()));
    }
}
