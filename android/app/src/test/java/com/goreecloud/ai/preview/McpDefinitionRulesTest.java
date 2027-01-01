package com.goreecloud.ai.preview;
import org.junit.Test;
import static org.junit.Assert.*;

public final class McpDefinitionRulesTest {
    @Test public void acceptsBoundedMetadata() {
        assertEquals("Example MCP", McpDefinitionStore.label("Example MCP"));
        assertEquals("https://example.invalid/mcp", McpDefinitionStore.endpoint("https://example.invalid/mcp"));
        assertEquals("search", McpDefinitionStore.purpose("search"));
    }
    @Test public void rejectsAmbiguousAndCredentialBearingUrls() {
        for (String url : new String[]{"http://example.invalid", "https://user:pass@example.invalid/mcp",
                "https://example.invalid/mcp?token=secret", "https://example.invalid/#fragment",
                "https://example.invalid:8443/mcp", "https://example.invalid/%2f", "https://example.invalid/a b",
                "https://example.invalid/a\\b", "https:///mcp", "https://example.invalid:443/mcp?","https://[::1]/mcp"}) {
            assertThrows(IllegalArgumentException.class, () -> McpDefinitionStore.endpoint(url));
        }
        assertThrows(IllegalArgumentException.class, () -> McpDefinitionStore.label(" name"));
        assertThrows(IllegalArgumentException.class, () -> McpDefinitionStore.purpose("execute"));
    }
}
