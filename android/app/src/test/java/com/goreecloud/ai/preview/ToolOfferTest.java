package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Any number of tools can be on. With few the model gets all of them; with many it looks for the right one. */
public class ToolOfferTest {
    private static McpTool tool(String name, String about) { return new McpTool(name, null, about, "{\"type\":\"object\",\"properties\":{\"owner\":{\"type\":\"string\"}},\"required\":[\"owner\"]}", true); }
    private static List<ToolOffer.Item> many(int count) {
        List<ToolOffer.Item> all = new ArrayList<>();
        for (int i = 0; i < count; i++) all.add(new ToolOffer.Item(1, 1, "Example", tool("thing_" + i, "Does thing number " + i)));
        all.add(new ToolOffer.Item(2, 2, "GitHub Personal", tool("list_issues", "List the issues of a repository")));
        all.add(new ToolOffer.Item(2, 2, "GitHub Personal", tool("create_issue", "Open a new issue")));
        all.add(new ToolOffer.Item(3, 3, "GitHub Work", tool("list_issues", "List the issues of a repository")));
        return all;
    }

    @Test public void fewToolsGoAlongThemselves() {
        ToolOffer few = new ToolOffer(many(3));
        assertFalse(few.looks); assertEquals(6, Json.list(Json.parse(few.json())).size());
        assertTrue(few.rules(), few.rules().startsWith(ToolOffer.RULES) && few.rules().contains("Example (3 tools), GitHub Personal (2 tools), GitHub Work (1 tool)."));
        assertFalse(few.rules().contains(ToolOffer.FIND)); assertEquals(ToolOffer.RULES, ToolOffer.NONE.rules());
    }

    @Test public void thereIsNoLimitToWhatCanBeOn() {
        for (int count : new int[]{ToolOffer.DIRECT_TOOLS, 65, 1_500}) {
            ToolOffer offer = new ToolOffer(many(count));
            assertTrue(offer.looks); List<?> two = Json.list(Json.parse(offer.json())); assertEquals(2, two.size());
            assertTrue("a message does not grow with the tools", OpenRouterHistory.size(offer.json()) + OpenRouterHistory.size(offer.rules()) < 3_000);
            assertTrue(offer.rules(), offer.rules().contains("Example (" + count + " tools), GitHub Personal (2 tools)") && offer.rules().contains(ToolOffer.FIND));
            OpenRouterRequest request = OpenRouterRequest.automatic("Which issues are open?", OpenRouterHistory.empty(), true).offering(offer);
            assertTrue(new String(request.body(), java.nio.charset.StandardCharsets.UTF_8).contains("GitHub Personal (2 tools)"));
        }
        // One tool with a very long description is enough to look for tools instead.
        List<ToolOffer.Item> long1 = new ArrayList<>(); StringBuilder wide = new StringBuilder("{\"type\":\"object\",\"properties\":{"); for (int i = 0; i < 400; i++) wide.append(i == 0 ? "" : ",").append("\"field_").append(i).append("\":{\"type\":\"string\"}"); wide.append("}}");
        for (int i = 0; i < 4; i++) long1.add(new ToolOffer.Item(1, 1, "Long", new McpTool("wide_" + i, null, "", wide.toString(), false)));
        assertTrue(new ToolOffer(long1).looks);
    }

    @Test public void theRightToolIsFoundWithWhatItNeeds() {
        ToolOffer offer = new ToolOffer(many(1_500));
        String[] found = offer.search("github personal list open issues").split("\n");
        Map<String, Object> first = Json.object(found[0]);
        assertEquals("s2_list_issues", first.get("tool")); assertEquals("GitHub Personal", first.get("service")); assertEquals("object", Json.object(first.get("input")).get("type"));
        assertNotNull(offer.find((String) first.get("tool"))); assertTrue(offer.search("create issue").split("\n")[0].contains("s2_create_issue"));
        String all = offer.search("thing"); assertTrue(all, all.split("\n").length == ToolOffer.MAX_FOUND + 1 && all.contains("more fit")); assertTrue(OpenRouterHistory.size(all) < ToolOffer.MAX_FOUND_BYTES + 200);
        for (String none : new String[]{null, "", "zebra"}) { String said = offer.search(none); assertTrue(said, said.startsWith("No tool fits") && said.contains("GitHub Personal")); }
    }
}
