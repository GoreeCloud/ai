package com.goreecloud.ai.preview;
import org.junit.Test;
import static org.junit.Assert.*;
public class WorkspaceRulesTest {
    @Test public void nameAndColorNormalize() {
        assertEquals("Research",WorkspaceRules.name(" Research "));
        assertEquals("#AABBCC",WorkspaceRules.color("#aabbcc"));
    }
    @Test public void allCatalogValuesAccepted() {
        for(String g:WorkspaceRules.GLYPHS) assertEquals(g,WorkspaceRules.glyph(g));
        for(String t:WorkspaceRules.THEMES) assertEquals(t,WorkspaceRules.theme(t));
    }
    @Test public void multibyteBound() {
        assertEquals("😀",WorkspaceRules.text("😀",4,true));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.text("😀",3,true));
    }
    @Test public void badInputsDenied() {
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.name(" "));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.name("a\nb"));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.color("#123"));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.glyph("external"));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.theme("unknown"));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.text("a\0b",32,true));
        assertThrows(IllegalArgumentException.class,()->WorkspaceRules.text("\uD800",32,true));
    }
}
