package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class ToolServiceTest {
    @Test public void aServiceIsKnownByItsAddressAndNotByItsName() {
        for (ToolService one : ToolService.values()) if (one.endpoint != null) { assertEquals(one, ToolService.of(one.endpoint)); assertEquals(one.endpoint, McpDefinitionStore.endpoint(one.endpoint)); }
        assertEquals(ToolService.MESH, ToolService.of("https://MESH.goreecloud.com/mcp"));
        for (String other : Arrays.asList("https://mcp.cloudflare.com.example.org/mcp", "https://evil-mcp.cloudflare.com/mcp", "https://example.com/mcp.cloudflare.com", "", "not an address", "https:///x")) assertNull(other, ToolService.of(other));
    }

    @Test public void twoServicesCanHaveAnAccountWithTheSameName() {
        Set<String> all = new HashSet<>();
        for (ToolService one : ToolService.values()) { String kept = one.kept("  Work   mail "); assertTrue(all.add(kept)); assertEquals("Work mail", one.account(kept)); assertEquals(kept, McpDefinitionStore.label(one.kept("A".repeat(ToolService.MAX_ACCOUNT)).isEmpty() ? "" : kept)); }
        // Something that was added by hand before keeps its own name.
        assertEquals("My mail", ToolService.GMAIL.account("My mail"));
    }

    @Test public void aNameThatCannotBeKeptIsRefusedInPlainWords() {
        for (String odd : Arrays.asList("", "   ", "José", "a/b", "x\ny", "A".repeat(ToolService.MAX_ACCOUNT + 1), null))
            try { ToolService.GITHUB.kept(odd); fail(String.valueOf(odd)); } catch (IllegalArgumentException refused) { assertTrue(refused.getMessage().contains("name")); }
    }

    @Test public void googleIsNotAskedForAWordItRefuses() {
        assertEquals(Arrays.asList("mail"), ToolService.GMAIL.rights(Arrays.asList("mail", "offline_access")));
        assertEquals(Arrays.asList("user:read", "offline_access"), ToolService.CLOUDFLARE.rights(Arrays.asList("user:read", "offline_access")));
    }

    @Test public void onlyWhatWorksCanBeConnected() {
        for (ToolService one : ToolService.values()) assertEquals(one.label, one.way == ToolService.Way.NOT_YET, one.endpoint == null);
    }

    @Test public void aKeptSignInOpensAgainAsItWas() throws Exception {
        ToolSignIn.Place place = new ToolSignIn.Place("https://mcp.example/mcp", "https://in.example", "https://in.example/ask", "https://in.example/token", null, "https://in.example/end", "app-1", Arrays.asList("a", "b"));
        ToolSignIn.Kept kept = ToolSignIn.kept(ToolSignIn.keep(place, new ToolSignIn.Pass("access", "stay", 5_000)));
        assertEquals("access", kept.pass.access); assertEquals("stay", kept.pass.stay); assertEquals(5_000, kept.pass.until); assertEquals(place.write(), kept.place.write()); assertEquals("Kept", kept.toString());
        String whole = ToolSignIn.keep(place, new ToolSignIn.Pass("access", "", 0));
        assertEquals("", ToolSignIn.kept(whole).pass.stay);
        for (String odd : Arrays.asList("", "{}", whole.replace("https://in.example/token", "http://in.example/token"), whole.replace("\"access\":\"access\"", "\"access\":\"\""), whole.replace("\"until\":\"0\"", "\"until\":\"soon\"")))
            try { ToolSignIn.kept(odd); fail(odd); } catch (SignIn.Failed refused) { assertEquals(SignIn.Why.WRONG, refused.why); }
    }
}
