package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.net.URLDecoder;
import org.junit.Test;

public class ProblemReportTest {
    private static ProblemReport report(String happened) { return new ProblemReport(happened, "", "", null); }

    @Test public void onlyWhatWasAnsweredIsInTheReport() {
        ProblemReport all = new ProblemReport(" The answer stopped. ", "Switched apps.", "The whole answer.", "GoreeCloud AI 0.1.25, build 26");
        assertEquals("What happened\nThe answer stopped.\n\nBefore that\nSwitched apps.\n\nExpected\nThe whole answer.\n\nTechnical details\nGoreeCloud AI 0.1.25, build 26", all.text());
        assertEquals("What happened\nIt closed.", report("It closed.").text());
        assertFalse(all.covered);
    }

    @Test public void keysAndAddressesAreLeftOut() {
        // Made up here from plain parts, so that no file ever holds something that looks like a real key.
        String fake = "example1".repeat(5);
        String[] secrets = {"sk-or-v1-" + fake, "Bearer " + "not.a.key", "gcai_" + fake, fake,
            "someone@example.org", "192.168.1.20", "http://10.0.0.5:8480", "fd00:0:0:0:0:1:2:3"};
        for (String secret : secrets) {
            ProblemReport one = new ProblemReport("It says " + secret + " and stops", "I typed " + secret, secret, null);
            String bare = secret.replace("http://", "").replace("Bearer ", "");
            assertFalse(secret, one.text().contains(bare)); assertFalse(secret, one.link().contains(bare)); assertFalse(secret, one.title().contains(bare));
            assertTrue(secret, one.covered); assertTrue(one.text().contains("and stops"));
        }
    }

    @Test public void ordinaryWordsStay() {
        for (String words : new String[]{"Version 0.1.25-dev at 7:02 AM on 12/26/2026", "Donaudampfschifffahrtsgesellschaftskapitän", "I paid $0.50 for 3,000 words in chat 12",
            "See https://github.com/GoreeCloud/ai/issues/160", "a-very-long-hyphenated-sort-of-expression", "2026-12-26 02:31:22"}) {
            assertEquals(words, ProblemReport.cover(words)); assertFalse(words, report(words).covered);
        }
    }

    @Test public void theSubjectIsOneShortLine() {
        assertEquals("First line", report("First line\nSecond line").title());
        String title = report("The answer stopped in the middle of a recipe for dinner and then the whole page went white again").title();
        assertTrue(title, title.length() <= 73 && title.endsWith("…") && !title.contains("  "));
        assertTrue(report("x".repeat(200)).title().length() <= 73);
    }

    @Test public void theLinkCarriesTheWholeReportAndCallsNobody() throws Exception {
        ProblemReport one = new ProblemReport("50% & more: ä #1 @home?", "a+b=c", "", null);
        String link = one.link();
        assertTrue(link, link.startsWith("https://github.com/GoreeCloud/ai/issues/new?title=") && link.matches("[\\x21-\\x7E]+"));
        String body = URLDecoder.decode(link.substring(link.indexOf("&body=") + 6), "UTF-8");
        assertEquals("**What happened**\n50% & more: ä #1 @\u200Bhome?\n\n**Before that**\na+b=c", body);
        assertEquals(2, link.chars().filter(c -> c == '=').count());
        assertNull("too long for an address", new ProblemReport("ä".repeat(2_000), "", "", null).link());
    }

    @Test public void everyFailureHasFixedWords() {
        for (LocalTurnController.Failure one : LocalTurnController.Failure.values()) assertNotEquals(one.name(), "unknown", ProblemReport.said(one));
    }
}
