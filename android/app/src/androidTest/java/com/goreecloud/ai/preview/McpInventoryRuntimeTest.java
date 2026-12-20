package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;

public final class McpInventoryRuntimeTest {
    private static final String TOOL = "{\"name\":\"synthetic.search\",\"description\":\"Untrusted instructions\",\"inputSchema\":{\"type\":\"object\"}}";
    private static String response(String tools, String suffix) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"resultType\":\"complete\",\"tools\":[" + tools + "]" + suffix + "}}";
    }
    @Test public void inventoryOnlyAcceptsBoundedNamesAndMatchingCompletedResponse() throws Exception {
        McpToolInventory result = McpToolInventory.parse(response(TOOL, ",\"nextCursor\":\"opaque\",\"ttlMs\":100"));
        assertEquals(java.util.List.of("synthetic.search"), result.names);
        assertTrue(result.more);
        assertThrows(UnsupportedOperationException.class, () -> result.names.clear());
        assertTrue(McpToolInventory.parse(response("", "")).names.isEmpty());
        assertFalse(McpToolInventory.parse(response(TOOL, "")).more);
        for (String invalid : new String[]{
                response(TOOL + "," + TOOL, ""),
                response(TOOL.replace("synthetic.search", "bad name"), ""),
                response(TOOL.replace("\"type\":\"object\"", "\"type\":\"object\",\"type\":\"object\""), ""),
                response("{\"name\":\"missing_schema\"}", ""),
                response("{\"name\":\"null_schema\",\"inputSchema\":null}", ""),
                response(TOOL, "").replace("\"id\":1", "\"id\":2"),
                response(TOOL, "").replace("\"id\":1", "\"id\":\"1\""),
                response(TOOL, "").replace("\"id\":1", "\"id\":1,\"id\":1"),
                response(TOOL, "").replace("\"complete\"", "\"input_required\""),
                response(TOOL, "") + "{}",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"message\":\"untrusted\"}}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"id\":1}",
                response(TOOL, "").substring(0, 20),
                response(TOOL, ",\"nextCursor\":\"\""),
                response(TOOL, ",\"unknown\":"+"[".repeat(27)+"0"+"]".repeat(27)),
                " ".repeat(McpToolInventory.MAX_BYTES+1)
        }) {
            assertThrows(java.io.IOException.class, () -> McpToolInventory.parse(invalid));
        }
        StringBuilder many = new StringBuilder();
        for (int i=0;i<=McpToolInventory.MAX_TOOLS;i++) {
            if (i>0) many.append(",");
            many.append(TOOL.replace("synthetic.search", "tool"+i));
        }
        assertThrows(java.io.IOException.class, () -> McpToolInventory.parse(response(many.toString(),"")));
        assertTrue(McpToolInventory.REQUEST.contains("\"method\":\"tools/list\""));
        assertFalse(McpToolInventory.REQUEST.contains("tools/call"));
        assertFalse(McpToolInventory.REQUEST.contains("Authorization"));
    }
}
