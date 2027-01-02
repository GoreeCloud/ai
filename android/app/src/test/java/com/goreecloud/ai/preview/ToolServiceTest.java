package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class ToolServiceTest {
    @Test public void aServiceIsKnownByItsAddressAndNotByItsName() {
        for (ToolService one : ToolService.values()) if (one.endpoint != null) { assertEquals(one, ToolService.of(one.endpoint)); assertEquals(one.endpoint, McpDefinitionStore.endpoint(one.endpoint)); }
        // Mesh is where the account of the person says, and nowhere else.
        assertEquals("https://ai.example.home/mesh/mcp", ToolService.mesh("https://ai.example.home")); assertNull(ToolService.mesh(null)); assertNull(ToolService.mesh(""));
        assertEquals(ToolService.MESH, ToolService.of("https://ai.example.home/mesh/mcp", "https://ai.example.home"));
        for (String other : Arrays.asList("https://ai.evil.example/mesh/mcp", "https://ai.example.home/mesh/mcp/", "https://ai.example.home/mcp")) assertNull(other, ToolService.of(other, "https://ai.example.home"));
        assertNull(ToolService.of("https://ai.example.home/mesh/mcp", null)); assertEquals(ToolService.GITHUB, ToolService.of(ToolService.GITHUB.endpoint, "https://ai.example.home"));
        for (String other : Arrays.asList("https://mcp.cloudflare.com.example.org/mcp", "https://evil-mcp.cloudflare.com/mcp", "https://example.com/mcp.cloudflare.com", "", "not an address", "https:///x")) assertNull(other, ToolService.of(other));
    }

    @Test public void twoServicesCanHaveAnAccountWithTheSameName() {
        Set<String> all = new HashSet<>();
        for (ToolService one : ToolService.values()) if (one != ToolService.MESH) { String kept = one.kept("  Work   mail "); assertTrue(all.add(kept)); assertEquals("Work mail", one.account(kept)); assertEquals(kept, McpDefinitionStore.label(one.kept("A".repeat(ToolService.MAX_ACCOUNT)).isEmpty() ? "" : kept)); }
        assertEquals("GoreeCloud Mesh", ToolService.MESH.kept("anything")); assertEquals("GoreeCloud Mesh", ToolService.MESH.account("GoreeCloud Mesh"));
        // Something that was added by hand before keeps its own name.
        assertEquals("My mail", ToolService.GMAIL.account("My mail"));
    }

    @Test public void aNameThatCannotBeKeptIsRefusedInPlainWords() {
        for (String odd : Arrays.asList("", "   ", "José", "a/b", "x\ny", "A".repeat(ToolService.MAX_ACCOUNT + 1), null))
            try { ToolService.GITHUB.kept(odd); fail(String.valueOf(odd)); } catch (IllegalArgumentException refused) { assertTrue(refused.getMessage().contains("name")); }
    }

    @Test public void googleIsNotAskedForAWordItRefuses() {
        assertEquals(Arrays.asList("mail"), ToolService.GMAIL.rights(Arrays.asList("mail", "offline_access")));
        // Without these Cloudflare only says who somebody is. It offers over 400 rights, and nothing beyond websites is asked for.
        assertEquals(Arrays.asList("user:read", "offline_access", "page.read", "page.write", "zone.read", "dns.read"), ToolService.CLOUDFLARE.rights(Arrays.asList("user:read", "offline_access")));
        assertEquals(Arrays.asList("mcp:tools"), ToolService.DESKTOP.rights(Arrays.asList("mcp:tools")));
    }

    @Test public void aServiceThatMovedIsKnownAndNeedsANewSignIn() {
        // The root of this host answers "not found". Builds up to 34 connected to it.
        assertEquals(ToolService.DESKTOP, ToolService.of("https://mcp.desktopcommander.app")); assertTrue(ToolService.DESKTOP.moved("https://mcp.desktopcommander.app")); assertFalse(ToolService.DESKTOP.moved(ToolService.DESKTOP.endpoint));
        assertFalse(ToolService.GITHUB.moved("https://api.githubcopilot.com/mcp/readonly")); assertFalse(ToolService.MESH.moved("https://ai.example.home/mesh/mcp"));
    }

    @Test public void onlyWhatWorksCanBeConnected() {
        for (ToolService one : ToolService.values()) assertEquals(one.label, one.way == ToolService.Way.NOT_YET || one.way == ToolService.Way.OWN, one.endpoint == null);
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
