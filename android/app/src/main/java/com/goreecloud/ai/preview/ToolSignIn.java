package com.goreecloud.ai.preview;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Signs a person in to a tool server (MCP authorization, 2026-07-28 and 2025-11-25) in the phone's own browser. The server
 * says which sign-in it believes, that sign-in says where it is, and this app gives its name there or uses one that was
 * given to it. The answer counts only with the mark and the proof of this one sign-in. What comes out opens this one
 * server and no other. It knows nothing of screens, storage or the network, and never logs or shows a token.
 */
final class ToolSignIn {
    private static final int MAX = 256 * 1024, MAX_TOKEN = 16 * 1024, MAX_RIGHTS = 60;
    static final String NAME = "GoreeCloud AI";

    /** Reads, or sends a form or JSON. Never follows a redirect. Any answer comes back; IOException means that nobody answered. */
    interface Net { SignIn.Reply ask(String address, Map<String, String> form, String json) throws IOException; }

    /** Everything that must be known to sign in, and later to renew it without asking again. */
    static final class Place {
        /** The tool server that this is for, as it names itself. */ final String resource;
        /** Who signs people in. Shown to the person before the browser opens. */ final String issuer;
        final String ask, token, register, end, app;
        final List<String> rights;
        Place(String resource, String issuer, String ask, String token, String register, String end, String app, List<String> rights) {
            this.resource = resource; this.issuer = issuer; this.ask = ask; this.token = token; this.register = register; this.end = end; this.app = app; this.rights = Collections.unmodifiableList(new ArrayList<>(rights));
        }
        /** Less or more than the server suggests, for a service that this app knows. */
        Place asking(List<String> rights) { return new Place(resource, issuer, ask, token, register, end, app, rights); }
        Place as(String app) { return new Place(resource, issuer, ask, token, register, end, app, rights); }
        String host() { return URI.create(issuer).getHost(); }
        /** For sealed storage. */
        String write() {
            Map<String, Object> all = new LinkedHashMap<>();
            all.put("resource", resource); all.put("issuer", issuer); all.put("ask", ask); all.put("token", token); if (end != null) all.put("end", end); all.put("app", app); all.put("rights", rights);
            return Json.write(all);
        }
        static Place read(String kept) throws SignIn.Failed {
            Map<String, Object> all; try { all = Json.object(kept); } catch (RuntimeException bad) { throw wrong(); }
            String app = Json.text(all, "app"); if (app == null || app.isEmpty()) throw wrong();
            String end = Json.text(all, "end");
            return new Place(secure(Json.text(all, "resource")).toString(), secure(Json.text(all, "issuer")).toString(), secure(Json.text(all, "ask")).toString(), secure(Json.text(all, "token")).toString(), null, end == null ? null : secure(end).toString(), app, words(all.get("rights")));
        }
    }
    static final class Start {
        final Place place; final String address, back; private final String state, proof; private final long since; private boolean used;
        private Start(Place place, String address, String back, String state, String proof, long since) { this.place = place; this.address = address; this.back = back; this.state = state; this.proof = proof; this.since = since; }
        /** Whether [address] is the answer to this sign-in. Any app can send one, so everything else is passed over in silence. */
        boolean fits(String address) { return address != null && address.length() <= MAX_TOKEN && address.startsWith(back + "?") && Arrays.asList(address.substring(back.length() + 1).split("&")).contains("state=" + state); }
    }
    /** [stay] is empty when the server gives none: then the person signs in again after [until]. */
    static final class Pass {
        final String access, stay; final long until;
        Pass(String access, String stay, long until) { this.access = access; this.stay = stay; this.until = until; }
        boolean fresh(long now) { return until == 0 || now < until - 20_000; }
        @Override public String toString() { return "Pass"; }
    }

    /** A sign-in as it is kept, sealed: where it is for, and what opens it. */
    static final class Kept { final Place place; final Pass pass; private Kept(Place place, Pass pass) { this.place = place; this.pass = pass; } @Override public String toString() { return "Kept"; } }
    static String keep(Place place, Pass pass) {
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("place", place.write()); all.put("access", pass.access); all.put("stay", pass.stay); all.put("until", String.valueOf(pass.until));
        return Json.write(all);
    }
    static Kept kept(String sealed) throws SignIn.Failed {
        try {
            Map<String, Object> all = Json.object(sealed);
            String access = Json.text(all, "access"), stay = Json.text(all, "stay"), until = Json.text(all, "until");
            if (access == null || access.isEmpty() || stay == null || until == null) throw wrong();
            return new Kept(Place.read(Json.text(all, "place")), new Pass(access, stay, Long.parseLong(until)));
        } catch (SignIn.Failed failed) { throw failed; } catch (RuntimeException bad) { throw wrong(); }
    }

    private final Net net; private final SecureRandom random;
    ToolSignIn(Net net, SecureRandom random) { this.net = net; this.random = random; }

    private static SignIn.Failed wrong() { return new SignIn.Failed(SignIn.Why.WRONG, "The sign-in is set up in a way that is not safe"); }
    private static URI secure(String address) throws SignIn.Failed {
        try {
            URI one = new URI(address == null || address.length() > 2_000 ? "" : address);
            if ("https".equals(one.getScheme()) && one.getHost() != null && one.getRawUserInfo() == null && one.getRawFragment() == null) return one;
        } catch (URISyntaxException ignored) { }
        throw wrong();
    }
    private static int port(URI one) { return one.getPort() < 0 ? 443 : one.getPort(); }
    private static boolean same(URI one, URI two) { return one.getHost().equalsIgnoreCase(two.getHost()) && port(one) == port(two); }
    private static String path(URI one) { String path = one.getRawPath() == null ? "" : one.getRawPath(); return path.endsWith("/") ? path.substring(0, path.length() - 1) : path; }
    private static String bare(String issuer) { return issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer; }
    private static List<String> words(Object value) {
        List<String> all = new ArrayList<>();
        if (value instanceof List) for (Object one : (List<?>) value) if (one instanceof String && ((String) one).matches("[!#-\\[\\]-~]{1,200}") && !all.contains(one) && all.size() < MAX_RIGHTS) all.add((String) one);
        return all;
    }
    private SignIn.Reply ask(String address, Map<String, String> form, String json) throws SignIn.Failed {
        try {
            SignIn.Reply reply = net.ask(address, form, json);
            if (reply.code >= 500 || reply.code == 429) throw new SignIn.Failed(SignIn.Why.LATER, "The sign-in does not answer now");
            if (reply.body == null || reply.body.length() > MAX) throw wrong();
            return reply;
        } catch (IOException nobody) { throw new SignIn.Failed(SignIn.Why.LATER, "The sign-in cannot be reached"); }
    }
    private static Map<String, Object> read(SignIn.Reply reply) throws SignIn.Failed { try { return Json.object(reply.body); } catch (RuntimeException bad) { throw wrong(); } }

    // ---------------------------------------------------------------- Where

    /** The address in a refusal of a tool server, `WWW-Authenticate: Bearer resource_metadata="…"`, or null. */
    static String hinted(String header) {
        if (header == null || header.length() > 8_000) return null;
        java.util.regex.Matcher at = java.util.regex.Pattern.compile("(?i)\\bresource_metadata\\s*=\\s*\"([^\"\\\\]{1,2000})\"").matcher(header);
        return at.find() ? at.group(1) : null;
    }

    /**
     * Asks the tool server at [server] whom it believes, and them where to go. [hint] is what [hinted] found. [app] is the
     * name that a service gave to this app, or null when the app may give its own.
     */
    Place find(String server, String hint, String app) throws SignIn.Failed {
        URI home = secure(server);
        List<String> places = new ArrayList<>();
        // A server can only speak for itself: a hint that leads to another host is passed over.
        if (hint != null) try { URI said = secure(hint); if (same(home, said)) places.add(said.toString()); } catch (SignIn.Failed ignored) { }
        String base = "https://" + home.getRawAuthority() + "/.well-known/oauth-protected-resource";
        if (!path(home).isEmpty()) places.add(base + path(home));
        places.add(base);
        Map<String, Object> said = null;
        for (String one : new java.util.LinkedHashSet<>(places)) { SignIn.Reply reply = ask(one, null, null); if (reply.code == 200) { said = read(reply); break; } }
        if (said == null) throw new SignIn.Failed(SignIn.Why.NONE, "This server has no sign-in");
        URI resource = secure(Json.text(said, "resource"));
        // Otherwise a server could have a pass made out for somebody else's server, and get it from this app.
        if (!same(home, resource) || !(path(home) + "/").startsWith(path(resource) + "/")) throw wrong();
        List<String> whom = words(said.get("authorization_servers"));
        if (whom.isEmpty()) throw wrong();
        URI issuer = secure(whom.get(0));
        if (issuer.getRawQuery() != null) throw wrong();
        String host = "https://" + issuer.getRawAuthority(), at = path(issuer);
        Map<String, Object> its = null;
        for (String one : at.isEmpty() ? new String[]{host + "/.well-known/oauth-authorization-server", host + "/.well-known/openid-configuration"}
                : new String[]{host + "/.well-known/oauth-authorization-server" + at, host + "/.well-known/openid-configuration" + at, host + at + "/.well-known/openid-configuration"}) {
            SignIn.Reply reply = ask(one, null, null); if (reply.code == 200) { its = read(reply); break; }
        }
        String named = its == null ? null : Json.text(its, "issuer");
        // Google names itself with a slash at the end in one place and without in the other.
        if (named == null || !bare(whom.get(0)).equals(bare(named))) throw wrong();
        if (!words(its.get("code_challenge_methods_supported")).contains("S256")) throw wrong();
        String ask = secure(Json.text(its, "authorization_endpoint")).toString(), token = secure(Json.text(its, "token_endpoint")).toString(), register = Json.text(its, "registration_endpoint"), end = Json.text(its, "revocation_endpoint");
        List<String> rights = words(said.get("scopes_supported"));
        // Some services keep a person signed in only when they are asked to.
        if (words(its.get("scopes_supported")).contains("offline_access") && !rights.contains("offline_access")) rights.add("offline_access");
        return new Place(resource.toString(), named, ask, token, register == null ? null : secure(register).toString(), end == null ? null : secure(end).toString(), app, rights);
    }

    /** Gives this app's name to a sign-in that takes new apps. NONE when it does not: then the person needs a name from the service. */
    Place introduce(Place place, String back) throws SignIn.Failed {
        if (place.app != null) return place;
        if (place.register == null) throw new SignIn.Failed(SignIn.Why.NONE, "This service has to know the app first");
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("client_name", NAME); who.put("redirect_uris", Collections.singletonList(back)); who.put("grant_types", Arrays.asList("authorization_code", "refresh_token"));
        who.put("response_types", Collections.singletonList("code")); who.put("token_endpoint_auth_method", "none"); who.put("application_type", "native");
        if (!place.rights.isEmpty()) who.put("scope", String.join(" ", place.rights));
        SignIn.Reply reply = ask(place.register, null, Json.write(who));
        if (reply.code != 201 && reply.code != 200) throw new SignIn.Failed(SignIn.Why.NOT_ALLOWED, "This service does not take new apps");
        Map<String, Object> said = read(reply);
        String app = Json.text(said, "client_id");
        if (app == null || !app.matches("[ -~]{1,2000}")) throw wrong();
        Object backs = said.get("redirect_uris");
        if (backs instanceof List && !((List<?>) backs).contains(back)) throw wrong();
        // An app on a phone cannot keep a secret, so one that needs a secret is not used.
        String how = Json.text(said, "token_endpoint_auth_method");
        if (how != null && !how.equals("none")) throw new SignIn.Failed(SignIn.Why.NOT_ALLOWED, "This service does not take apps on phones");
        return place.as(app);
    }

    // ---------------------------------------------------------------- Signing in

    private String fresh() { byte[] it = new byte[32]; random.nextBytes(it); return Base64.getUrlEncoder().withoutPadding().encodeToString(it); }
    private static String code(String text) { try { return URLEncoder.encode(text, "UTF-8").replace("+", "%20"); } catch (UnsupportedEncodingException never) { throw new IllegalStateException(never); } }

    /** [another] asks who it is even when the browser remembers somebody, for a second account of the same service. */
    Start start(Place place, String back, boolean another, long now) {
        String state = fresh(), proof = fresh() + fresh();
        Map<String, String> of = new LinkedHashMap<>();
        of.put("response_type", "code"); of.put("client_id", place.app); of.put("redirect_uri", back); of.put("state", state);
        of.put("code_challenge", SignIn.challenge(proof)); of.put("code_challenge_method", "S256"); of.put("resource", place.resource);
        if (!place.rights.isEmpty()) of.put("scope", String.join(" ", place.rights));
        if (another) of.put("prompt", "select_account");
        StringBuilder out = new StringBuilder(place.ask).append(place.ask.indexOf('?') < 0 ? "?" : "&"); boolean first = true;
        for (Map.Entry<String, String> one : of.entrySet()) { out.append(first ? "" : "&").append(code(one.getKey())).append('=').append(code(one.getValue())); first = false; }
        return new Start(place, out.toString(), back, state, proof, now);
    }

    Pass finish(Start start, String address, long now) throws SignIn.Failed {
        if (address == null || !address.startsWith(start.back + "?") || address.length() > MAX_TOKEN) throw wrong();
        Map<String, String> said = new LinkedHashMap<>();
        for (String part : address.substring(start.back.length() + 1).split("&")) {
            int at = part.indexOf('='); if (at <= 0) continue;
            try { if (said.put(URLDecoder.decode(part.substring(0, at), "UTF-8"), URLDecoder.decode(part.substring(at + 1), "UTF-8")) != null) throw wrong(); } catch (UnsupportedEncodingException | IllegalArgumentException bad) { throw wrong(); }
        }
        synchronized (start) {
            String state = said.get("state");
            // A wrong answer from elsewhere does not use up the real one.
            if (start.used || state == null || !MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8), start.state.getBytes(StandardCharsets.UTF_8))) throw wrong();
            start.used = true;
        }
        if (said.containsKey("iss") && !bare(start.place.issuer).equals(bare(said.get("iss")))) throw wrong();
        if (now - start.since > SignIn.PATIENCE) throw new SignIn.Failed(SignIn.Why.AGAIN, "That took too long");
        String error = said.get("error"), code = said.get("code");
        if (error != null) throw new SignIn.Failed(error.equals("access_denied") ? SignIn.Why.STOPPED : error.equals("temporarily_unavailable") || error.equals("server_error") ? SignIn.Why.LATER : SignIn.Why.NOT_ALLOWED, "The service did not sign you in");
        if (code == null || code.isEmpty()) throw wrong();
        Map<String, String> of = new LinkedHashMap<>();
        of.put("grant_type", "authorization_code"); of.put("code", code); of.put("redirect_uri", start.back); of.put("client_id", start.place.app); of.put("code_verifier", start.proof); of.put("resource", start.place.resource);
        return pass(ask(start.place.token, of, null), "", now);
    }

    /** Without the browser. What stays may be replaced each time, so the new one has to be saved before it is used. */
    Pass again(Place place, Pass before, long now) throws SignIn.Failed {
        if (before.stay.isEmpty()) throw new SignIn.Failed(SignIn.Why.AGAIN, "Sign in again");
        Map<String, String> of = new LinkedHashMap<>();
        of.put("grant_type", "refresh_token"); of.put("refresh_token", before.stay); of.put("client_id", place.app); of.put("resource", place.resource);
        return pass(ask(place.token, of, null), before.stay, now);
    }

    /** Ends it at the service too. Removing the account from this phone never waits for that. */
    boolean end(Place place, Pass pass) {
        if (place.end == null) return false;
        Map<String, String> of = new LinkedHashMap<>();
        of.put("token", pass.stay.isEmpty() ? pass.access : pass.stay); of.put("token_type_hint", pass.stay.isEmpty() ? "access_token" : "refresh_token"); of.put("client_id", place.app);
        try { return ask(place.end, of, null).code == 200; } catch (SignIn.Failed nobody) { return false; }
    }

    private static String token(Map<String, Object> said, String name) throws SignIn.Failed {
        String one = Json.text(said, name);
        if (one == null || !one.matches("[!-~]{1," + MAX_TOKEN + "}")) throw wrong();
        return one;
    }
    private static Pass pass(SignIn.Reply reply, String before, long now) throws SignIn.Failed {
        if (reply.code != 200) {
            String error; try { error = Json.text(Json.object(reply.body), "error"); } catch (RuntimeException words) { error = null; }
            throw new SignIn.Failed("invalid_grant".equals(error) || "invalid_client".equals(error) ? SignIn.Why.AGAIN : SignIn.Why.NOT_ALLOWED, "The service refused the app");
        }
        Map<String, Object> said = read(reply);
        String type = Json.text(said, "token_type");
        if (type == null || !type.equalsIgnoreCase("bearer")) throw wrong();
        long lasts = 0;
        if (said.get("expires_in") != null) try { lasts = (long) Double.parseDouble(String.valueOf(said.get("expires_in"))); if (lasts < 1 || lasts > 400L * 24 * 3_600) throw wrong(); } catch (NumberFormatException bad) { throw wrong(); }
        return new Pass(token(said, "access_token"), said.get("refresh_token") == null ? before : token(said, "refresh_token"), lasts == 0 ? 0 : now + lasts * 1_000);
    }
}
