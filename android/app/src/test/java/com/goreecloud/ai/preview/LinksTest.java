package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** Links in messages: found, named honestly, and never loaded when a model may have made them up. */
public class LinksTest {
    @Test public void linksAreFoundOnceAndNamed() {
        List<Links.Link> all = Links.in("See [Children\u2019s **museum**](https://www.museum.example/visit?day=6) and https://aquarium.example/, or (https://pool.example/family). Again: https://aquarium.example/ and https://museum.example.");
        assertEquals(4, all.size());
        assertEquals("Children\u2019s museum", all.get(0).title); assertEquals("museum.example", all.get(0).host); assertEquals("https://www.museum.example/visit?day=6", all.get(0).address);
        assertEquals("aquarium.example", all.get(1).title); assertEquals("https://pool.example/family", all.get(2).address); assertEquals("pool.example/family", all.get(2).title); assertEquals("https://museum.example", all.get(3).address);
    }

    @Test public void codeFilesAndOddAddressesAreNotLinks() {
        for (String no : new String[]{"```sh\ncurl https://a.example\n```", "`https://a.example`", "````docx A\nhttps://a.example\n````", "ftp://a.example/x", "javascript://a.example", "https://user@a.example/", "https://", "no link", "[x](file:///etc/hosts)", "mail@https.example"}) assertTrue(no, Links.in(no).isEmpty());
        StringBuilder many = new StringBuilder(); for (int i = 0; i < 40; i++) many.append("https://a").append(i).append(".example "); assertEquals(Links.MOST, Links.in(many.toString()).size());
        assertEquals("a name that is another address does not stand", "evil.example", Links.in("[https://bank.example](https://evil.example)").get(0).title);
    }

    @Test public void onlyAnAddressThatWasGivenIsLoaded() {
        List<String> said = Arrays.asList("What about https://pool.example/family?", "{\"url\":\"https://museum.example/a\"}", "See https://b.example.");
        for (String yes : new String[]{"https://pool.example/family", "https://museum.example/a", "https://b.example"}) assertTrue(yes, Links.given(yes, said));
        for (String no : new String[]{"https://pool.example/fam", "https://pool.example/family?name=alex", "https://pool.example", "https://museum.example/a/b", "https://c.example"}) assertFalse(no, Links.given(no, said));
        assertFalse(Links.given("https://a.example", Collections.<String>emptyList()));
        for (String yes : new String[]{"https://a.example/x", "https://a.example:443/"}) assertTrue(yes, Links.loads(Links.safe(yes)));
        for (String no : new String[]{"http://a.example/x", "https://a.example:8443/", "https://localhost/", "https://192.168.1.1/", "https://server/", "nonsense"}) assertFalse(no, Links.loads(Links.safe(no)));
    }

    @Test public void homesAndServersAtHomeAreLeftAlone() throws Exception {
        for (String no : new String[]{"127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.9.9", "192.168.0.10", "169.254.1.1", "100.64.0.1", "100.127.9.9", "0.0.0.0", "224.0.0.1", "255.255.255.255", "198.18.0.1", "192.0.2.1", "::1", "::", "fe80::1", "fc00::1", "fd12::1", "ff02::1", "::ffff:10.0.0.1", "64:ff9b::a00:1", "2002:c0a8:101::", "2001::1"}) assertFalse(no, Links.everybodys(InetAddress.getByName(no)));
        for (String yes : new String[]{"8.8.8.8", "100.63.0.1", "100.128.0.1", "172.32.0.1", "192.0.3.1", "2606:4700::1", "64:ff9b::808:808"}) assertTrue(yes, Links.everybodys(InetAddress.getByName(yes)));
    }

    @Test public void aPageSaysItsNameAndPicture() {
        URI at = URI.create("https://museum.example/visit/");
        Links.About one = Links.about("<html><head><title>Long | name</title><meta content='Kids &amp; rain &#8211; Saturday' property=\"og:title\"><meta property=og:image content=\"../a b.jpg?x=1&amp;y=2\"></head>", at);
        assertEquals("Kids & rain \u2013 Saturday", one.title); assertEquals("https://museum.example/a%20b.jpg?x=1&y=2", one.picture);
        Links.About plain = Links.about("<TITLE>\n Only\u202E this\n</TITLE>", at); assertEquals("Only this", plain.title.replaceAll("\\s+", " ")); assertEquals("", plain.picture);
        for (String bad : new String[]{"http://a.example/x.jpg", "https://192.168.0.1/x.jpg", "data:image/png;base64,AAAA", "javascript:alert(1)", "file:///x", "https://user@a.example/x.jpg", "http://%zz"}) assertEquals(bad, "", Links.about("<meta property=\"og:image\" content=\"" + bad + "\">", at).picture);
        assertEquals("", Links.about("", at).title); assertEquals("&unknown; A", Links.about("<title>&unknown; &#65;</title>", at).title);
        StringBuilder long1 = new StringBuilder("<meta "); for (int i = 0; i < 40_000; i++) long1.append("name=\"x\" "); long before = System.nanoTime(); Links.about(long1.toString(), at); assertTrue((System.nanoTime() - before) / 1_000_000 < 3_000);
    }
}
