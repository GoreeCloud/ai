package com.goreecloud.ai.preview;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Signs a person in to their GoreeCloud AI server with GoreeCloud Identity, in the phone's own browser. This app never
 * sees the password. It follows OpenID Connect with PKCE: an answer that was not asked for, comes from somewhere else or
 * was meant for another app is not taken. It knows nothing of screens, storage or the network, and never logs or shows a token.
 */
final class SignIn {
    static final String APP = "ai-android", READ = "ai.data.read", WRITE = "ai.data.write";
    private static final String SCOPE = "openid offline_access " + READ + " " + WRITE;
    /** The browser may take its time, but not forever. */
    static final long PATIENCE = 15 * 60_000L;
    private static final int MAX = 64 * 1024, MAX_TOKEN = 16 * 1024;

    enum Why {
        /** The person closed it or said no. */ STOPPED,
        /** Identity refuses, or the sign-in ended. The person has to sign in again. */ AGAIN,
        /** Nobody answered. Nothing was lost. */ LATER,
        /** This person may not use GoreeCloud AI, or the app was not given its rights. */ NOT_ALLOWED,
        /** An answer that must not be trusted, or a server that is set up wrongly. */ WRONG,
        /** This server keeps no accounts. */ NONE
    }
    static final class Failed extends Exception {
        final Why why;
        Failed(Why why, String said) { super(said); this.why = why; }
    }

    /** Sends one form, or reads when [form] is null. Never follows a redirect. Any answer comes back; IOException means that nobody answered. */
    interface Net { Reply ask(String address, Map<String, String> form) throws IOException; }
    static final class Reply { final int code; final String body; Reply(int code, String body) { this.code = code; this.body = body; } }

    /** Where Identity is, as it says itself. */
    static final class Place {
        final String issuer, ask, token, end;
        private Place(String issuer, String ask, String token, String end) { this.issuer = issuer; this.ask = ask; this.token = token; this.end = end; }
    }
    /** One sign-in on its way. Kept only in memory, used once. */
    static final class Start {
        final Place place;
        final String address, back;
        private final String state, nonce, proof;
        private final long since;
        private boolean used;
        private Start(Place place, String address, String back, String state, String nonce, String proof, long since) {
            this.place = place; this.address = address; this.back = back; this.state = state; this.nonce = nonce; this.proof = proof; this.since = since;
        }
        /** Whether [address] is the answer to this sign-in. Any app can send one, so everything else is passed over in silence. */
        boolean fits(String address) {
            return address != null && address.length() <= MAX_TOKEN && address.startsWith(back + "?") && Arrays.asList(address.substring(back.length() + 1).split("&")).contains("state=" + state);
        }
    }
    /** What a sign-in gives. The access token stays in memory; only [stay] is saved, encrypted. */
    static final class Pass {
        final String issuer, person, name, access, stay;
        final long until;
        private Pass(String issuer, String person, String name, String access, String stay, long until) {
            this.issuer = issuer; this.person = person; this.name = name; this.access = access; this.stay = stay; this.until = until;
        }
        /** A little early, so that it does not end on the way. */
        boolean fresh(long now) { return now < until - 20_000; }
        @Override public String toString() { return "Pass"; }
    }

    private final Net net;
    private final SecureRandom random;
    SignIn(Net net, SecureRandom random) { this.net = net; this.random = random; }

    // ---------------------------------------------------------------- Where

    private static URI secure(String address) throws Failed {
        try {
            URI one = new URI(address == null ? "" : address);
            if ("https".equals(one.getScheme()) && one.getHost() != null && one.getRawUserInfo() == null && one.getRawFragment() == null) return one;
        } catch (java.net.URISyntaxException ignored) { }
        throw new Failed(Why.WRONG, "The sign-in has no safe address");
    }

    private static boolean same(URI one, URI two) { return one.getHost().equalsIgnoreCase(two.getHost()) && port(one) == port(two); }
    private static int port(URI one) { return one.getPort() < 0 ? 443 : one.getPort(); }

    private static Map<String, Object> read(Reply reply) throws Failed {
        if (reply.body == null || reply.body.length() > MAX) throw new Failed(Why.WRONG, "The answer is too long");
        try { return Json.object(reply.body); } catch (RuntimeException bad) { throw new Failed(Why.WRONG, "The answer cannot be read"); }
    }

    private Reply ask(String address, Map<String, String> form) throws Failed {
        try {
            Reply reply = net.ask(address, form);
            if (reply.code >= 500 || reply.code == 429) throw new Failed(Why.LATER, "Identity does not answer now");
            return reply;
        } catch (IOException nobody) { throw new Failed(Why.LATER, "Identity cannot be reached"); }
    }

    static final String WHERE = "/.well-known/oauth-protected-resource";

    /** Asks the person's AI server which Identity it believes. [server] is the address the person entered. */
    Place findFor(String server) throws Failed {
        URI home = secure(server);
        Reply reply = ask("https://" + home.getRawAuthority() + WHERE, null);
        if (reply.code == 401 || reply.code == 404) throw new Failed(Why.NONE, "This server keeps no accounts");
        if (reply.code != 200) throw new Failed(Why.WRONG, "The server cannot say where to sign in");
        Map<String, Object> said = read(reply);
        Object all = said.get("authorization_servers"), rights = said.get("scopes_supported");
        if (!(all instanceof List) || ((List<?>) all).size() != 1 || !(((List<?>) all).get(0) instanceof String)
                || !(rights instanceof List) || !((List<?>) rights).containsAll(Arrays.asList(READ, WRITE))) throw new Failed(Why.WRONG, "The server cannot say where to sign in");
        return find((String) ((List<?>) all).get(0));
    }

    /** [issuer] comes from the person's own AI server. Identity has to name itself exactly the same. */
    Place find(String issuer) throws Failed {
        URI home = secure(issuer);
        if (home.getRawQuery() != null) throw new Failed(Why.WRONG, "The sign-in has no safe address");
        Reply reply = ask((issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer) + "/.well-known/openid-configuration", null);
        if (reply.code != 200) throw new Failed(Why.WRONG, "There is no sign-in at that address");
        Map<String, Object> said = read(reply);
        if (!issuer.equals(Json.text(said, "issuer"))) throw new Failed(Why.WRONG, "The sign-in has another name");
        Object ways = said.get("code_challenge_methods_supported");
        if (!(ways instanceof List) || !((List<?>) ways).contains("S256")) throw new Failed(Why.WRONG, "The sign-in is too old");
        String ask = Json.text(said, "authorization_endpoint"), token = Json.text(said, "token_endpoint"), end = Json.text(said, "revocation_endpoint");
        for (String one : new String[]{ask, token, end}) if (!same(home, secure(one))) throw new Failed(Why.WRONG, "The sign-in leads somewhere else");
        return new Place(issuer, ask, token, end);
    }

    // ---------------------------------------------------------------- Signing in

    private String fresh() { byte[] it = new byte[32]; random.nextBytes(it); return Base64.getUrlEncoder().withoutPadding().encodeToString(it); }

    static String challenge(String proof) {
        try { return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(proof.getBytes(StandardCharsets.US_ASCII))); }
        catch (NoSuchAlgorithmException none) { throw new IllegalStateException(none); }
    }

    private static String form(Map<String, String> of) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> one : of.entrySet()) out.append(out.length() == 0 ? "" : "&").append(code(one.getKey())).append('=').append(code(one.getValue()));
        return out.toString();
    }
    private static String code(String text) { try { return URLEncoder.encode(text, "UTF-8").replace("+", "%20"); } catch (UnsupportedEncodingException never) { throw new IllegalStateException(never); } }

    /** [again] makes the person sign in even when the browser remembers somebody, for a second account. */
    Start start(Place place, String back, boolean again, long now) {
        String state = fresh(), nonce = fresh(), proof = fresh();
        Map<String, String> of = new LinkedHashMap<>();
        of.put("client_id", APP); of.put("response_type", "code"); of.put("scope", SCOPE); of.put("redirect_uri", back);
        of.put("state", state); of.put("nonce", nonce); of.put("code_challenge", challenge(proof)); of.put("code_challenge_method", "S256");
        if (again) of.put("prompt", "login");
        return new Start(place, place.ask + (place.ask.indexOf('?') < 0 ? "?" : "&") + form(of), back, state, nonce, proof, now);
    }

    private static boolean equal(String one, String two) { return two != null && MessageDigest.isEqual(one.getBytes(StandardCharsets.UTF_8), two.getBytes(StandardCharsets.UTF_8)); }

    /** The browser came back with [address]. Another app may have sent it, so nothing in it is believed before it fits. */
    Pass finish(Start start, String address, long now) throws Failed {
        if (address == null || !address.startsWith(start.back + "?") || address.length() > MAX_TOKEN) throw new Failed(Why.WRONG, "That is not the answer to this sign-in");
        Map<String, String> said = new LinkedHashMap<>();
        for (String part : address.substring(start.back.length() + 1).split("&")) {
            int at = part.indexOf('=');
            if (at <= 0) continue;
            try { if (said.put(URLDecoder.decode(part.substring(0, at), "UTF-8"), URLDecoder.decode(part.substring(at + 1), "UTF-8")) != null) throw new Failed(Why.WRONG, "That is not the answer to this sign-in"); }
            catch (UnsupportedEncodingException | IllegalArgumentException bad) { throw new Failed(Why.WRONG, "That is not the answer to this sign-in"); }
        }
        synchronized (start) {
            // A wrong answer from elsewhere does not use up the real one.
            if (start.used || !equal(start.state, said.get("state"))) throw new Failed(Why.WRONG, "That is not the answer to this sign-in");
            start.used = true;
        }
        if (said.containsKey("iss") && !start.place.issuer.equals(said.get("iss"))) throw new Failed(Why.WRONG, "The answer comes from another sign-in");
        if (now - start.since > PATIENCE) throw new Failed(Why.AGAIN, "That took too long");
        String error = said.get("error");
        if (error != null) throw new Failed(error.equals("access_denied") ? Why.STOPPED : error.equals("temporarily_unavailable") || error.equals("server_error") ? Why.LATER : Why.NOT_ALLOWED, "Identity did not sign you in");
        String code = said.get("code");
        if (code == null || code.isEmpty()) throw new Failed(Why.WRONG, "The answer has no code");
        Map<String, String> of = new LinkedHashMap<>();
        of.put("grant_type", "authorization_code"); of.put("client_id", APP); of.put("code", code); of.put("redirect_uri", start.back); of.put("code_verifier", start.proof);
        return pass(start.place, ask(start.place.token, of), start.nonce, null, now);
    }

    /** A new access token without the browser. The one that is saved is replaced each time, so [before] must not be used again. */
    Pass again(Place place, Pass before, long now) throws Failed { return again(place, before.person, before.name, before.stay, now); }
    Pass again(Place place, String person, String name, String stay, long now) throws Failed {
        Map<String, String> of = new LinkedHashMap<>();
        of.put("grant_type", "refresh_token"); of.put("client_id", APP); of.put("refresh_token", stay);
        return pass(place, ask(place.token, of), null, new String[]{person, name, stay}, now);
    }

    /** Ends it at Identity too. Signing out on this phone never waits for that. */
    boolean end(Place place, String stay) {
        Map<String, String> of = new LinkedHashMap<>();
        of.put("client_id", APP); of.put("token", stay); of.put("token_type_hint", "refresh_token");
        try { return ask(place.end, of).code == 200; } catch (Failed nobody) { return false; }
    }

    private static String token(Map<String, Object> said, String name) throws Failed {
        String one = Json.text(said, name);
        if (one == null || one.isEmpty() || one.length() > MAX_TOKEN) throw new Failed(Why.WRONG, "The answer has no " + name);
        for (int i = 0; i < one.length(); i++) if (one.charAt(i) < 33 || one.charAt(i) > 126) throw new Failed(Why.WRONG, "The answer has no " + name);
        return one;
    }

    private static Pass pass(Place place, Reply reply, String nonce, String[] before, long now) throws Failed {
        Map<String, Object> said = read(reply);
        if (reply.code != 200) {
            String error = Json.text(said, "error");
            if ("invalid_grant".equals(error)) throw new Failed(Why.AGAIN, "Sign in again");
            throw new Failed("unauthorized_client".equals(error) || "invalid_client".equals(error) || "invalid_scope".equals(error) ? Why.NOT_ALLOWED : Why.WRONG, "Identity refused the app");
        }
        String access = token(said, "access_token"), type = Json.text(said, "token_type"), scope = Json.text(said, "scope");
        if (type == null || !type.equalsIgnoreCase("bearer")) throw new Failed(Why.WRONG, "The answer has another kind of token");
        if (scope == null || !Arrays.asList(scope.split(" ")).containsAll(Arrays.asList(READ, WRITE))) throw new Failed(Why.NOT_ALLOWED, "The app was not given its rights");
        long lasts;
        try { lasts = Long.parseLong(String.valueOf(said.get("expires_in"))); } catch (NumberFormatException bad) { throw new Failed(Why.WRONG, "The answer has no end"); }
        if (lasts < 30 || lasts > 3_600) throw new Failed(Why.WRONG, "The answer has no sensible end");
        String stay = before != null && said.get("refresh_token") == null ? before[2] : token(said, "refresh_token");
        String person = before == null ? null : before[0], name = before == null ? "" : before[1];
        if (before == null || said.get("id_token") != null) {
            // It comes straight from Identity over a checked connection, so its content is checked and not its signature.
            Map<String, Object> who = claims(token(said, "id_token"));
            if (!place.issuer.equals(Json.text(who, "iss")) || !forApp(who)) throw new Failed(Why.WRONG, "The answer is for another app");
            if (nonce != null && !equal(nonce, Json.text(who, "nonce"))) throw new Failed(Why.WRONG, "The answer belongs to another sign-in");
            String sub = Json.text(who, "sub");
            if (sub == null || sub.isEmpty() || sub.length() > 255) throw new Failed(Why.WRONG, "The answer names nobody");
            // Otherwise the things of one person could end up with another.
            if (person != null && !person.equals(sub)) throw new Failed(Why.WRONG, "The answer is for another person");
            person = sub;
            String shown = Json.text(who, "preferred_username");
            if (shown != null) name = shown.substring(0, shown.offsetByCodePoints(0, Math.min(shown.codePointCount(0, shown.length()), AccountList.NAME)));
        }
        return new Pass(place.issuer, person, name, access, stay, now + lasts * 1_000);
    }

    private static boolean forApp(Map<String, Object> who) {
        Object aud = who.get("aud");
        List<Object> all = aud instanceof List ? new ArrayList<>((List<?>) aud) : java.util.Collections.singletonList(aud);
        return all.contains(APP) && (all.size() == 1 || APP.equals(Json.text(who, "azp")));
    }

    private static Map<String, Object> claims(String token) throws Failed {
        String[] parts = token.split("\\.", -1);
        try {
            if (parts.length != 3) throw new IllegalArgumentException();
            return Json.object(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
        } catch (RuntimeException bad) { throw new Failed(Why.WRONG, "The answer cannot be read"); }
    }
}
