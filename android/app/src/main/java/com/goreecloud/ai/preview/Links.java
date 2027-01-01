package com.goreecloud.ai.preview;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The links of a message, and what a page says about itself. A model could write an address that carries words of the
 * chat to a stranger, so only an address that a person wrote or a tool gave is ever loaded without a tap ([given]).
 */
final class Links {
    static final int MOST = 6, MAX_PAGE = 400_000, MAX_PICTURE = 3_000_000, MAX_HOPS = 3;
    static final class Link {
        final String address, title, host;
        private Link(String address, String title, String host) { this.address = address; this.title = title; this.host = host; }
    }
    /** What a page calls itself, and the address of its picture. Either can be empty. */
    static final class About { final String title, picture; About(String title, String picture) { this.title = title; this.picture = picture; } }
    private Links() { }

    private static final Pattern FENCE = Pattern.compile("(?ms)^ {0,3}(`{3,32}|~{3,32})[^\\n]*\\n.*?(?:^ {0,3}\\1[ \\t]*$|\\z)|`[^`\\n]+`");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]\\n]{1,300})\\]\\((https?://[^\\s)]{1,2000})\\)|(?<![\\w/@.-])(https?://[^\\s<>\"'\\])}\\u00BB\\u201D]{3,2000})", Pattern.CASE_INSENSITIVE);

    static List<Link> in(String message) {
        List<Link> all = new ArrayList<>();
        if (!message.contains("://")) return all;
        StringBuilder words = new StringBuilder();
        for (MadeFile.Piece piece : MadeFile.split(message)) if (piece.file == null) words.append(piece.words).append('\n');
        Matcher found = LINK.matcher(FENCE.matcher(words).replaceAll(" "));
        Map<String, Link> once = new LinkedHashMap<>();
        while (found.find() && once.size() < MOST) {
            boolean named = found.group(2) != null;
            String address = named ? found.group(2) : found.group(3).replaceAll("[.,;:!?*_]+$", "");
            URI at = safe(address);
            if (at == null || once.containsKey(address)) continue;
            String host = at.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
            String title = named ? plain(found.group(1)) : "";
            if (title.isEmpty() || title.contains("://")) { String path = at.getPath() == null || at.getPath().equals("/") ? "" : at.getPath().replaceAll("/$", ""); title = McpTool.line(host + path, 80); }
            once.put(address, new Link(address, title, host));
        }
        all.addAll(once.values());
        return all;
    }

    /** Only addresses of the web, without a name and password in them. */
    static URI safe(String address) {
        try {
            URI at = new URI(address);
            String scheme = at.getScheme() == null ? "" : at.getScheme().toLowerCase(Locale.ROOT), host = at.getHost();
            return (scheme.equals("https") || scheme.equals("http")) && host != null && host.matches("[A-Za-z0-9.-]{1,253}") && at.getRawUserInfo() == null && at.getPort() < 65536 ? at : null;
        } catch (java.net.URISyntaxException no) { return null; }
    }

    /** Whether exactly this address stands in one of the texts: what the person wrote, or what a tool brought back. */
    static boolean given(String address, List<String> texts) {
        for (String text : texts) {
            for (int at = text.indexOf(address); at >= 0; at = text.indexOf(address, at + 1)) {
                int end = at + address.length();
                if (end == text.length() || " \n\t\r\"'<>)]}|,\\`".indexOf(text.charAt(end)) >= 0 || ".;:!?".indexOf(text.charAt(end)) >= 0 && (end + 1 == text.length() || Character.isWhitespace(text.charAt(end + 1)))) return true;
            }
        }
        return false;
    }

    /** Loaded over a checked connection only, on the usual port, from a computer that everybody can reach. */
    static boolean loads(URI at) { return at != null && "https".equalsIgnoreCase(at.getScheme()) && (at.getPort() == -1 || at.getPort() == 443) && at.getHost().indexOf('.') > 0 && !at.getHost().matches("[0-9.]+"); }
    static boolean everybodys(InetAddress one) {
        if (one.isAnyLocalAddress() || one.isLoopbackAddress() || one.isLinkLocalAddress() || one.isSiteLocalAddress() || one.isMulticastAddress()) return false;
        byte[] b = one.getAddress();
        if (b.length == 16) {
            int first = b[0] & 255;
            if (first == 0 && (b[1] & 255) == 0x64 && (b[2] & 255) == 0xFF && (b[3] & 255) == 0x9B) return b[4] == 0 && b[5] == 0 && four(b, 12);
            if (first == 0x20 && b[1] == 2) return four(b, 2);
            return (first & 0xE0) == 0x20 && !(first == 0x20 && b[1] == 1 && b[2] == 0 && b[3] == 0);
        }
        return four(b, 0);
    }
    private static boolean four(byte[] b, int from) {
        int a = b[from] & 255, c = b[from + 1] & 255, d = b[from + 2] & 255;
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && c >= 64 && c < 128 || a == 169 && c == 254 || a == 172 && c >= 16 && c < 32 || a == 192 && c == 168 || a == 192 && c == 0 && (d == 0 || d == 2)
                || a == 198 && (c == 18 || c == 19 || c == 51 && d == 100) || a == 203 && c == 0 && d == 113);
    }

    private static final Pattern META = Pattern.compile("(?is)<meta\\b([^>]{1,4000})>"), TITLE = Pattern.compile("(?is)<title[^>]*>(.{1,2000}?)</title"),
            PART = Pattern.compile("(?is)\\b(property|name|content)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    static About about(String html, URI page) {
        String title = "", picture = "";
        Matcher meta = META.matcher(html);
        while (meta.find()) {
            String name = "", said = "";
            Matcher part = PART.matcher(meta.group(1));
            while (part.find()) { String value = part.group(2) != null ? part.group(2) : part.group(3) != null ? part.group(3) : part.group(4); if (part.group(1).equalsIgnoreCase("content")) said = value; else if (name.isEmpty()) name = value.toLowerCase(Locale.ROOT); }
            if (title.isEmpty() && (name.equals("og:title") || name.equals("twitter:title"))) title = words(said);
            if (picture.isEmpty() && (name.equals("og:image") || name.equals("og:image:secure_url") || name.equals("og:image:url") || name.equals("twitter:image"))) picture = words(said);
        }
        if (title.isEmpty()) { Matcher named = TITLE.matcher(html); if (named.find()) title = words(named.group(1).replaceAll("<[^>]*>", " ")); }
        try { URI at = picture.isEmpty() ? null : page.resolve(picture.replace(" ", "%20")); picture = at != null && loads(safe(at.toString())) ? at.toString() : ""; } catch (IllegalArgumentException no) { picture = ""; }
        return new About(McpTool.line(title, 120), picture);
    }

    private static final Pattern SIGN = Pattern.compile("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|lt|gt|quot|apos|nbsp|ndash|mdash|rsquo|lsquo|rdquo|ldquo|hellip|middot);");
    private static String words(String raw) {
        Matcher sign = SIGN.matcher(raw); StringBuffer out = new StringBuffer();
        while (sign.find()) {
            String name = sign.group(1), said;
            if (name.charAt(0) == '#') { int c = name.charAt(1) == 'x' ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1)); said = Character.isValidCodePoint(c) && c >= 32 && (c < 0xD800 || c > 0xDFFF) ? new String(Character.toChars(c)) : " "; }
            else switch (name) { case "amp": said = "&"; break; case "lt": said = "<"; break; case "gt": said = ">"; break; case "quot": said = "\""; break; case "apos": said = "'"; break; case "nbsp": said = " "; break; case "ndash": said = "\u2013"; break; case "mdash": said = "\u2014"; break;
                case "rsquo": said = "\u2019"; break; case "lsquo": said = "\u2018"; break; case "rdquo": said = "\u201D"; break; case "ldquo": said = "\u201C"; break; case "hellip": said = "\u2026"; break; default: said = "\u00B7"; }
            sign.appendReplacement(out, Matcher.quoteReplacement(said));
        }
        return sign.appendTail(out).toString().replaceAll("\\s+", " ").trim();
    }
    private static String plain(String marked) { StringBuilder words = new StringBuilder(); for (InlineMarks.Span span : InlineMarks.parse(marked)) words.append(span.text); return McpTool.line(words.toString(), 120); }
}
