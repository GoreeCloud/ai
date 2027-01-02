package com.goreecloud.ai.preview;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The services this app knows by name. A person can have several accounts of one. Which service an account belongs to is
 * read from its address, never from its name, so a server cannot call itself something else.
 */
enum ToolService {
    /** Its entrance for this app is on the person's own AI server, so its address comes from the account. See [mesh]. */
    MESH("GoreeCloud Mesh", null, true, null, Way.OWN, "Your servers, Drive, websites and more"),
    COMMANDER("GoreeCloud Commander", null, true, null, Way.NOT_YET, "Comes with GoreeCloud Mesh"),
    WORK("GoreeCloud Work", null, true, null, Way.NOT_YET, "Its server is not ready yet"),
    DESKTOP("Remote Desktop Commander", "https://mcp.desktopcommander.app/mcp", false, "mcp.desktopcommander.app", Way.SIGN_IN, "Files and commands on your computers"),
    GMAIL("Gmail", "https://gmailmcp.googleapis.com/mcp/v1", false, "gmailmcp.googleapis.com", Way.NAMED, "Reads, sorts and writes mail"),
    GITHUB("GitHub", "https://api.githubcopilot.com/mcp/", false, "api.githubcopilot.com", Way.KEY, "Code, issues and pull requests"),
    CLOUDFLARE("Cloudflare Pages", "https://mcp.cloudflare.com/mcp", false, "mcp.cloudflare.com", Way.SIGN_IN, "Your websites and their addresses");

    /** SIGN_IN: in the browser. NAMED: the same, after the service was told about this app once. OWN: the same, with GoreeCloud Identity. KEY: with an access key. */
    enum Way { SIGN_IN, NAMED, OWN, KEY, NOT_YET }

    /** The name GoreeCloud Identity has for this app at Mesh. It opens only what looks things up. */
    static final String MESH_APP = "aimesh-android";

    /** The longest name an account may have: with the name of its service it has to fit a stored connection. */
    static final int MAX_ACCOUNT = 28;

    final String label, endpoint, about; final boolean own; final Way way; private final String host;
    ToolService(String label, String endpoint, boolean own, String host, Way way, String about) { this.label = label; this.endpoint = endpoint; this.own = own; this.host = host; this.way = way; this.about = about; }

    /** Who asks for the password. */
    String signer() { switch (this) { case DESKTOP: return "Desktop Commander"; case GMAIL: return "Google"; case CLOUDFLARE: return "Cloudflare"; case MESH: return "GoreeCloud"; default: return label; } }

    /** Where Mesh's entrance is for an account on [server], such as https://ai.example.home. Null for an account that lives only on this phone. */
    static String mesh(String server) { return server == null || server.isEmpty() ? null : server + "/mesh/mcp"; }

    /** Null for a server that the person added by its address. Only the account's own [server] can be Mesh. */
    static ToolService of(String endpoint, String server) {
        if (endpoint != null && endpoint.equals(mesh(server))) return MESH;
        return of(endpoint);
    }
    static ToolService of(String endpoint) {
        String at; try { at = URI.create(endpoint).getHost(); } catch (RuntimeException odd) { return null; }
        if (at != null) for (ToolService one : values()) if (at.toLowerCase(Locale.ROOT).equals(one.host)) return one;
        return null;
    }

    /** True when this service is at another address now than the one that was kept. Then only a new sign-in helps. */
    boolean moved(String kept) { return way == Way.SIGN_IN && !endpoint.equals(kept); }

    /** How an account is kept: "Gmail Family". Two services can both have an account called Work. */
    String kept(String account) {
        // There is one Mesh for one account of this app, so it needs no name.
        if (this == MESH) return label;
        String name = account == null ? "" : account.trim().replaceAll(" +", " ");
        if (name.isEmpty() || name.length() > MAX_ACCOUNT) throw new IllegalArgumentException("Give the account a short name");
        if (!name.matches("[A-Za-z0-9 ._-]+")) throw new IllegalArgumentException("Use letters without accents, numbers, spaces, dots and dashes for the name");
        return McpDefinitionStore.label(label + " " + name);
    }
    /** What the person called it. */
    String account(String kept) { return kept.startsWith(label + " ") ? kept.substring(label.length() + 1) : kept; }

    /** The rights to ask for. Cloudflare suggests only to look at who somebody is, and that opens no website. */
    List<String> rights(List<String> suggested) {
        if (this == CLOUDFLARE) {
            // What is needed for websites and their addresses, and nothing else of the 400 rights there. Cloudflare shows them before anything opens.
            java.util.LinkedHashSet<String> needed = new java.util.LinkedHashSet<>(suggested);
            needed.addAll(java.util.Arrays.asList("page.read", "page.write", "zone.read", "dns.read"));
            return Collections.unmodifiableList(new ArrayList<>(needed));
        }
        if (this != GMAIL) return suggested;
        List<String> all = new ArrayList<>(suggested);
        // Google gives lasting access to an app on a phone without this word, and refuses it.
        all.remove("offline_access");
        return Collections.unmodifiableList(all);
    }
}
