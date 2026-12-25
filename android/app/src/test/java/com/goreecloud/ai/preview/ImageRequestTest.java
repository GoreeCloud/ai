package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.Test;

public class ImageRequestTest {
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 1, 2};
    private static String answer(double cost) { return "{\"created\":1,\"data\":[{\"b64_json\":\"" + java.util.Base64.getEncoder().encodeToString(JPEG) + "\",\"media_type\":\"image/jpeg\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3,\"cost\":" + cost + "}}"; }

    @Test public void asksOnlyProvidersThatKeepNothing() {
        ImageRequest plain = new ImageRequest("A red barn", ImageRequest.Quality.LOW, ImageRequest.Shape.WIDE, Collections.<byte[]>emptyList());
        Map<String, Object> body = Json.object(new String(plain.body("krea/krea-2-medium-turbo"), StandardCharsets.UTF_8));
        assertEquals("16:9", body.get("aspect_ratio")); assertEquals("A red barn", body.get("prompt"));
        assertEquals(Boolean.TRUE, Json.object(body.get("provider")).get("zdr")); assertEquals("deny", Json.object(body.get("provider")).get("data_collection"));
        Map<String, Object> change = Json.object(new String(new ImageRequest("Bluer", ImageRequest.Quality.BEST, ImageRequest.Shape.TALL, Collections.singletonList(JPEG)).body("google/gemini-3-pro-image"), StandardCharsets.UTF_8));
        assertNull(change.get("aspect_ratio")); assertEquals(1, Json.list(change.get("input_references")).size());
        try { plain.body("openai/gpt-image-2"); fail(); } catch (IllegalArgumentException expected) { }
        try { ImageRequest.read("{\"data\":[{\"url\":\"https://elsewhere.example/a.png\"}]}"); fail(); } catch (IllegalArgumentException expected) { }
    }

    private static final class Outcome { boolean complete; LocalTurnController.Failure failure; McpClientTest.Server server = new McpClientTest.Server(); List<byte[]> kept = new ArrayList<>(); OpenRouterRun run; }
    private static Outcome make(String[]... answers) {
        Outcome out = new Outcome();
        for (String[] one : answers) out.server.then(Integer.parseInt(one[0]), "application/json", one[1]);
        ScheduledExecutorService stopper = Executors.newSingleThreadScheduledExecutor();
        char[] key = new char[40]; Arrays.fill(key, 'a');
        ImageCall call = new ImageCall(new ImageRequest("A red barn", ImageRequest.Quality.MIDDLE, ImageRequest.Shape.SQUARE, Collections.<byte[]>emptyList()), () -> key::clone, Runnable::run, stopper,
            picture -> { out.kept.add(picture); return picture.length > 3; }, () -> out.server.open(ImageRequest.ENDPOINT.toURL()));
        call.start("A red barn", new LocalTurnSession.Listener() {
            @Override public void onText(String delta) { assertEquals(ImageCall.SAID, delta); }
            @Override public void onComplete() { out.complete = true; }
            @Override public void onFailure() { fail(); }
            @Override public void onFailure(LocalTurnController.Failure reason) { out.failure = reason; }
        });
        out.run = call.run(); stopper.shutdownNow();
        return out;
    }

    @Test public void triesAnotherModelOnlyWhenNothingWasMade() {
        Outcome second = make(new String[]{"404", "{}"}, new String[]{"200", answer(0.035)});
        assertTrue(second.complete); assertEquals("microsoft/mai-image-2.7", second.run.model); assertEquals(0.035, second.run.cost, 0.0001); assertArrayEquals(JPEG, second.kept.get(0));
        Outcome none = make(new String[]{"404", "{}"}, new String[]{"502", "{}"}, new String[]{"404", "{}"});
        assertEquals(LocalTurnController.Failure.NO_ELIGIBLE_MODEL, none.failure); assertEquals(3, none.server.seen.size());
        for (String status : new String[]{"401", "402", "429"}) assertEquals(1, make(new String[]{status, "{}"}).server.seen.size());
        // An answer that cannot be used was still paid for, so nobody else is asked.
        Outcome odd = make(new String[]{"200", "{\"data\":[]}"});
        assertEquals(LocalTurnController.Failure.INVALID_REPLY, odd.failure); assertEquals(1, odd.server.seen.size());
    }

    @Test public void picturesStayWithTheirReply() throws Exception {
        Attachment picture = Attachment.picture("Picture.jpg", JPEG, 10, 10);
        LocalTurnController.Snapshot turn = new LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Draw a barn", ImageCall.SAID, null);
        OpenRouterHistory history = OpenRouterHistory.empty().append(turn, null, Collections.<Attachment>emptyList(), Collections.<ToolUse>emptyList(), Collections.singletonList(picture));
        OpenRouterHistory back = OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(history));
        assertEquals(picture.id, back.exchanges().get(0).drawn.get(0).id); assertEquals(1, back.exchanges().get(0).stored().size());
        assertFalse(new String(OpenRouterRequest.automatic("Next", back, true).body(), StandardCharsets.UTF_8).contains("image"));
    }

    @Test public void offersPicturesOnlyWhenAsked() {
        for (String yes : new String[]{"Draw a picture of a barn", "make me a birthday poster", "Create a simple modern logo for Goree", "please generate an image of the sea"}) assertTrue(yes, ImageRequest.wanted(yes));
        for (String no : new String[]{"How do I draw a circle?", "Make an image gallery page", "What does this picture show?", "Create a budget", "make a photo app"}) assertFalse(no, ImageRequest.wanted(no));
    }
}
