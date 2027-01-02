package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class ProjectIconNamesTest {
    /** The names a project may store and the pictures the app can draw must never drift apart. */
    @Test public void everyAcceptedNameHasOnePicture() throws Exception {
        List<String> lines = Files.readAllLines(Paths.get("src/main/assets/project_icons.tsv"), StandardCharsets.UTF_8);
        Set<String> names = new HashSet<>();
        for (String line : lines) {
            String[] part = line.split("\t");
            assertEquals(line, 4, part.length);
            assertTrue(part[0], names.add(part[0]));
            assertFalse(part[0], part[1].trim().isEmpty() || part[2].trim().isEmpty());
            assertTrue(part[0], part[3].matches("[MLHVCSQTAZmlhvcsqtaz0-9 ,.\\-]+"));
        }
        assertEquals(1654, names.size());
        assertEquals(ProjectIconNames.ALL, names);
        for (String old : WorkspaceRules.GLYPHS) assertTrue(old, names.contains(old));
    }
}
