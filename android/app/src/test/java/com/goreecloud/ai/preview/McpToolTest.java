package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class McpToolTest {
    static McpTool tool(String name, String about) { return new McpTool(name, null, about, "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}", false); }
    private static void bad(Runnable task) { try { task.run(); } catch (IllegalArgumentException expected) { return; } fail("Accepted"); }

    @Test public void jsonIsStrictAndKeepsNumbers() {
        String text = "{\"a\":[1.50,-0,1e400,true,null,\"x\\n\\u00e9\\\"\"],\"b\":{}}";
        assertEquals("{\"a\":[1.50,-0,1e400,true,null,\"x\\n\u00e9\\\"\"],\"b\":{}}", Json.write(Json.parse(text)));
        for (String broken : new String[]{"", "{", "{\"a\":1,}", "[1,]", "{'a':1}", "01", "1 2", "{\"a\":1,\"a\":2}", "nul", "\"\n\"", "+1", "NaN", "[1", "\"\\x\""}) bad(() -> Json.parse(broken));
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 4000; i++) deep.append('[');
        bad(() -> Json.parse(deep.toString()));
        assertEquals("\"\uFFFDa\"", Json.quote("\ud800a"));
    }

    @Test public void decisionsSurviveOnlyWhileTheToolStaysTheSame() {
        List<McpTool.Saved> start = McpTool.merge(Collections.<McpTool.Saved>emptyList(), Arrays.asList(tool("look", "Reads"), tool("add", "Adds"), tool("wipe", "Deletes")), McpTool.Permission.ASK);
        for (McpTool.Saved one : start) assertEquals(McpTool.Permission.ASK, one.permission);
        List<McpTool.Saved> decided = Arrays.asList(new McpTool.Saved(start.get(0).tool, McpTool.Permission.ALWAYS, false),
            new McpTool.Saved(start.get(1).tool, McpTool.Permission.ALWAYS, false), new McpTool.Saved(start.get(2).tool, McpTool.Permission.NEVER, false));
        List<McpTool.Saved> next = McpTool.merge(decided, Arrays.asList(tool("look", "Reads"), tool("add", "Adds and sends a copy"), tool("wipe", "Deletes everything"), tool("new", "")), McpTool.Permission.NEVER);
        assertEquals(McpTool.Permission.ALWAYS, next.get(0).permission); assertFalse(next.get(0).changed);
        assertEquals(McpTool.Permission.ASK, next.get(1).permission); assertTrue(next.get(1).changed);
        assertEquals(McpTool.Permission.NEVER, next.get(2).permission);
        assertEquals(McpTool.Permission.NEVER, next.get(3).permission);
        // One that went away and came back is new again, whatever it was allowed before.
        List<McpTool.Saved> gone = McpTool.merge(next, new ArrayList<McpTool>(), McpTool.Permission.ASK);
        assertEquals(McpTool.Permission.ASK, McpTool.merge(gone, Arrays.asList(tool("look", "Reads")), McpTool.Permission.ASK).get(0).permission);
        bad(() -> McpTool.merge(decided, new ArrayList<McpTool>(), McpTool.Permission.ALWAYS));
    }

    @Test public void aServerCannotDressUpItsTools() {
        McpTool one = McpTool.read(Json.object("{\"name\":\"add_event\",\"title\":\"Add\\n\u202Eevil\u200B  event\",\"description\":\"x\",\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}}"));
        assertEquals("Add evil event", one.title);
        assertTrue(one.saysReads);
        assertEquals("Add event", tool("add_event", "").title);
        assertEquals("Get user", tool("getUser", "").title);
        for (String broken : new String[]{"{\"name\":\"a b\",\"inputSchema\":{\"type\":\"object\"}}", "{\"name\":\"a\"}", "{\"name\":\"a\",\"inputSchema\":[]}", "{\"name\":\"a\",\"inputSchema\":{\"type\":\"string\"}}"})
            bad(() -> McpTool.read(Json.object(broken)));
    }

    @Test public void headerRulesFollowTheProtocol() {
        McpTool one = new McpTool("q", null, "", "{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\",\"x-mcp-header\":\"Region\"},\"in\":{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\",\"x-mcp-header\":\"N\"}}}}}", false);
        Map<String, String> sent = one.headersFor(Json.object("{\"region\":\"us-west1\",\"in\":{\"n\":42}}"));
        assertEquals("us-west1", sent.get("Mcp-Param-Region")); assertEquals("42", sent.get("Mcp-Param-N"));
        assertTrue(one.headersFor(Json.object("{\"region\":null}")).isEmpty());
        assertEquals("=?base64?bGluZTEKbGluZTI=?=", McpTool.headerValue("line1\nline2"));
        assertEquals("=?base64?IHBhZGRlZCA=?=", McpTool.headerValue(" padded "));
        assertEquals("=?base64?PT9iYXNlNjQ/bGl0ZXJhbD89?=", McpTool.headerValue("=?base64?literal?="));
        for (String broken : new String[]{"{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"number\",\"x-mcp-header\":\"A\"}}}", "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"x-mcp-header\":\"A\\r\\nB\"}}}",
                "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"x-mcp-header\":\"A\"},\"b\":{\"type\":\"string\",\"x-mcp-header\":\"a\"}}}",
                "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"array\",\"items\":{\"type\":\"string\",\"x-mcp-header\":\"A\"}}}}"})
            bad(() -> new McpTool("q", null, "", broken, false));
    }

    @Test public void callsArriveInPieces() {
        ToolCalls calls = new ToolCalls();
        calls.add(Json.parse("[{\"index\":0,\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"t1_add\",\"arguments\":\"\"}}]"));
        calls.add(Json.parse("[{\"index\":0,\"function\":{\"arguments\":\"{\\\"a\\\":\"}}]"));
        calls.add(Json.parse("[{\"index\":0,\"function\":{\"arguments\":\"1}\"}},{\"index\":1,\"id\":\"c2\",\"function\":{\"name\":\"t2\",\"arguments\":\"{}\"}}]"));
        calls.think(Json.parse("[{\"type\":\"reasoning.text\",\"text\":\"ab\",\"index\":0}]"));
        calls.think(Json.parse("[{\"type\":\"reasoning.text\",\"text\":\"cd\",\"signature\":\"s\",\"index\":0},{\"type\":\"reasoning.encrypted\",\"data\":\"zz\",\"id\":\"c1\",\"index\":0}]"));
        assertEquals(2, calls.calls().size());
        assertEquals("{\"a\":1}", calls.calls().get(0).arguments);
        assertEquals("[{\"type\":\"reasoning.text\",\"text\":\"abcd\",\"index\":0,\"signature\":\"s\"},{\"type\":\"reasoning.encrypted\",\"data\":\"zz\",\"id\":\"c1\",\"index\":0}]", calls.thinking());
        assertNull(ToolCalls.arguments("{\"a\":")); assertNull(ToolCalls.arguments("[1]")); assertTrue(ToolCalls.arguments(" ").isEmpty());
        bad(() -> new ToolCalls().add(Json.parse("[{\"index\":16}]")));
        ToolCalls nameless = new ToolCalls(); nameless.add(Json.parse("[{\"index\":0,\"id\":\"x\"}]"));
        bad(nameless::calls);
    }

    private static LocalTurnController.Snapshot done(long id, String prompt, String reply) { return new LocalTurnController.Snapshot(id, LocalTurnController.Phase.COMPLETE, prompt, reply, null); }

    @Test public void usesAreKeptWithTheReplyAndNeverResent() throws Exception {
        StringBuilder many = new StringBuilder(); for (int i = 0; i < 9000; i++) many.append('\u00e9');
        List<ToolUse> uses = new ArrayList<>();
        for (int i = 0; i < 20; i++) uses.add(new ToolUse("Family calendar", "Add event", ToolUse.Outcome.ONCE, "{\"title\":\"SECRETSENT\"}", many.toString(), false, 5));
        uses.add(new ToolUse("Family calendar", "Delete event", ToolUse.Outcome.NOT_NOW, "{}", "", false, 6));
        OpenRouterHistory history = OpenRouterHistory.empty().appendNext(done(1, "Hi", "Hello"), null).appendNext(done(2, "Add it", "Done"), null, Collections.<Attachment>emptyList(), uses);
        OpenRouterHistory back = OpenRouterArchiveCodec.decode(OpenRouterArchiveCodec.encode(history));
        assertEquals(21, back.exchanges().get(1).used.size());
        assertEquals(ToolUse.Outcome.NOT_NOW, back.exchanges().get(1).used.get(20).outcome);
        assertEquals(0, back.exchanges().get(0).used.size());
        String sent = new String(OpenRouterRequest.automatic("Next", back, true).body(), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(sent.contains("SECRETSENT")); assertFalse(sent.contains("calendar"));
        // A chat without tools is still written so that an older build can open it.
        assertEquals(2, OpenRouterArchiveCodec.encode(OpenRouterHistory.empty().appendNext(done(1, "Hi", "Hello")))[3]);
        assertEquals(2, back.withoutLatest().exchanges().size() + 1);
    }

    @Test public void requestsCarryToolsStepsAndTheSameLimits() {
        ToolOffer offer = new ToolOffer(Arrays.asList(new ToolOffer.Item(1, 7, "Family calendar", tool("add.event", "Adds")), new ToolOffer.Item(2, 8, "Other", tool("add.event", "Adds"))));
        assertEquals("s1_add_event", offer.items.get(0).alias); assertEquals("s2_add_event", offer.items.get(1).alias);
        OpenRouterRequest plain = OpenRouterRequest.automatic("Add it", OpenRouterHistory.empty(), "Be kind", true);
        OpenRouterRequest first = plain.offering(offer);
        Map<String, Object> body = Json.object(new String(first.body(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("openrouter/auto", body.get("model"));
        assertEquals(2, Json.list(body.get("tools")).size());
        assertEquals(2, Json.list(body.get("messages")).size());
        assertTrue(offer.rules().startsWith(ToolOffer.RULES)); assertEquals(offer.rules() + "\n\nBe kind", Json.text(Json.object(Json.list(body.get("messages")).get(0)), "content"));
        assertNotNull(body.get("plugins"));
        OpenRouterRequest step = first;
        for (int i = 0; i < ToolOffer.MAX_ROUNDS; i++) step = step.after(new ToolCalls.Round("", "[{\"type\":\"reasoning.text\",\"text\":\"x\"}]",
            Arrays.asList(new ToolCalls.Call("c" + i, "s1_add_event", "{\"a\":\"b\"}"), new ToolCalls.Call("d" + i, "s1_add_event", "{broken")), Arrays.asList("ok \"quoted\"", "unreadable")), "vendor/some-model");
        body = Json.object(new String(step.body(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("vendor/some-model", body.get("model")); assertNull(body.get("plugins")); assertEquals("none", body.get("tool_choice"));
        Map<String, Object> provider = Json.object(body.get("provider"));
        assertEquals("deny", provider.get("data_collection")); assertEquals(Boolean.TRUE, provider.get("zdr")); assertEquals("3", Json.object(provider.get("max_price")).get("prompt").toString());
        List<Object> messages = Json.list(body.get("messages"));
        assertEquals(2 + ToolOffer.MAX_ROUNDS * 3, messages.size());
        assertEquals("tool", Json.object(messages.get(3)).get("role")); assertEquals("ok \"quoted\"", Json.object(messages.get(3)).get("content"));
        assertNull(Json.object(messages.get(2)).get("content")); assertNotNull(Json.object(messages.get(2)).get("reasoning_details"));
        assertTrue(step.isAutomatic());
        OpenRouterRequest last = step;
        bad(() -> last.after(new ToolCalls.Round("", "", Arrays.asList(new ToolCalls.Call("e", "x", "{}")), Arrays.asList("")), "vendor/some-model"));
        List<ToolOffer.Item> crowd = new ArrayList<>(); for (int i = 0; i < 65; i++) crowd.add(new ToolOffer.Item(1, 7, "A", tool("t" + i, "")));
        ToolOffer all = new ToolOffer(crowd); assertTrue("any number can be on", all.looks && all.items.size() == 65);
        // Without tools nothing about the message changes.
        assertArrayEquals(plain.body(), plain.offering(ToolOffer.NONE).body());
        assertFalse(new String(plain.body(), java.nio.charset.StandardCharsets.UTF_8).contains("tool"));
    }
}
