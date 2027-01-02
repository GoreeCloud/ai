package com.goreecloud.ai.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/**
 * Talks to one tool server the person added. It speaks the 2026-07-28 protocol first and the earlier one, with its
 * opening handshake, when the server does not know the new one. Nothing is ever tried twice once a tool was asked for.
 */
final class McpClient implements AutoCloseable {
    static final String NEW = "2026-07-28", OLD = "2025-11-25";
    private static final List<String> OLD_ONES = Arrays.asList("2025-11-25", "2025-06-18", "2025-03-26");
    static final int MAX_LIST = 8_388_608, MAX_ANSWER = 1_048_576, MAX_TEXT = 24_000, MAX_TOOLS = 2_000, MAX_PAGES = 40;
    static final long LIST_SECONDS = 25, CALL_SECONDS = 90;

    enum Why { KEY, UNREACHABLE, NOT_MCP, STOPPED, NO_ANSWER, SAID_NO }
    /** Why something did not work. The message is for people; [detail] came from the server and is not trusted. */
    static final class Problem extends IOException {
        final Why why; final String detail;
        Problem(Why why, String detail) { super(why.name()); this.why = why; this.detail = McpTool.line(detail == null ? "" : detail, 300); }
    }
    interface Opener { HttpsURLConnection open(URL url) throws IOException; }

    static final class Listing {
        final List<McpTool> tools; final int left; final boolean legacy;
        Listing(List<McpTool> tools, int left, boolean legacy) { this.tools = tools; this.left = left; this.legacy = legacy; }
    }
    static final class Answer {
        final String text; final boolean problem;
        Answer(String text, boolean problem) { this.text = text; this.problem = problem; }
    }
    private static final class Reply { int status; String session; Map<String, Object> message; }

    private final URL endpoint;
    private final Opener opener;
    private final AtomicReference<HttpsURLConnection> active = new AtomicReference<>();
    private volatile boolean stopped;
    private char[] key;
    private long deadline;
    private int id;
    private String session, version;

    McpClient(String endpoint, char[] ownedKey) { this(endpoint, ownedKey, url -> (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY)); }

    McpClient(String endpoint, char[] ownedKey, Opener opener) {
        try {
            if (ownedKey != null) McpInventoryAuthorization.validate(ownedKey);
            this.endpoint = new URL(McpDefinitionStore.endpoint(endpoint));
        } catch (java.net.MalformedURLException | RuntimeException bad) {
            if (ownedKey != null) Arrays.fill(ownedKey, '\0');
            throw new IllegalArgumentException("Invalid server");
        }
        this.key = ownedKey; this.opener = opener;
    }

    /** What the server offers. Tools with a description this app cannot use safely are left out and counted. */
    Listing list() throws IOException {
        limit(LIST_SECONDS);
        boolean legacy = false;
        Map<String, Object> page;
        try { page = result(send(NEW, "tools/list", new LinkedHashMap<String, Object>(), null, MAX_LIST)); }
        catch (Problem unknown) {
            if (unknown.why != Why.NOT_MCP) throw unknown;
            begin();
            legacy = true;
            page = result(send(version, "tools/list", new LinkedHashMap<String, Object>(), null, MAX_LIST));
        }
        List<McpTool> tools = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int left = 0;
        try {
            for (int pages = 1; ; pages++) {
                for (Object one : Json.list(page.get("tools"))) {
                    McpTool tool;
                    try { tool = McpTool.read(Json.object(one)); } catch (IllegalArgumentException unusable) { left++; continue; }
                    if (tools.size() >= MAX_TOOLS || !names.add(tool.name)) left++; else tools.add(tool);
                }
                String more = Json.text(page, "nextCursor");
                if (more == null || more.isEmpty()) break;
                if (pages >= MAX_PAGES || more.length() > 4_096) { left++; break; }
                Map<String, Object> next = new LinkedHashMap<>();
                next.put("cursor", more);
                page = result(send(legacy ? version : NEW, "tools/list", next, null, MAX_LIST));
            }
        } catch (IllegalArgumentException odd) { throw new Problem(Why.NOT_MCP, null); }
        finally { end(); }
        return new Listing(tools, left, legacy);
    }

    /** Asks for exactly this, once. After it was sent, a lost connection means nobody knows whether it happened. */
    Answer call(McpTool tool, Map<String, Object> arguments, boolean legacy) throws IOException {
        limit(CALL_SECONDS);
        if (legacy) begin();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", tool.name); params.put("arguments", arguments);
        try { return answer(result(send(legacy ? version : NEW, "tools/call", params, tool, MAX_ANSWER))); }
        catch (IllegalArgumentException odd) { throw new Problem(Why.NO_ANSWER, null); }
        finally { end(); }
    }

    static Answer answer(Map<String, Object> result) {
        if ("input_required".equals(result.get("resultType"))) return new Answer("This tool needs more input than this app can give. Nothing further was sent.", true);
        StringBuilder text = new StringBuilder();
        Object content = result.get("content");
        if (content instanceof List) for (Object one : Json.list(content)) {
            Map<String, Object> block = Json.object(one);
            String type = String.valueOf(block.get("type")), words = null;
            if (type.equals("text")) words = Json.text(block, "text");
            else if (type.equals("resource") && block.get("resource") instanceof Map) words = Json.text(Json.object(block.get("resource")), "text");
            else if (type.equals("resource_link")) words = "Link: " + block.get("name") + " " + block.get("uri");
            if (words == null) words = "(" + McpTool.line(type, 40) + ", not shown)";
            if (text.length() > 0) text.append("\n\n");
            text.append(words);
        }
        if (text.length() == 0 && result.get("structuredContent") != null) text.append(Json.write(result.get("structuredContent")));
        String clean = McpTool.clean(text.toString(), MAX_TEXT);
        if (clean.length() >= MAX_TEXT) clean += "\n(The rest was too long and was left out.)";
        return new Answer(clean.isEmpty() ? "(The tool finished without saying anything.)" : clean, Boolean.TRUE.equals(result.get("isError")));
    }

    /** The handshake servers used before the 2026-07-28 protocol. */
    private void begin() throws IOException {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", OLD); params.put("capabilities", new LinkedHashMap<String, Object>()); params.put("clientInfo", who());
        Reply reply = send(null, "initialize", params, null, MAX_ANSWER);
        version = Json.text(result(reply), "protocolVersion");
        if (!OLD_ONES.contains(version)) throw new Problem(Why.NOT_MCP, null);
        if (reply.session != null && !reply.session.matches("[!-~]{1,1024}")) throw new Problem(Why.NOT_MCP, null);
        session = reply.session;
        send(version, "notifications/initialized", null, null, MAX_ANSWER);
    }

    /** Polite, and never a reason to fail. */
    private void end() {
        if (session == null || stopped) return;
        HttpsURLConnection c = null;
        try {
            c = open("DELETE", version);
            c.setReadTimeout(3_000); c.setConnectTimeout(3_000);
            c.getResponseCode();
        } catch (IOException | RuntimeException ignored) { }
        finally { session = null; if (c != null) c.disconnect(); }
    }

    private static Map<String, Object> who() {
        Map<String, Object> client = new LinkedHashMap<>();
        client.put("name", "GoreeCloud AI"); client.put("version", "development");
        return client;
    }

    private void limit(long seconds) { deadline = System.nanoTime() + seconds * 1_000_000_000L; }
    private void check() throws Problem {
        if (stopped) throw new Problem(Why.STOPPED, null);
        if (System.nanoTime() > deadline) throw new Problem(Why.NO_ANSWER, null);
    }

    private HttpsURLConnection open(String method, String protocol) throws IOException {
        HttpsURLConnection c = opener.open(endpoint);
        active.set(c);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(60_000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json, text/event-stream");
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Connection", "close");
        if (protocol != null) c.setRequestProperty("MCP-Protocol-Version", protocol);
        if (session != null) c.setRequestProperty("Mcp-Session-Id", session);
        if (key != null) c.setRequestProperty("Authorization", "Bearer " + new String(key));
        return c;
    }

    /** One message and its answer. [tool] is the one being asked for, whose rules may add headers. */
    private Reply send(String protocol, String method, Map<String, Object> params, McpTool tool, int most) throws IOException {
        check();
        boolean modern = NEW.equals(protocol), notice = params == null;
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        if (!notice) message.put("id", ++id);
        message.put("method", method);
        if (!notice) {
            if (modern) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("io.modelcontextprotocol/protocolVersion", NEW);
                meta.put("io.modelcontextprotocol/clientInfo", who());
                meta.put("io.modelcontextprotocol/clientCapabilities", new LinkedHashMap<String, Object>());
                params.put("_meta", meta);
            }
            message.put("params", params);
        }
        byte[] body = Json.write(message).getBytes(StandardCharsets.UTF_8);
        boolean sent = false;
        HttpsURLConnection c = null;
        try {
            c = open("POST", protocol);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            if (modern) {
                c.setRequestProperty("Mcp-Method", method);
                if (tool != null) {
                    c.setRequestProperty("Mcp-Name", McpTool.headerValue(tool.name));
                    for (Map.Entry<String, String> one : tool.headersFor(Json.object(params.get("arguments"))).entrySet()) c.setRequestProperty(one.getKey(), one.getValue());
                }
            }
            c.setFixedLengthStreamingMode(body.length);
            check();
            try (OutputStream out = c.getOutputStream()) { check(); sent = true; out.write(body); }
            Reply reply = new Reply();
            reply.status = c.getResponseCode();
            reply.session = c.getHeaderField("Mcp-Session-Id");
            if (reply.status == 401 || reply.status == 403) throw new Problem(Why.KEY, null);
            if (reply.status >= 500 || reply.status == 429) throw new Problem(tool == null ? Why.UNREACHABLE : Why.NO_ANSWER, null);
            if (reply.status >= 300 && reply.status < 400) throw new Problem(Why.NOT_MCP, null);
            if (notice) return reply;
            String type = c.getHeaderField("Content-Type"), encoding = c.getHeaderField("Content-Encoding");
            type = type == null ? "" : type.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
            boolean readable = encoding == null || "identity".equalsIgnoreCase(encoding.trim());
            InputStream in = reply.status < 400 ? c.getInputStream() : c.getErrorStream();
            if (in == null || !readable || !(type.equals("application/json") || type.equals("text/event-stream"))) throw new Problem(Why.NOT_MCP, null);
            try (InputStream from = in) { reply.message = type.equals("application/json") ? whole(from, most) : event(from, most); }
            return reply;
        } catch (Problem known) {
            if (known.why == Why.NOT_MCP && tool != null) throw new Problem(Why.NO_ANSWER, null);
            throw known;
        } catch (IOException | RuntimeException lost) {
            if (stopped) throw new Problem(Why.STOPPED, null);
            // Before anything was sent the server is simply out of reach. Afterwards nobody can tell.
            throw new Problem(sent && tool != null ? Why.NO_ANSWER : Why.UNREACHABLE, null);
        } finally {
            Arrays.fill(body, (byte) 0);
            active.set(null);
            if (c != null) c.disconnect();
        }
    }

    private static String decode(byte[] bytes) throws IOException { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }

    private Map<String, Object> whole(InputStream in, int most) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8_192];
        for (int n; (n = in.read(buffer)) >= 0; ) {
            check();
            if (bytes.size() + n > most) throw new Problem(Why.NOT_MCP, null);
            bytes.write(buffer, 0, n);
        }
        Map<String, Object> message;
        try { message = Json.object(decode(bytes.toByteArray())); } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException odd) { throw new Problem(Why.NOT_MCP, null); }
        // An error about the request itself may come without its number.
        Object number = message.get("id");
        if (!isMine(number) && !(number == null && message.get("error") != null)) throw new Problem(Why.NOT_MCP, null);
        return message;
    }

    private boolean isMine(Object number) { return number instanceof Json.Num && number.toString().equals(Integer.toString(id)); }

    /** Reads events until the answer to this message. Progress and other notices are passed over. */
    private Map<String, Object> event(InputStream in, int most) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        StringBuilder data = new StringBuilder();
        byte[] buffer = new byte[8_192];
        int total = 0;
        boolean cr = false;
        for (int n; (n = in.read(buffer)) >= 0; ) {
            check();
            if ((total += n) > most) throw new Problem(Why.NOT_MCP, null);
            for (int i = 0; i < n; i++) {
                byte b = buffer[i];
                if (b == '\n' && cr) { cr = false; continue; }
                cr = b == '\r';
                if (b != '\n' && b != '\r') { line.write(b); continue; }
                String text = decode(line.toByteArray());
                line.reset();
                if (text.startsWith("data:")) { if (data.length() > 0) data.append('\n'); data.append(text, text.startsWith("data: ") ? 6 : 5, text.length()); }
                if (!text.isEmpty() || data.length() == 0) continue;
                Map<String, Object> message;
                try { message = Json.object(data.toString()); } catch (IllegalArgumentException odd) { throw new Problem(Why.NOT_MCP, null); }
                data.setLength(0);
                if (!message.containsKey("method") && isMine(message.get("id"))) return message;
            }
        }
        throw new Problem(Why.NOT_MCP, null);
    }

    /** The result, or why there is none. An error code from before the new protocol means the server does not know it. */
    private Map<String, Object> result(Reply reply) throws Problem {
        Map<String, Object> message = reply.message;
        if (message.get("error") instanceof Map) {
            Map<String, Object> error = Json.object(message.get("error"));
            Object code = error.get("code");
            String number = code == null ? "" : code.toString(), said = Json.text(error, "message");
            // Only the first message may look for another protocol; a tool call never does.
            if (id == 1 && version == null && (reply.status == 400 || reply.status == 404 || number.equals("-32600") || number.equals("-32000") || number.equals("-32601")) && !number.equals("-32020")) throw new Problem(Why.NOT_MCP, said);
            throw new Problem(Why.SAID_NO, said);
        }
        if (reply.status != 200 || !(message.get("result") instanceof Map)) throw new Problem(Why.NOT_MCP, null);
        return Json.object(message.get("result"));
    }

    /** From another thread. */
    void stop() {
        stopped = true;
        HttpsURLConnection c = active.getAndSet(null);
        if (c != null) c.disconnect();
    }

    @Override public void close() { if (key != null) { Arrays.fill(key, '\0'); key = null; } }
}
