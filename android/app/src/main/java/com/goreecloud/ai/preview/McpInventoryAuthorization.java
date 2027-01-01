package com.goreecloud.ai.preview;

import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;

/** One reviewed inventory request to one exact saved definition. Not OAuth token issuance or a tool grant. */
final class McpInventoryAuthorization implements AutoCloseable {
    static final int MAX_TOKEN = 8192;
    private final long scope, revision, definition;
    private final String endpoint;
    private char[] token;
    private boolean consumed;

    /** Owns the optional token array even if admission fails. Null means explicitly anonymous. */
    McpInventoryAuthorization(long scope, long revision, long definition, String endpoint, char[] owned) {
        try {
            if (scope < 0 || revision < 0 || definition < 1) throw denied();
            this.endpoint = McpDefinitionStore.endpoint(endpoint);
            if (owned != null) validate(owned);
            this.scope = scope;
            this.revision = revision;
            this.definition = definition;
            this.token = owned;
        } catch (RuntimeException rejected) {
            if (owned != null) Arrays.fill(owned, '\0');
            throw denied();
        }
    }

    private static IllegalArgumentException denied() {
        return new IllegalArgumentException("MCP request or bearer token not admitted");
    }

    // RFC 6750 b64token shape, not a proof of issuance, audience, expiry or validity.
    static void validate(char[] value) {
        if (value.length < 1 || value.length > MAX_TOKEN) throw denied();
        boolean padding = false, content = false;
        for (char c : value) {
            if (c == '=') {
                if (!content) throw denied();
                padding = true;
            } else {
                if (padding || !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '-' || c == '.'
                        || c == '_' || c == '~' || c == '+' || c == '/')) throw denied();
                content = true;
            }
        }
        // Refuse the known OpenRouter key prefix: no provider-token pass-through.
        String prefix = "sk-or-v1-";
        if (value.length >= prefix.length()) {
            boolean matches = true;
            for (int i=0;i<prefix.length();i++) matches &= value[i] == prefix.charAt(i);
            if (matches) throw denied();
        }
    }

    synchronized void apply(HttpsURLConnection connection, long actualScope, long actualRevision, long actualDefinition) {
        if (consumed) throw denied();
        try {
            if (connection == null || actualScope != scope || actualRevision != revision
                    || actualDefinition != definition || !endpoint.equals(connection.getURL().toExternalForm())
                    || connection.getInstanceFollowRedirects()
                    || !"POST".equals(connection.getRequestMethod())) throw denied();
            // Platform header APIs require a managed String. Clearing owned arrays is not memory erasure.
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + new String(token));
        } finally { close(); }
    }

    @Override public synchronized void close() {
        consumed = true;
        if (token != null) {
            Arrays.fill(token, '\0');
            token = null;
        }
    }
}
