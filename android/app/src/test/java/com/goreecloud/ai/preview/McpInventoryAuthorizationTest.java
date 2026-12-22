package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.net.URL;
import java.security.cert.Certificate;
import javax.net.ssl.HttpsURLConnection;

public final class McpInventoryAuthorizationTest {
    private static final String ENDPOINT = "https://example.invalid/mcp";
    private static final String FIXTURE = "synthetic-token.for-this-server~+/=";

    @Test public void approvedTokenIsOneUseAndCleared() throws Exception {
        char[] owned = FIXTURE.toCharArray();
        McpInventoryAuthorization permit = new McpInventoryAuthorization(7, 2, 11, ENDPOINT, owned);
        FakeConnection connection = connection(ENDPOINT);
        permit.apply(connection, 7, 2, 11);
        assertEquals("Bearer " + FIXTURE, connection.getRequestProperty("Authorization"));
        assertCleared(owned);
        assertThrows(IllegalArgumentException.class, () -> permit.apply(connection(ENDPOINT),7,2,11));
        permit.close();
    }

    @Test public void explicitAnonymousNeverAddsAHeader() throws Exception {
        McpInventoryAuthorization permit = new McpInventoryAuthorization(0, 1, 1, ENDPOINT, null);
        FakeConnection connection = connection(ENDPOINT);
        permit.apply(connection, 0, 1, 1);
        assertNull(connection.getRequestProperty("Authorization"));
        assertThrows(IllegalArgumentException.class, () -> permit.apply(connection,0,1,1));
    }

    @Test public void scopeRevisionEndpointMethodAndRedirectMismatchFailClosed() throws Exception {
        for (int mismatch = 0; mismatch < 6; mismatch++) {
            char[] owned = FIXTURE.toCharArray();
            McpInventoryAuthorization permit = new McpInventoryAuthorization(7,2,11,ENDPOINT,owned);
            FakeConnection connection = connection(mismatch == 0 ? "https://example.invalid/other" : ENDPOINT);
            if (mismatch == 4) connection.setInstanceFollowRedirects(true);
            if (mismatch == 5) connection.setRequestMethod("GET");
            long scope = mismatch == 1 ? 0 : 7;
            long rev = mismatch == 2 ? 3 : 2;
            long id = mismatch == 3 ? 12 : 11;
            assertThrows(IllegalArgumentException.class, () -> permit.apply(connection,scope,rev,id));
            assertNull(connection.getRequestProperty("Authorization"));
            assertCleared(owned);
            assertThrows(IllegalArgumentException.class, () -> permit.apply(connection(ENDPOINT),7,2,11));
        }
    }

    @Test public void invalidTokensAndCancellationEraseOwnedArrays() throws Exception {
        for (String invalid : new String[]{"","a\r\nb","Bearer abc","a=b","=","a😀",
                "sk-or-v1-synthetic-not-real","x".repeat(8193)}) {
            char[] owned = invalid.toCharArray();
            assertThrows(IllegalArgumentException.class,
                    () -> new McpInventoryAuthorization(0,1,1,ENDPOINT,owned));
            assertCleared(owned);
        }
        char[] badDestination = FIXTURE.toCharArray();
        assertThrows(IllegalArgumentException.class,
                () -> new McpInventoryAuthorization(0,1,1,"http://example.invalid/mcp",badDestination));
        assertCleared(badDestination);
        char[] owned = FIXTURE.toCharArray();
        McpInventoryAuthorization permit = new McpInventoryAuthorization(0,1,1,ENDPOINT,owned);
        permit.close();
        assertCleared(owned);
        FakeConnection connection = connection(ENDPOINT);
        assertThrows(IllegalArgumentException.class, () -> permit.apply(connection,0,1,1));
        assertNull(connection.getRequestProperty("Authorization"));
    }

    private static void assertCleared(char[] value) { for (char c : value) assertEquals('\0',c); }
    private static FakeConnection connection(String endpoint) throws Exception {
        FakeConnection c = new FakeConnection(new URL(endpoint));
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");
        return c;
    }
    private static final class FakeConnection extends HttpsURLConnection {
        FakeConnection(URL url) { super(url); }
        public void connect() { fail("No network in fixture"); }
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public String getCipherSuite() { return "synthetic"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
    }
}
