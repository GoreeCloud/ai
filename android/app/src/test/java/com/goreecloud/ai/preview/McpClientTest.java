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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;

public class McpClientTest {
    private static final String TOOLS = "{\"tools\":[{\"name\":\"look\",\"description\":\"Reads\",\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}},"
        + "{\"name\":\"add_event\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\",\"x-mcp-header\":\"Region\"}}}},{\"name\":\"bad name\",\"inputSchema\":{\"type\":\"object\"}},{\"name\":\"look\",\"inputSchema\":{\"type\":\"object\"}}]";

    /** Answers in order and remembers what was sent. */
    static final class Server implements McpClient.Opener {
        final List<Fake> seen = new ArrayList<>();
        private final List<String[]> answers = new ArrayList<>();
        Server then(int status, String type, String body) { answers.add(new String[]{"" + status, type, body, null}); return this; }
        Server session(String id, String body) { answers.add(new String[]{"200", "application/json", body, id}); return this; }
        @Override public HttpsURLConnection open(URL url) throws IOException {
            if (seen.size() >= answers.size()) throw new IOException("Unexpected request");
            Fake fake = new Fake(url, answers.get(seen.size()));
            seen.add(fake);
            return fake;
        }
    }
    static final class Fake extends HttpsURLConnection {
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
    private static McpClient client(Server server) { return new McpClient("https://tools.example/mcp", "short-lived-key".toCharArray(), server); }
    private static McpTool add() { return new McpTool("add_event", null, "", "{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\",\"x-mcp-header\":\"Region\"}}}", false); }
    private interface Task { Object run() throws IOException; }
    private static McpClient.Why why(Task task) { try { task.run(); } catch (McpClient.Problem problem) { return problem.why; } catch (IOException other) { throw new AssertionError(other); } throw new AssertionError("Worked"); }

    @Test public void listsWithTheNewProtocolAndDropsWhatItCannotUse() throws Exception {
        Server server = new Server().then(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":" + TOOLS + ",\"nextCursor\":\"p2\"}}")
            .then(200, "text/event-stream; charset=utf-8", ": hello\r\n\r\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\r\n\r\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\r\ndata: \"result\":{\"tools\":[{\"name\":\"last\",\"inputSchema\":{\"type\":\"object\"}}]}}\r\n\r\n");
        McpClient.Listing found = client(server).list();
        assertEquals(3, found.tools.size()); assertEquals(2, found.left); assertFalse(found.legacy);
        Fake first = server.seen.get(0);
        assertEquals("2026-07-28", first.headers.get("MCP-Protocol-Version")); assertEquals("tools/list", first.headers.get("Mcp-Method"));
        assertEquals("Bearer short-lived-key", first.headers.get("Authorization")); assertFalse(first.getInstanceFollowRedirects());
        assertEquals("p2", Json.object(server.seen.get(1).body().get("params")).get("cursor"));
    }

    @Test public void callsOnceWithTheHeadersTheServerAsksFor() throws Exception {
        Server server = new Server().then(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"resultType\":\"complete\",\"content\":[{\"type\":\"text\",\"text\":\"Added\"},{\"type\":\"image\",\"data\":\"x\"}],\"isError\":false}}");
        McpClient.Answer answer = client(server).call(add(), Json.object("{\"region\":\"us\"}"), false);
        assertEquals("Added\n\n(image, not shown)", answer.text); assertFalse(answer.problem);
        Fake sent = server.seen.get(0);
        assertEquals("add_event", sent.headers.get("Mcp-Name")); assertEquals("us", sent.headers.get("Mcp-Param-Region"));
        assertEquals("us", Json.object(Json.object(sent.body().get("params")).get("arguments")).get("region"));
    }

    @Test public void fallsBackToTheEarlierProtocol() throws Exception {
        for (String[] refusal : new String[][]{{"400", "text/plain", "Bad Request"}, {"400", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32000,\"message\":\"Server not initialized\"}}"}, {"404", "text/html", "<p>"}}) {
            Server server = new Server().then(Integer.parseInt(refusal[0]), refusal[1], refusal[2])
                .session("abc", "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}}}}")
                .then(202, null, "").then(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":" + TOOLS + "}}").then(200, null, "");
            McpClient.Listing found = client(server).list();
            assertTrue(found.legacy); assertEquals(2, found.tools.size());
            assertEquals("initialize", server.seen.get(1).body().get("method"));
            assertFalse(server.seen.get(2).body().containsKey("id"));
            assertEquals("2025-06-18", server.seen.get(3).headers.get("MCP-Protocol-Version")); assertEquals("abc", server.seen.get(3).headers.get("Mcp-Session-Id"));
            assertFalse(server.seen.get(3).headers.containsKey("Mcp-Method")); assertEquals("DELETE", server.seen.get(4).getRequestMethod());
        }
    }

    @Test public void saysWhyAndNeverAsksTwice() {
        assertEquals(McpClient.Why.KEY, why(() -> client(new Server().then(401, "text/plain", "")).list()));
        assertEquals(McpClient.Why.UNREACHABLE, why(() -> client(new Server().then(503, "text/plain", "")).list()));
        assertEquals(McpClient.Why.UNREACHABLE, why(() -> client(new Server()).list()));
        // A redirect is never followed, so the access key stays with the address the person entered.
        Server away = new Server().then(302, "text/html", "");
        why(() -> client(away).list());
        for (Fake one : away.seen) assertEquals("tools.example", one.getURL().getHost());
        // Whatever goes wrong after a tool was asked for, there is exactly one request.
        for (String[] odd : new String[][]{{"0", null, ""}, {"500", null, ""}, {"400", "application/json", "{}"}, {"404", "text/html", ""}, {"200", "text/html", "<p>"}, {"200", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":9,\"result\":{}}"}, {"200", "text/event-stream", "data: {\n\n"}}) {
            Server server = new Server().then(Integer.parseInt(odd[0]), odd[1], odd[2]);
            assertEquals(odd[0] + odd[1], McpClient.Why.NO_ANSWER, why(() -> client(server).call(add(), Json.object("{}"), false)));
            assertEquals(1, server.seen.size());
        }
        Server refused = new Server().then(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"Unknown\\u202e tool\"}}");
        try { client(refused).call(add(), Json.object("{}"), false); fail(); }
        catch (McpClient.Problem said) { assertEquals(McpClient.Why.SAID_NO, said.why); assertEquals("Unknown tool", said.detail); }
        catch (IOException other) { fail(); }
    }

    @Test public void answersAreBoundedAndPlain() {
        StringBuilder long1 = new StringBuilder(); for (int i = 0; i < 30_000; i++) long1.append('a');
        McpClient.Answer answer = McpClient.answer(Json.object("{\"content\":[{\"type\":\"text\",\"text\":\"" + long1 + "\"}],\"isError\":true}"));
        assertTrue(answer.problem); assertTrue(answer.text.endsWith("left out.)")); assertTrue(answer.text.length() < 24_100);
        assertEquals("{\"a\":1}", McpClient.answer(Json.object("{\"content\":[],\"structuredContent\":{\"a\":1}}")).text);
        assertTrue(McpClient.answer(Json.object("{\"resultType\":\"input_required\"}")).problem);
        try { new McpClient("http://tools.example/mcp", null); fail(); } catch (IllegalArgumentException expected) { }
        try { new McpClient("https://tools.example/mcp", "sk-or-v1-abcdefghijklmnop".toCharArray()); fail(); } catch (IllegalArgumentException expected) { }
    }
}
