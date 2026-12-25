package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;

public final class OpenRouterContractTest {
    private static final String MODEL = "example/test-model", PROVIDER = "example-provider";
    private static final String FIXTURE = "gcai-test-SyntheticOnly0123";
    private static OpenRouterRequest request(String prompt) {
        return OpenRouterRequest.approved(MODEL, PROVIDER, 128, prompt, true);
    }

    @Test public void requestIsExactAndContainsNoImplicitContext() {
        OpenRouterRequest r = request("Test \"quote\"\\ line\n😀");
        assertEquals("https://openrouter.ai/api/v1/chat/completions", OpenRouterRequest.ENDPOINT.toString());
        String body = new String(r.body(), StandardCharsets.UTF_8);
        assertEquals("{\"model\":\"example/test-model\",\"messages\":[{\"role\":\"user\",\"content\":\"Test \\\"quote\\\"\\\\ line\\n😀\"}],\"stream\":true,\"max_tokens\":128,\"provider\":{\"only\":[\"example-provider\"],\"allow_fallbacks\":false,\"data_collection\":\"deny\",\"zdr\":true,\"require_parameters\":true}}", body);
        assertFalse(body.contains(FIXTURE));
        byte[] copy = r.body(); copy[0] = 0;
        assertEquals('{', r.body()[0]);
        r.requirePrompt("Test \"quote\"\\ line\n😀");
        assertThrows(IllegalArgumentException.class, () -> r.requirePrompt("Changed prompt"));
    }

    @Test public void automaticRequestIsExactWithFixedPriceAndPrivacyLimits() {
        OpenRouterRequest r = OpenRouterRequest.automatic("Hello", OpenRouterHistory.empty(), true);
        assertTrue(r.isAutomatic());
        assertFalse(request("Hello").isAutomatic());
        assertEquals("{\"model\":\"openrouter/auto\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}],\"stream\":true,\"max_tokens\":4096,"
                + "\"plugins\":[{\"id\":\"auto-router\",\"cost_tier\":\"low\"}],"
                + "\"provider\":{\"data_collection\":\"deny\",\"zdr\":true,\"max_price\":{\"prompt\":3,\"completion\":15}}}",
                new String(r.body(), StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Hello", OpenRouterHistory.empty(), false));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic(" ", OpenRouterHistory.empty(), true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.automatic("Hello", null, true));
        assertEquals(LocalTurnController.Failure.CREDITS_REQUIRED, OpenRouterTurnCall.statusFailure(402));
        assertEquals(LocalTurnController.Failure.NO_ELIGIBLE_MODEL, OpenRouterTurnCall.statusFailure(404));
        for (String id : new String[]{"openai/gpt-test", "example/model-1:free", "~example/family-latest"})
            assertTrue(id, OpenRouterReply.validModel(id));
        for (String id : new String[]{"", "noslash", "Example/model", "example/model\n", "example/<b>", "example/" + "m".repeat(160)})
            assertFalse(id, OpenRouterReply.validModel(id));
    }

    @Test public void rejectsUnapprovedOrUnboundedRequestsAndRouterAliases() {
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approved(MODEL, PROVIDER, 128, "Text", false));
        for (String model : new String[]{"openrouter/auto", "openrouter/free", "example/model:free", "https://example/model", "example/model\n"}) {
            assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approved(model, PROVIDER, 128, "Text", true));
        }
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approved(MODEL, "all,providers", 128, "Text", true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approved(MODEL, PROVIDER, 0, "Text", true));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterRequest.approved(MODEL, PROVIDER, 4097, "Text", true));
        for (String prompt : new String[]{"", "\u00a0", "😀".repeat(4097), "bad\uD800", "bad\u0000"})
            assertThrows(IllegalArgumentException.class, () -> request(prompt));
    }

    @Test public void validatesBearerAndContentTypeWithoutLeakingCredentials() {
        assertEquals("Bearer " + FIXTURE, OpenRouterTurnCall.authorization(FIXTURE.toCharArray()));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterTurnCall.authorization((FIXTURE+"\r\nHeader:x").toCharArray()));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterTurnCall.authorization(new char[513]));
        assertTrue(OpenRouterTurnCall.eventStream("text/event-stream", null));
        assertTrue(OpenRouterTurnCall.eventStream("text/event-stream; charset=utf-8", "identity"));
        assertFalse(OpenRouterTurnCall.eventStream("text/event-stream; charset=latin1", null));
        assertFalse(OpenRouterTurnCall.eventStream("text/event-stream", "gzip"));
        assertFalse(OpenRouterTurnCall.eventStream("application/json", null));
    }

    @Test public void nonSuccessNeverReadsErrorBodyOrRetries() throws Exception {
        for (int status : new int[]{302, 401, 402, 403, 404, 429, 503, 500}) {
            ExecutorService worker = Executors.newSingleThreadExecutor();
            ScheduledExecutorService stopper = Executors.newSingleThreadScheduledExecutor();
            try {
                FakeConnection c = new FakeConnection(status);
                AtomicInteger openings = new AtomicInteger();
                char[] key = FIXTURE.toCharArray();
                OpenRouterTurnCall call = new OpenRouterTurnCall(request("Synthetic"), () -> key,
                        worker, stopper, () -> { openings.incrementAndGet(); return c; });
                CountDownLatch done = new CountDownLatch(1);
                AtomicReference<LocalTurnController.Failure> failed = new AtomicReference<>();
                call.start("Synthetic", listener(done, failed));
                assertTrue(done.await(3, TimeUnit.SECONDS));
                assertEquals(OpenRouterTurnCall.statusFailure(status), failed.get());
                assertEquals(1, openings.get());
                assertFalse(c.getInstanceFollowRedirects());
                assertEquals("POST", c.getRequestMethod());
                assertEquals("Bearer " + FIXTURE, c.getRequestProperty("Authorization"));
                assertEquals("text/event-stream", c.getRequestProperty("Accept"));
                assertEquals(new String(request("Synthetic").body(), StandardCharsets.UTF_8), c.sent.toString("UTF-8"));
                assertTrue(c.disconnected);
                assertEquals(0, c.reads.get());
                for (char ch : key) assertEquals('\0', ch);
                assertThrows(IllegalStateException.class, () -> call.start("Synthetic", listener(done, failed)));
            } finally { worker.shutdownNow(); stopper.shutdownNow(); }
        }
    }

    @Test public void stoppedOrChangedRequestNeverAcquiresCredentialsOrOpensNetwork() {
        ScheduledExecutorService stopper = Executors.newSingleThreadScheduledExecutor();
        AtomicInteger acquisitions = new AtomicInteger(), openings = new AtomicInteger();
        try {
            OpenRouterTurnCall call = new OpenRouterTurnCall(request("Synthetic"), () -> {
                acquisitions.incrementAndGet(); return FIXTURE.toCharArray();
            }, Runnable::run, stopper, () -> { openings.incrementAndGet(); return new FakeConnection(401); });
            call.requestStop();
            call.start("Synthetic", listener(new CountDownLatch(1), new AtomicReference<>()));
            OpenRouterTurnCall changed = new OpenRouterTurnCall(request("Synthetic"), () -> {
                acquisitions.incrementAndGet(); return FIXTURE.toCharArray();
            }, Runnable::run, stopper, () -> { openings.incrementAndGet(); return new FakeConnection(401); });
            assertThrows(IllegalArgumentException.class, () -> changed.start("Changed",
                    listener(new CountDownLatch(1), new AtomicReference<>())));
            assertEquals(0, acquisitions.get()); assertEquals(0, openings.get());
        } finally { stopper.shutdownNow(); }
    }

    private static LocalTurnSession.Listener listener(CountDownLatch done,
            AtomicReference<LocalTurnController.Failure> failure) {
        return new LocalTurnSession.Listener() {
            public void onText(String text) { fail("Unexpected text"); }
            public void onComplete() { done.countDown(); }
            public void onFailure() { done.countDown(); }
            public void onFailure(LocalTurnController.Failure reason) { failure.set(reason); done.countDown(); }
        };
    }

    private static final class FakeConnection extends HttpsURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final AtomicInteger reads = new AtomicInteger();
        final int status;
        volatile boolean disconnected;
        FakeConnection(int status) throws java.net.MalformedURLException {
            super(new URL("https://openrouter.ai/api/v1/chat/completions"));
            this.status = status;
        }
        public void connect() {}
        public void disconnect() { disconnected = true; }
        public boolean usingProxy() { return false; }
        public int getResponseCode() { return status; }
        public OutputStream getOutputStream() { return sent; }
        public InputStream getInputStream() { reads.incrementAndGet(); throw new AssertionError("Unexpected body read"); }
        public InputStream getErrorStream() { reads.incrementAndGet(); throw new AssertionError("Unexpected error read"); }
        public String getCipherSuite() { return "synthetic"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
    }
}
