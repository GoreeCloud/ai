package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Pure, bounded input validation shared by native persistence and unit tests. */
final class WorkspaceRules {
    static final String[] GLYPHS = {"folder","code","book","brain","briefcase","house","flask","palette","shield","star","globe","heart"};
    static final String[] THEMES = {"system","light","dark"};
    static final int MAX_PROJECTS = 64;
    static final int MAX_DRAFTS = 128;

    static String text(String value, int maxBytes, boolean required) {
        if (value == null || value.length() > maxBytes || value.indexOf('\0') >= 0
                || value.getBytes(StandardCharsets.UTF_8).length > maxBytes
                || (required && value.trim().isEmpty())) {
            throw new IllegalArgumentException("Invalid or oversized text");
        }
        for (int i=0; i<value.length(); i++) {
            char c=value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i>=value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw new IllegalArgumentException("Invalid Unicode");
            } else if (Character.isLowSurrogate(c)
                    || (Character.isISOControl(c) && c!='\n' && c!='\t'))
                throw new IllegalArgumentException("Invalid text character");
        }
        return value;
    }
    static String name(String value) {
        String normalized=text(value,128,true).trim();
        if (normalized.contains("\n") || normalized.contains("\t"))
            throw new IllegalArgumentException("Project name must be one line");
        return normalized;
    }
    static String glyph(String value) {
        if (value == null || !ProjectIconNames.ALL.contains(value)) throw new IllegalArgumentException("Invalid glyph");
        return value;
    }
    static String theme(String value) {
        if (!Arrays.asList(THEMES).contains(value)) throw new IllegalArgumentException("Invalid theme");
        return value;
    }
    static String color(String value) {
        if (value==null || !value.matches("#[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Use #RRGGBB");
        return value.toUpperCase(Locale.ROOT);
    }
    private WorkspaceRules() {}
}
