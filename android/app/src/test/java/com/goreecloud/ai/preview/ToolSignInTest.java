package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;
import org.junit.Test;

/** Signing in to tool servers with a stand-in for the server and its sign-in. */
public class ToolSignInTest {
    private static final String BACK = "com.example.app:/signed-in", TOOLS = "https://tools.example/mcp", ID = "https://id.example/realm";
    private final Map<String, SignIn.Reply> says = new HashMap<>(); private final List<String> asked = new ArrayList<>(); private Map<String, String> form; private String json; private boolean dead;
    private final ToolSignIn sign = new ToolSignIn((address, form, json) -> {
        asked.add(address); if (dead) throw new IOException(); if (form != null) this.form = form; if (json != null) this.json = json;
        return says.getOrDefault(address, new SignIn.Reply(404, "no"));
    }, new SecureRandom());
    private void say(String address, String body) { says.put(address, new SignIn.Reply(200, body)); }

    private String server = "{\"resource\":\"https://tools.example/mcp\",\"authorization_servers\":[\"" + ID + "\"],\"scopes_supported\":[\"read\",\"act\"]}";
    private String place = "{\"issuer\":\"" + ID + "\",\"authorization_endpoint\":\"https://id.example/ask\",\"token_endpoint\":\"https://token.example/token\",\"registration_endpoint\":\"https://id.example/apps\",\"revocation_endpoint\":\"https://id.example/end\",\"code_challenge_methods_supported\":[\"plain\",\"S256\"]}";
    private void usual() {
        say("https://tools.example/.well-known/oauth-protected-resource/mcp", server); say("https://id.example/.well-known/oauth-authorization-server/realm", place);
        says.put("https://id.example/apps", new SignIn.Reply(201, "{\"client_id\":\"app-7\",\"redirect_uris\":[\"" + BACK + "\"],\"token_endpoint_auth_method\":\"none\"}"));
        say("https://token.example/token", "{\"access_token\":\"made-up-a\",\"token_type\":\"Bearer\",\"expires_in\":600,\"refresh_token\":\"made-up-r\"}"); say("https://id.example/end", "");
    }
    private interface Step { void go() throws Exception; }
    private static void fails(SignIn.Why why, Step step) throws Exception { try { step.go(); } catch (SignIn.Failed right) { assertEquals(why, right.why); return; } fail("Was taken"); }
    private static String state(ToolSignIn.Start start) { return start.address.replaceAll(".*[?&]state=([^&]*).*", "$1"); }

    @Test public void aPersonSignsInAndStaysSignedIn() throws Exception {
        usual();
        ToolSignIn.Place at = sign.introduce(sign.find(TOOLS, null, null), BACK);
        assertEquals("app-7", at.app); assertEquals("id.example", at.host()); assertTrue(json, json.contains("\"token_endpoint_auth_method\":\"none\"") && json.contains("GoreeCloud AI"));
        ToolSignIn.Start start = sign.start(at, BACK, false, 1_000);
        assertTrue(start.address, start.address.startsWith("https://id.example/ask?response_type=code&client_id=app-7&") && start.address.contains("resource=https%3A%2F%2Ftools.example%2Fmcp") && start.address.contains("scope=read%20act") && start.address.contains("code_challenge_method=S256") && !start.address.contains("prompt"));
        String answer = BACK + "?code=c1&state=" + state(start) + "&iss=https%3A%2F%2Fid.example%2Frealm";
        assertTrue(start.fits(answer)); assertFalse(start.fits(BACK + "?code=c1&state=other")); assertFalse(start.fits("other:/x?state=" + state(start)));
        fails(SignIn.Why.WRONG, () -> sign.finish(start, BACK + "?code=c1&state=other", 2_000));
        ToolSignIn.Pass pass = sign.finish(start, answer, 2_000);
        assertEquals("made-up-a", pass.access); assertTrue(pass.fresh(500_000)); assertFalse(pass.fresh(590_000)); assertEquals("https://tools.example/mcp", form.get("resource")); assertEquals(SignIn.challenge(form.get("code_verifier")), start.address.replaceAll(".*code_challenge=([^&]*).*", "$1"));
        fails(SignIn.Why.WRONG, () -> sign.finish(start, answer, 2_000));
        ToolSignIn.Place kept = ToolSignIn.Place.read(at.write());
        say("https://token.example/token", "{\"access_token\":\"made-up-b\",\"token_type\":\"bearer\"}");
        ToolSignIn.Pass next = sign.again(kept, pass, 3_000); assertEquals("made-up-b", next.access); assertEquals("made-up-r", next.stay); assertTrue("no end was said", next.fresh(Long.MAX_VALUE)); assertEquals("refresh_token", form.get("grant_type"));
        assertTrue(sign.end(kept, next)); assertEquals("made-up-r", form.get("token")); assertFalse(pass.toString().contains("made-up"));
        says.put("https://token.example/token", new SignIn.Reply(400, "{\"error\":\"invalid_grant\"}")); fails(SignIn.Why.AGAIN, () -> sign.again(kept, pass, 3_000));
        assertTrue("a second account asks who it is", sign.start(at, BACK, true, 0).address.contains("prompt=select_account"));
    }

    @Test public void aServerCannotGetAPassForAnother() throws Exception {
        for (String resource : new String[]{"https://other.example/mcp", "http://tools.example/mcp", "https://tools.example:444/mcp", "https://tools.example/mcp/more", "https://tools.example/mc", "https://a@tools.example/mcp", ""}) {
            usual(); say("https://tools.example/.well-known/oauth-protected-resource/mcp", server.replace("https://tools.example/mcp", resource)); fails(SignIn.Why.WRONG, () -> sign.find(TOOLS, null, null));
        }
        usual(); say("https://tools.example/.well-known/oauth-protected-resource/mcp", server.replace("https://tools.example/mcp", "https://tools.example/")); assertEquals("https://tools.example/", sign.find(TOOLS, null, null).resource);
        asked.clear(); sign.find(TOOLS, "https://evil.example/x", null); assertFalse("a hint to another host is passed over", asked.contains("https://evil.example/x"));
        say("https://tools.example/special", server); asked.clear(); sign.find(TOOLS, ToolSignIn.hinted("Bearer realm=\"x\", resource_metadata=\"https://tools.example/special\""), null); assertEquals("https://tools.example/special", asked.get(0));
        assertNull(ToolSignIn.hinted("Bearer")); assertNull(ToolSignIn.hinted(null));
    }

    @Test public void aSignInThatIsNotSafeIsNotUsed() throws Exception {
        for (String[] bad : new String[][]{{"\"S256\"", "\"x\""}, {"\"issuer\":\"" + ID, "\"issuer\":\"https://other.example"}, {"https://id.example/ask", "http://id.example/ask"}, {"https://token.example/token", "https://u:p@token.example"}, {"https://id.example/apps", "ftp://id.example/apps"}}) {
            usual(); assertTrue(place.contains(bad[0])); say("https://id.example/.well-known/oauth-authorization-server/realm", place.replace(bad[0], bad[1])); fails(SignIn.Why.WRONG, () -> sign.find(TOOLS, null, null));
        }
        usual(); says.remove("https://id.example/.well-known/oauth-authorization-server/realm"); say("https://id.example/realm/.well-known/openid-configuration", place); assertEquals("https://id.example/ask", sign.find(TOOLS, null, null).ask);
        usual(); say("https://tools.example/.well-known/oauth-protected-resource/mcp", server.replace(ID, "https://id.example/")); say("https://id.example/.well-known/oauth-authorization-server", place.replace("\"issuer\":\"" + ID, "\"scopes_supported\":[\"offline_access\"],\"issuer\":\"https://id.example"));
        ToolSignIn.Place slash = sign.find(TOOLS, null, "x"); assertEquals("https://id.example", slash.issuer); assertEquals(Arrays.asList("read", "act", "offline_access"), slash.rights); assertEquals(Collections.singletonList("read"), slash.asking(Collections.singletonList("read")).rights);
        for (String who : new String[]{"{\"client_id\":\"x\",\"redirect_uris\":[\"https://evil.example\"]}", "{\"client_id\":\"\"}", "{}", "no"}) { usual(); say("https://id.example/apps", who); fails(SignIn.Why.WRONG, () -> sign.introduce(sign.find(TOOLS, null, null), BACK)); }
        usual(); say("https://id.example/apps", "{\"client_id\":\"x\",\"client_secret\":\"s\",\"token_endpoint_auth_method\":\"client_secret_basic\"}"); fails(SignIn.Why.NOT_ALLOWED, () -> sign.introduce(sign.find(TOOLS, null, null), BACK));
    }

    @Test public void itSaysWhatIsMissing() throws Exception {
        fails(SignIn.Why.NONE, () -> sign.find(TOOLS, null, null));
        usual(); say("https://id.example/.well-known/oauth-authorization-server/realm", place.replace("registration_endpoint", "x")); ToolSignIn.Place closed = sign.find(TOOLS, null, null); fails(SignIn.Why.NONE, () -> sign.introduce(closed, BACK));
        assertEquals("a name that the service gave", "mine", sign.introduce(sign.find(TOOLS, null, "mine"), BACK).app);
        ToolSignIn.Place at = closed.as("mine");
        ToolSignIn.Start no = sign.start(at, BACK, false, 0); fails(SignIn.Why.STOPPED, () -> sign.finish(no, BACK + "?error=access_denied&state=" + state(no), 1));
        ToolSignIn.Start late = sign.start(at, BACK, false, 0); fails(SignIn.Why.AGAIN, () -> sign.finish(late, BACK + "?code=c&state=" + state(late), SignIn.PATIENCE + 1));
        ToolSignIn.Start other = sign.start(at, BACK, false, 0); fails(SignIn.Why.WRONG, () -> sign.finish(other, BACK + "?code=c&state=" + state(other) + "&iss=https%3A%2F%2Fevil.example", 1));
        fails(SignIn.Why.AGAIN, () -> sign.again(at, new ToolSignIn.Pass("a", "", 1), 2));
        says.put("https://tools.example/.well-known/oauth-protected-resource/mcp", new SignIn.Reply(503, "")); fails(SignIn.Why.LATER, () -> sign.find(TOOLS, null, null));
        dead = true; fails(SignIn.Why.LATER, () -> sign.find(TOOLS, null, null)); assertFalse(sign.end(at, new ToolSignIn.Pass("a", "", 1)));
        for (String bad : new String[]{"", "{}", "{\"resource\":\"https://a.example\"}"}) fails(SignIn.Why.WRONG, () -> ToolSignIn.Place.read(bad));
    }
}
