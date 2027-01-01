package com.goreecloud.ai.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/** Explicit user-selected endpoint and one-use credential only. No tool execution or model context. */
final class McpInventoryCall implements AutoCloseable {
    private final URI endpoint;
    private final AtomicBoolean started = new AtomicBoolean(), stopped = new AtomicBoolean();
    private final AtomicReference<HttpsURLConnection> active = new AtomicReference<>();
    private final long scope, revision, definition;
    private final McpInventoryAuthorization authorization;
    McpInventoryCall(String endpoint, long scope, long revision, long definition,
            McpInventoryAuthorization authorization) {
        this.endpoint = URI.create(McpDefinitionStore.endpoint(endpoint));
        this.scope = scope;
        this.revision = revision;
        this.definition = definition;
        this.authorization = java.util.Objects.requireNonNull(authorization);
    }
    McpToolInventory fetch() throws IOException {
        if (!started.compareAndSet(false, true)) throw new IOException("Request already used");
        try {
            check();
            HttpsURLConnection c = (HttpsURLConnection) endpoint.toURL().openConnection(Proxy.NO_PROXY);
            active.set(c);
            check();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json, text/event-stream");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("MCP-Protocol-Version", McpToolInventory.VERSION);
            c.setRequestProperty("Mcp-Method", McpToolInventory.METHOD);
            c.setRequestProperty("Connection", "close");
            check();
            authorization.apply(c, scope, revision, definition);
            byte[] body = McpToolInventory.REQUEST.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(body.length);
            check();
            try (OutputStream out = c.getOutputStream()) { check(); out.write(body); }
            check();
            if (c.getResponseCode() != 200) throw new IOException("MCP request rejected");
            String type = c.getHeaderField("Content-Type");
            String encoding = c.getHeaderField("Content-Encoding");
            if (type == null || !"application/json".equalsIgnoreCase(type.split(";",2)[0].trim())
                    || (encoding != null && !"identity".equalsIgnoreCase(encoding.trim())))
                throw new IOException("This candidate supports JSON inventory responses only");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            long deadline = System.nanoTime() + 20000000000L;
            try (InputStream in = c.getInputStream()) {
                byte[] buffer = new byte[8192];
                while (true) {
                    check();
                    if (System.nanoTime() > deadline) throw new IOException("MCP request timed out");
                    int n = in.read(buffer);
                    if (n < 0) break;
                    if (n == 0 || n > McpToolInventory.MAX_BYTES - bytes.size()) throw new IOException("MCP response limit");
                    bytes.write(buffer, 0, n);
                }
            }
            check();
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            return McpToolInventory.parse(text);
        } finally { close(); }
    }
    private void check() throws IOException { if (stopped.get()) throw new IOException("MCP request stopped"); }
    void cancel() { stopped.set(true); authorization.close(); }
    @Override public void close() {
        cancel();
        HttpsURLConnection c = active.getAndSet(null);
        if (c != null) c.disconnect();
    }
}
