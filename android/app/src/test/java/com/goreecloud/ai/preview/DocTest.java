package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.Test;

public class DocTest {
    @Test public void readsWhatPeopleAndModelsWrite() {
        List<Doc.Block> blocks = Doc.read("# Tile order\n\nFor the wall.\nMore words.\n\n### Before\n- [x] Measure\n- [ ] Choose\n  - White\n1. One\n2) Two\n\n| Item | Cost |\n|:--|--:|\n| Blue \\| wall | $392 |\n| Extra |\n\n> Quote\n> goes on\n\n---\n```js\nlet a = 1;\n\n# not a heading\n```\nEnd");
        Doc.Kind[] kinds = {Doc.Kind.BIG, Doc.Kind.TEXT, Doc.Kind.SMALL, Doc.Kind.DONE, Doc.Kind.TODO, Doc.Kind.BULLET, Doc.Kind.NUMBER, Doc.Kind.NUMBER, Doc.Kind.TABLE, Doc.Kind.QUOTE, Doc.Kind.LINE, Doc.Kind.CODE, Doc.Kind.TEXT};
        assertEquals(kinds.length, blocks.size());
        for (int i = 0; i < kinds.length; i++) assertEquals("" + i, kinds[i], blocks.get(i).kind);
        assertEquals("For the wall. More words.", blocks.get(1).text);
        assertEquals(1, blocks.get(5).level);
        assertEquals("Blue | wall", blocks.get(8).rows.get(1).get(0)); assertEquals("", blocks.get(8).rows.get(2).get(1));
        assertEquals("Quote goes on", blocks.get(9).text);
        assertEquals("let a = 1;\n\n# not a heading", blocks.get(11).text);
        assertEquals(blocks, Doc.read(Doc.write(blocks)));
        assertTrue(Doc.write(blocks).contains("1. One\n2. Two"));
        for (String heading : new String[]{"C#", "Issue #", "Issue ##"}) assertEquals(heading, Doc.read(Doc.write(Arrays.asList(Doc.Block.of(Doc.Kind.BIG, heading)))).get(0).text);
    }

    @Test public void nothingTypedIsEverLost() {
        String[] words = {"a", "# b", "- c", "1. d", "> e", "| f", "**g** h", "\\i", "```", "---", "x  y", "* ", "#", "é“”", "2) z", "~~~", "[ ] k", "+ m", "___", "\\\\n"};
        Random random = new Random(7);
        for (int round = 0; round < 3_000; round++) {
            List<Doc.Block> made = new ArrayList<>();
            for (int i = random.nextInt(6); i >= 0; i--) {
                Doc.Kind kind = Doc.Kind.values()[random.nextInt(Doc.Kind.values().length)];
                String text = words[random.nextInt(words.length)].trim();
                if (kind == Doc.Kind.TABLE) made.add(Doc.table(Arrays.asList(Arrays.asList(text, "b"), Arrays.asList("c", words[random.nextInt(words.length)].trim()))));
                else if (kind == Doc.Kind.LINE) made.add(Doc.Block.of(kind, ""));
                else if (kind == Doc.Kind.TEXT) made.add(Doc.Block.of(kind, text));
                else if (kind == Doc.Kind.CODE) made.add(Doc.Block.of(kind, "a\n" + text.replace("~~~", "").replace("```", "")));
                else made.add(Doc.Block.of(kind, ("w " + text).trim()));
            }
            String once = Doc.write(made), twice = Doc.write(Doc.read(once));
            assertEquals(once, twice);
            StringBuilder before = new StringBuilder(), after = new StringBuilder();
            for (Doc.Block one : made) before.append(one.kind).append(one.text.trim()).append(one.rows);
            for (Doc.Block one : Doc.read(once)) after.append(one.kind).append(one.text.trim()).append(one.rows);
            assertEquals(once, before.toString().replaceAll("\\s+", " "), after.toString().replaceAll("\\s+", " "));
        }
        StringBuilder many = new StringBuilder(); for (int i = 0; i < 3_000; i++) many.append("- item ").append(i).append('\n');
        List<Doc.Block> cut = Doc.read(many.toString());
        assertEquals(Doc.MAX_BLOCKS, cut.size()); assertTrue(cut.get(cut.size() - 1).text.contains("item 2999"));
    }

    @Test public void answersBecomeDocuments() {
        Doc.Draft draft = Doc.answer("```markdown\n# New title\n\nWords\n```", "Old");
        assertEquals("New title", draft.title); assertEquals("Words", draft.body);
        assertEquals("Old", Doc.answer("Just words", "Old").title);
        assertEquals("", Doc.answer("# Only title", "Old").body);
        assertEquals("Hi\n\n*(An interactive tool is in the chat.)*\n\nBye", Doc.kept("Hi\n\n```iui\nx\n```\n\nBye", "Chat").body);
        assertEquals("Untitled document", Doc.title(" \n "));
        assertTrue(Doc.GUIDE.length() < OpenRouterRequest.MAX_GUIDE_BYTES);
    }
}
