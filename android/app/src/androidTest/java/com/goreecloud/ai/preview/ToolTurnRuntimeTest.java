package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;

/** One message that takes several steps, against scripted model replies. */
public class ToolTurnRuntimeTest {
    /** Answers in order and remembers what was sent. */
    private static final class Server {
        final List<Fake> seen = new ArrayList<>();
        private final List<String[]> answers = new ArrayList<>();
        Server then(int status, String type, String body) { answers.add(new String[]{"" + status, type, body, null}); return this; }
        Server session(String id, String body) { answers.add(new String[]{"200", "application/json", body, id}); return this; }
        HttpsURLConnection open(URL url) throws IOException {
            if (seen.size() >= answers.size()) throw new IOException("Unexpected request");
            Fake fake = new Fake(url, answers.get(seen.size()));
            seen.add(fake);
            return fake;
        }
    }
    private static final class Fake extends HttpsURLConnection {
        final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        private final String[] answer;
        Fake(URL url, String[] answer) { super(url); this.answer = answer; }
        Map<String, Object> body() { return Json.object(new String(sent.toByteArray(), StandardCharsets.UTF_8)); }
        @Override public void setRequestProperty(String name, String value) { headers.put(name, value); }
        @Override public OutputStream getOutputStream() { return sent; }
        @Override public int getResponseCode() throws IOException { if (answer[0].equals("0")) throw new IOException("Lost"); return Integer.parseInt(answer[0]); }
        @Override public String getHeaderField(String name) { return name.equalsIgnoreCase("Content-Type") ? answer[1] : name.equalsIgnoreCase("Mcp-Session-Id") ? answer[3] : null; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(answer[2].getBytes(StandardCharsets.UTF_8)); }
        @Override public InputStream getErrorStream() { return getInputStream(); }
        @Override public void disconnect() {} @Override public boolean usingProxy() { return false; } @Override public void connect() {}
        @Override public String getCipherSuite() { return null; } @Override public java.security.cert.Certificate[] getLocalCertificates() { return null; }
        @Override public java.security.cert.Certificate[] getServerCertificates() { return null; }
    }
    private static final ToolOffer OFFER = new ToolOffer(Collections.singletonList(new ToolOffer.Item(1, 7, "Family calendar", new McpTool("add_event", null, "", "{\"type\":\"object\"}", false))));
    private static String chunk(String delta, String reason, String more) {
        return "data: {\"id\":\"g\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"vendor/m\",\"provider\":\"P\",\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + (reason == null ? "null" : "\"" + reason + "\"") + "}]" + more + "}\n\n";
    }
    private static String usage(double cost) { return chunk("{\"role\":\"assistant\",\"content\":\"\"}", "X", ",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"cost\":" + cost + "}"); }
    private static final String ASKS = chunk("{\"role\":\"assistant\",\"content\":\"Let me add it.\"}", null, "")
        + chunk("{\"content\":null,\"tool_calls\":[{\"index\":0,\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"s1_add_event\",\"arguments\":\"{\\\"day\\\":\"}}]}", null, "")
        + chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"Tuesday\\\"}\"}}]}", "tool_calls", "") + usage(0.01).replace("\"X\"", "\"tool_calls\"") + "data: [DONE]\n\n";
    private static final String SAYS = chunk("{\"content\":\"It is on Tuesday.\"}", null, "") + chunk("{\"content\":\"\"}", "stop", "") + usage(0.02).replace("\"X\"", "\"stop\"") + "data: [DONE]\n\n";

    private static final class Outcome { String text = ""; LocalTurnController.Failure failure; boolean complete; OpenRouterRun run; int leases; Server server; List<ToolCalls.Call> asked = new ArrayList<>(); }
    private static Outcome run(boolean offered, boolean refuse, String... replies) throws Exception {
        Outcome out = new Outcome();
        out.server = new Server();
        for (String reply : replies) out.server.then(200, "text/event-stream", reply);
        ScheduledExecutorService stopper = Executors.newSingleThreadScheduledExecutor();
        OpenRouterRequest request = OpenRouterRequest.automatic("Add it on Tuesday", OpenRouterHistory.empty(), true);
        if (offered) request = request.offering(OFFER);
        OpenRouterTurnCall.CredentialLease lease = () -> { out.leases++; return "sk-or-v1-0123456789abcdefghij".toCharArray(); };
        OpenRouterTurnCall call = new OpenRouterTurnCall(request, lease, Runnable::run, stopper, () -> out.server.open(OpenRouterRequest.ENDPOINT.toURL()))
            .withTools(new OpenRouterTurnCall.ToolRunner() {
                @Override public List<String> run(List<ToolCalls.Call> calls) throws IOException { if (refuse) throw new IOException("Stopped"); out.asked.addAll(calls); return Collections.nCopies(calls.size(), "Added."); }
                @Override public void stop() {}
            }, () -> lease);
        call.start("Add it on Tuesday", new LocalTurnSession.Listener() {
            @Override public void onText(String delta) { out.text += delta; }
            @Override public void onComplete() { out.complete = true; }
            @Override public void onFailure() { fail(); }
            @Override public void onFailure(LocalTurnController.Failure reason) { out.failure = reason; }
        });
        out.run = call.run();
        stopper.shutdownNow();
        return out;
    }

    @Test public void theToolRunsBetweenTwoStepsAndTheCostIsAddedUp() throws Exception {
        Outcome out = run(true, false, ASKS, SAYS);
        assertTrue(String.valueOf(out.failure), out.complete);
        assertEquals("Let me add it.\n\nIt is on Tuesday.", out.text);
        assertEquals("{\"day\":\"Tuesday\"}", out.asked.get(0).arguments);
        assertEquals(2, out.leases);
        assertEquals(0.03, out.run.cost, 0.0001); assertEquals(20, out.run.inputTokens);
        Map<String, Object> second = out.server.seen.get(1).body();
        assertEquals("vendor/m", second.get("model"));
        List<Object> messages = Json.list(second.get("messages"));
        assertEquals("Added.", Json.object(messages.get(messages.size() - 1)).get("content"));
        assertEquals("c1", Json.object(messages.get(messages.size() - 1)).get("tool_call_id"));
    }

    @Test public void withoutAnOfferNoToolCallIsAccepted() throws Exception {
        Outcome out = run(false, false, ASKS);
        assertEquals(LocalTurnController.Failure.INVALID_REPLY, out.failure); assertTrue(out.asked.isEmpty()); assertEquals(1, out.server.seen.size());
    }

    @Test public void aModelThatNeverStopsAskingIsStopped() throws Exception {
        String[] forever = new String[ToolOffer.MAX_ROUNDS + 1];
        Arrays.fill(forever, ASKS);
        Outcome out = run(true, false, forever);
        assertEquals(ToolOffer.MAX_ROUNDS, out.asked.size());
        assertEquals(LocalTurnController.Failure.INVALID_REPLY, out.failure);
        assertEquals("none", out.server.seen.get(ToolOffer.MAX_ROUNDS).body().get("tool_choice"));
    }

    @Test public void aStoppedToolEndsTheMessage() throws Exception {
        Outcome out = run(true, true, ASKS);
        assertEquals(LocalTurnController.Failure.INVALID_REPLY, out.failure); assertEquals(1, out.server.seen.size());
    }
}
