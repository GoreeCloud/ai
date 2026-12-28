package com.goreecloud.ai.preview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/** Explicit one-use GET; never reads project data, prompts, or stored keys. */
final class OpenRouterCatalogCall implements AutoCloseable {
    static final URI ENDPOINT = URI.create("https://openrouter.ai/api/v1/models?limit=1000&output_modalities=text&input_modalities=text&zdr=true"),
        /** Also models whose providers keep data, for a person who allowed that for every model. */
        EVERY = URI.create("https://openrouter.ai/api/v1/models?limit=1000&output_modalities=text&input_modalities=text");
    private final URI from;
    private final OpenRouterTurnCall.CredentialLease lease;
    private final AtomicBoolean started = new AtomicBoolean(), stopped = new AtomicBoolean();
    private final AtomicReference<HttpsURLConnection> active = new AtomicReference<>();
    OpenRouterCatalogCall(OpenRouterTurnCall.CredentialLease lease, boolean every) { this.lease = lease; from = every ? EVERY : ENDPOINT; }

    List<OpenRouterCatalog.Model> fetch() throws IOException {
        if (!started.compareAndSet(false,true)) throw new IOException("Catalog call already used");
        char[] secret = null;
        try {
            check();
            secret = lease.acquire();
            String authorization = OpenRouterTurnCall.authorization(secret);
            Arrays.fill(secret, '\0'); secret = null;
            check();
            HttpsURLConnection c = (HttpsURLConnection) from.toURL().openConnection(Proxy.NO_PROXY);
            active.set(c);
            check();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setRequestMethod("GET");
            c.setRequestProperty("Authorization", authorization);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Connection", "close");
            long deadline = System.nanoTime() + 30_000_000_000L;
            if (c.getResponseCode() != 200) throw new IOException("Catalog unavailable");
            String type = c.getHeaderField("Content-Type");
            String encoding = c.getHeaderField("Content-Encoding");
            if (type == null || !type.split(";",2)[0].trim().equalsIgnoreCase("application/json")
                    || (encoding != null && !"identity".equalsIgnoreCase(encoding.trim()))) throw new IOException("Invalid catalog type");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buffer = new byte[8192];
                while (true) {
                    check();
                    if (System.nanoTime() > deadline) throw new IOException("Catalog timed out");
                    int n = in.read(buffer);
                    if (n < 0) break;
                    if (n == 0 || n > OpenRouterCatalog.MAX_BYTES - bytes.size()) throw new IOException("Catalog limit");
                    bytes.write(buffer,0,n);
                }
            }
            check();
            return OpenRouterCatalog.parse(new InputStreamReader(new ByteArrayInputStream(bytes.toByteArray()), StandardCharsets.UTF_8.newDecoder()));
        } finally {
            if (secret != null) Arrays.fill(secret,'\0');
            close();
        }
    }
    private void check() throws IOException { if (stopped.get()) throw new IOException("Catalog stopped"); }
    void cancel() {
        stopped.set(true);
    }
    @Override public void close() {
        cancel();
        HttpsURLConnection c = active.getAndSet(null);
        if (c != null) c.disconnect();
    }
}
