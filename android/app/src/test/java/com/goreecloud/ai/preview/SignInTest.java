package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import com.goreecloud.ai.preview.SignIn.*;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import org.junit.Test;

/** A sign-in with a made-up Identity that keeps the same rules as the real one. */
public final class SignInTest {
    private static final String HOME = "https://id.example/realms/family", BACK = "com.goreecloud.ai.preview.connected:/signed-in";
    private static final long NOW = 1_800_000_000_000L;

    private static String b64(String text) { return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }

    private static final class Identity implements Net {
        final Map<String, String> config = new LinkedHashMap<>(); final Map<String, String> claims = new LinkedHashMap<>(); final Map<String, String> tokens = new LinkedHashMap<>();
        final List<Map<String, String>> forms = new ArrayList<>(); final List<String> addresses = new ArrayList<>();
        int code = 200; String error; boolean away; String challenge, ways = "[\"S256\"]"; int turn, serverCode = 200; String server = "{\"authorization_servers\":[\"" + HOME + "\"],\"scopes_supported\":[\"ai.data.read\",\"ai.data.write\"]}"; String stay = "stay-0"; boolean noId;
        Identity() {
            config.put("issuer", HOME); config.put("authorization_endpoint", HOME + "/auth"); config.put("token_endpoint", HOME + "/token"); config.put("revocation_endpoint", HOME + "/revoke");
            claims.put("iss", HOME); claims.put("aud", SignIn.APP); claims.put("sub", "person-1"); claims.put("preferred_username", "alex");
            tokens.put("access_token", "access-1"); tokens.put("token_type", "Bearer"); tokens.put("scope", "openid ai.data.read ai.data.write offline_access");
        }
        private static String json(Map<String, String> of) { StringBuilder out = new StringBuilder("{"); of.forEach((k, v) -> out.append(out.length() > 1 ? "," : "").append('"').append(k).append("\":\"").append(v).append('"')); return out.append('}').toString(); }
        @Override public Reply ask(String address, Map<String, String> form) throws IOException {
            if (away) throw new IOException();
            addresses.add(address); if (form != null) forms.add(form);
            if (address.endsWith(SignIn.WHERE)) return new Reply(serverCode, server);
            if (form == null) return new Reply(code, json(config).replace("}", ",\"code_challenge_methods_supported\":" + ways + "}"));
            if (address.endsWith("/revoke")) return new Reply(code, "");
            if (error != null) return new Reply(400, "{\"error\":\"" + error + "\"}");
            if (form.get("grant_type").equals("authorization_code")) { if (!SignIn.challenge(form.get("code_verifier")).equals(challenge) || !form.get("redirect_uri").equals(BACK)) return new Reply(400, "{\"error\":\"invalid_grant\"}"); }
            else if (!form.get("refresh_token").equals(stay)) return new Reply(400, "{\"error\":\"invalid_grant\"}");
            stay = "stay-" + ++turn;
            Map<String, String> all = new LinkedHashMap<>(tokens); all.put("refresh_token", stay); if (!noId) all.put("id_token", b64("{}") + "." + b64(json(claims).replace("\"@\"", "[\"" + SignIn.APP + "\",\"other\"]")) + ".sig");
            return new Reply(200, json(all).replace("}", ",\"expires_in\":300}"));
        }
    }
    private final Identity id = new Identity();
    private final SignIn in = new SignIn(id, new SecureRandom());

    private static Map<String, String> query(String address) throws Exception { Map<String, String> out = new HashMap<>(); for (String one : address.substring(address.indexOf('?') + 1).split("&")) out.put(one.split("=")[0], URLDecoder.decode(one.split("=")[1], "UTF-8")); return out; }
    private Start begin() throws Exception { Start start = in.start(in.find(HOME), BACK, false, NOW); Map<String, String> q = query(start.address); id.challenge = q.get("code_challenge"); id.claims.put("nonce", q.get("nonce")); return start; }
    private static String state(Start start) throws Exception { return query(start.address).get("state"); }
    private interface Step { void go() throws Exception; }
    private static void fails(Why why, Step step) throws Exception { try { step.go(); } catch (Failed bad) { assertEquals(bad.getMessage(), why, bad.why); return; } fail("Was accepted"); }

    @Test public void aPersonSignsInWithoutTheAppSeeingThePassword() throws Exception {
        Start start = begin();
        Map<String, String> q = query(start.address);
        assertTrue(start.address.startsWith(HOME + "/auth?"));
        assertEquals("code", q.get("response_type")); assertEquals("S256", q.get("code_challenge_method")); assertEquals(BACK, q.get("redirect_uri")); assertFalse(q.containsKey("prompt"));
        assertEquals("openid offline_access ai.data.read ai.data.write", q.get("scope"));
        Pass pass = in.finish(start, BACK + "?state=" + q.get("state") + "&iss=" + HOME.replace(":", "%3A").replace("/", "%2F") + "&code=one-time", NOW + 60_000);
        assertEquals("person-1", pass.person); assertEquals("alex", pass.name); assertEquals("access-1", pass.access); assertEquals("stay-1", pass.stay);
        assertTrue(pass.fresh(NOW + 60_000)); assertFalse(pass.fresh(NOW + 60_000 + 290_000));
        assertFalse("a proof leaves the phone only for the token", start.address.contains(id.forms.get(0).get("code_verifier")));
        assertFalse(pass.toString().contains("access-1"));
        assertEquals("login", query(in.start(start.place, BACK, true, NOW).address).get("prompt"));
    }

    @Test public void twoSignInsShareNothing() throws Exception {
        Place place = in.find(HOME); Map<String, String> one = query(in.start(place, BACK, false, NOW).address), two = query(in.start(place, BACK, false, NOW).address);
        for (String name : new String[]{"state", "nonce", "code_challenge"}) { assertNotEquals(name, one.get(name), two.get(name)); assertTrue(one.get(name).length() >= 43); }
    }

    @Test public void onlyTheAnswerToThisSignInCounts() throws Exception {
        Start start = begin(); String good = BACK + "?code=c&state=" + state(start);
        for (String bad : new String[]{null, "", BACK, "https://evil.example/signed-in?code=c&state=" + state(start), BACK + "/more?code=c&state=" + state(start), BACK + "?code=c", BACK + "?code=c&state=other", good + "&state=" + state(start), good + "&code=%zz"})
            fails(Why.WRONG, () -> in.finish(start, bad, NOW));
        assertTrue("nothing was asked for them", id.forms.isEmpty());
        assertEquals("person-1", in.finish(start, good, NOW).person);
        fails(Why.WRONG, () -> in.finish(start, good, NOW));
        Start other = begin(); fails(Why.WRONG, () -> in.finish(other, BACK + "?code=c&iss=https%3A%2F%2Fevil.example&state=" + state(other), NOW));
        Start late = begin(); fails(Why.AGAIN, () -> in.finish(late, BACK + "?code=c&state=" + state(late), NOW + SignIn.PATIENCE + 1));
        Start empty = begin(); fails(Why.WRONG, () -> in.finish(empty, BACK + "?state=" + state(empty), NOW));
    }

    @Test public void aNoIsSaidAsWhatItIs() throws Exception {
        String[][] all = {{"access_denied", "STOPPED"}, {"server_error", "LATER"}, {"temporarily_unavailable", "LATER"}, {"invalid_scope", "NOT_ALLOWED"}};
        for (String[] one : all) { Start start = begin(); fails(Why.valueOf(one[1]), () -> in.finish(start, BACK + "?error=" + one[0] + "&state=" + state(start), NOW)); }
        String[][] later = {{"invalid_grant", "AGAIN"}, {"unauthorized_client", "NOT_ALLOWED"}, {"invalid_scope", "NOT_ALLOWED"}, {"strange", "WRONG"}};
        for (String[] one : later) { Start start = begin(); id.error = one[0]; fails(Why.valueOf(one[1]), () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW)); id.error = null; }
        Start start = begin(); id.away = true; fails(Why.LATER, () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW));
    }

    @Test public void anIdentityThatPointsElsewhereIsRefused() throws Exception {
        for (String bad : new String[]{"http://id.example/realms/family", "https://user@id.example", "id.example", "", null, HOME + "?x=1", HOME + "#x"}) fails(Why.WRONG, () -> in.find(bad));
        assertTrue(id.addresses.isEmpty());
        for (String name : new String[]{"issuer", "authorization_endpoint", "token_endpoint", "revocation_endpoint"}) for (String bad : new String[]{"https://evil.example/x", "http://id.example/x", "https://id.example:8443/x"}) {
            String good = id.config.put(name, bad); fails(Why.WRONG, () -> in.find(HOME)); id.config.put(name, good); }
        id.ways = "[\"plain\"]"; fails(Why.WRONG, () -> in.find(HOME)); id.ways = "[\"plain\",\"S256\"]"; in.find(HOME);
        id.code = 404; fails(Why.WRONG, () -> in.find(HOME)); id.code = 503; fails(Why.LATER, () -> in.find(HOME));
    }

    @Test public void thePersonsOwnServerSaysWhereToSignIn() throws Exception {
        assertEquals(HOME, in.findFor("https://ai.example:8443/v1").issuer);
        assertEquals("https://ai.example:8443" + SignIn.WHERE, id.addresses.get(0));
        fails(Why.WRONG, () -> in.findFor("http://ai.example/v1"));
        String good = id.server;
        for (String bad : new String[]{"{}", "[]", good.replace("ai.data.write", "ai.data.other"), good.replace("[\"" + HOME, "[\"https://evil.example\",\"" + HOME), good.replace(HOME, "http://id.example/realms/family"), good.replace("\"" + HOME + "\"", "7")}) { id.server = bad; fails(Why.WRONG, () -> in.findFor("https://ai.example")); }
        id.serverCode = 401; fails(Why.NONE, () -> in.findFor("https://ai.example")); id.serverCode = 302; fails(Why.WRONG, () -> in.findFor("https://ai.example"));
    }

    @Test public void aTokenForSeveralAppsHasToSayThatItWasMadeForThisOne() throws Exception {
        for (String[] one : new String[][]{{null, "no"}, {"drive-android", "no"}, {SignIn.APP, "yes"}}) {
            Start start = begin(); id.claims.put("aud", "@"); if (one[0] == null) id.claims.remove("azp"); else id.claims.put("azp", one[0]);
            if (one[1].equals("yes")) assertEquals("person-1", in.finish(start, BACK + "?code=c&state=" + state(start), NOW).person); else fails(Why.WRONG, () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW));
        }
    }

    @Test public void anAnswerForSomebodyElseIsRefused() throws Exception {
        String[][] all = {{"iss", "https://id.example/realms/other"}, {"aud", "drive-android"}, {"nonce", "another"}, {"sub", ""}};
        for (String[] one : all) { Start start = begin(); String good = id.claims.put(one[0], one[1]); fails(Why.WRONG, () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW)); id.claims.put(one[0], good); }
        String[][] tokens = {{"token_type", "mac", "WRONG"}, {"scope", "openid ai.data.read", "NOT_ALLOWED"}, {"scope", "openid ai.data.readonly ai.data.write", "NOT_ALLOWED"}, {"access_token", "two words", "WRONG"}, {"access_token", "", "WRONG"}};
        for (String[] one : tokens) { Start start = begin(); String good = id.tokens.put(one[0], one[1]); fails(Why.valueOf(one[2]), () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW)); id.tokens.put(one[0], good); }
        Start start = begin(); id.noId = true; fails(Why.WRONG, () -> in.finish(start, BACK + "?code=c&state=" + state(start), NOW));
    }

    @Test public void stayingSignedInChangesTheTokenEachTimeAndNeverThePerson() throws Exception {
        Start start = begin(); Pass first = in.finish(start, BACK + "?code=c&state=" + state(start), NOW);
        id.claims.remove("nonce");
        Pass second = in.again(start.place, first, NOW + 400_000);
        assertEquals("stay-2", second.stay); assertEquals("person-1", second.person); assertTrue(second.fresh(NOW + 400_000));
        fails(Why.AGAIN, () -> in.again(start.place, first, NOW));
        id.noId = true; Pass third = in.again(start.place, second, NOW); assertEquals("alex", third.name); assertEquals("person-1", third.person);
        id.noId = false; id.claims.put("sub", "person-2"); fails(Why.WRONG, () -> in.again(start.place, third, NOW));
        id.away = true; fails(Why.LATER, () -> in.again(start.place, third, NOW));
        assertFalse("signing out does not wait for Identity", in.end(start.place, third.stay)); id.away = false; assertTrue(in.end(start.place, third.stay));
        assertEquals(third.stay, id.forms.get(id.forms.size() - 1).get("token"));
    }

    @Test public void anAnswerFromAnotherAppIsPassedOverAndTheRealOneStillCounts() throws Exception {
        Start start = begin(); String state = state(start);
        for (String bad : new String[]{null, "", BACK, BACK + "?state=", BACK + "?state=" + state + "x&code=c", BACK + "?code=c&xstate=" + state, BACK + "/more?state=" + state, "https://evil.example/?state=" + state, BACK + "?state=" + state + "&x=" + "a".repeat(20_000)})
            assertFalse(String.valueOf(bad), start.fits(bad));
        assertTrue(start.fits(BACK + "?code=c&state=" + state));
        assertEquals("person-1", in.finish(start, BACK + "?code=c&state=" + state, NOW).person);
    }

    @Test public void anAddressIsTakenAsPeopleTypeItAndNeverUnencrypted() {
        for (String one : new String[]{"ai.example.home", " AI.example.home ", "https://ai.example.home", "https://ai.example.home/", "https://ai.example.home/v1", "https://ai.example.home:443/v1/"}) assertEquals(one, "https://ai.example.home", SignInStore.address(one));
        assertEquals("https://ai.example.home:8443", SignInStore.address("ai.example.home:8443"));
        assertEquals("ai.example.home:8443", SignInStore.shown("https://ai.example.home:8443"));
        for (String bad : new String[]{null, "", "   ", "http://ai.example.home", "ftp://ai.example.home", "https://", "me@ai.example.home", "https://me:pw@ai.example.home", "ai.example.home/other", "ai.example.home?x=1", "ai.example.home#x", "two words", "ai.example.home:0", "ai.example.home:99999", "a".repeat(301)})
            assertNull(String.valueOf(bad), SignInStore.address(bad));
    }
}
