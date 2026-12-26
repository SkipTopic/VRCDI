package com.vrcdevicecheck.osc.osc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChatboxFormatterTest {

    @Test
    public void translationOnlyKeepsShortText() {
        assertEquals("Hello there", ChatboxFormatter.format("你好", "Hello there", false));
    }

    @Test
    public void bilingualPutsSourceFirstThenTranslation() {
        assertEquals("你好\nHello", ChatboxFormatter.format("你好", "Hello", true));
    }

    @Test
    public void bilingualReservesRoomByShorteningSource() {
        StringBuilder src = new StringBuilder();
        for (int i = 0; i < 120; i++) src.append('中');
        StringBuilder trans = new StringBuilder();
        for (int i = 0; i < 80; i++) trans.append('a');

        String out = ChatboxFormatter.format(src.toString(), trans.toString(), true);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
        assertTrue(out.contains("\n"));
        assertTrue(out.endsWith(trans.toString()));
        assertTrue(out.startsWith("中"));
    }

    @Test
    public void bilingualDropsSourceWhenOnlyTinyRoomIsLeft() {
        StringBuilder trans = new StringBuilder();
        for (int i = 0; i < 138; i++) trans.append('b');
        String out = ChatboxFormatter.format("这是一段很长的中文原文需要被放弃", trans.toString(), true);
        assertEquals(trans.toString(), out);
        assertFalse(out.contains("\n"));
    }

    @Test
    public void tooLongTranslationIsTruncatedAtWordBoundaryWithEllipsis() {
        StringBuilder trans = new StringBuilder();
        for (int i = 0; i < 40; i++) trans.append("word ");
        String out = ChatboxFormatter.format("原文", trans.toString(), false);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
        assertTrue(out.endsWith("…"));
        assertTrue(out.startsWith("word "));
    }

    @Test
    public void emptyTranslationFallsBackToSource() {
        assertEquals("原文", ChatboxFormatter.format("原文", "", true));
        assertEquals("", ChatboxFormatter.format("", "", false));
    }

    @Test
    public void multilingualPutsSourceFirstThenEachLanguageInOrder() {
        java.util.List<String> trans = new java.util.ArrayList<String>();
        trans.add("Can you hear me?");
        trans.add("もしもし、聞こえますか?");
        trans.add("안녕하세요, 제 말 들리세요?");
        trans.add("Алло, вы меня слышите?");
        String out = ChatboxFormatter.formatMultilingual("你能听到我说话吗？", trans);
        assertEquals("你能听到我说话吗？\nCan you hear me?\nもしもし、聞こえますか?\n안녕하세요, 제 말 들리세요?\nАлло, вы меня слышите?", out);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
    }

    @Test
    public void multilingualRespectsOnlySelectedLanguages() {
        java.util.List<String> trans = new java.util.ArrayList<String>();
        trans.add("Hello");
        trans.add("こんにちは");
        String out = ChatboxFormatter.formatMultilingual("你好", trans);
        assertEquals("你好\nHello\nこんにちは", out);
    }

    @Test
    public void multilingualTruncatesFairlyWithinLimitAndKeepsAllLines() {
        StringBuilder src = new StringBuilder();
        for (int i = 0; i < 60; i++) src.append('中');
        java.util.List<String> trans = new java.util.ArrayList<String>();
        StringBuilder en = new StringBuilder();
        for (int i = 0; i < 60; i++) en.append("word ");
        trans.add(en.toString());
        StringBuilder ja = new StringBuilder();
        for (int i = 0; i < 80; i++) ja.append('あ');
        trans.add(ja.toString());
        trans.add("Строка на русском языке которая тоже очень длинная и не поместится целиком в лимит");
        String out = ChatboxFormatter.formatMultilingual(src.toString(), trans);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
        String[] lines = out.split("\n", -1);
        assertEquals(4, lines.length);
        for (int i = 0; i < lines.length; i++) {
            assertFalse(lines[i].isEmpty());
        }
        assertTrue(lines[1].endsWith("…") || lines[2].endsWith("…") || lines[3].endsWith("…"));
        assertWellFormed(out);
    }

    @Test
    public void multilingualHandlesEmptyAndTooManyLines() {
        java.util.List<String> empty = new java.util.ArrayList<String>();
        assertEquals("你好", ChatboxFormatter.formatMultilingual("你好", empty));
        java.util.List<String> nine = new java.util.ArrayList<String>();
        for (int i = 0; i < 12; i++) nine.add("x" + i);
        String out = ChatboxFormatter.formatMultilingual("src", nine);
        assertEquals(ChatboxFormatter.MAX_LINES, out.split("\n", -1).length);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
    }

    @Test
    public void emojiSurrogatesAreNotSplit() {
        StringBuilder src = new StringBuilder();
        for (int i = 0; i < 20; i++) src.append("😀");
        StringBuilder trans = new StringBuilder();
        for (int i = 0; i < 160; i++) trans.append("😀");

        String out = ChatboxFormatter.format(src.toString(), trans.toString(), true);
        assertTrue(ChatboxFormatter.codePointLength(out) <= ChatboxFormatter.MAX_CHARS);
        assertWellFormed(out);
    }

    @Test
    public void collapseRemovesNewlinesAndExtraSpaces() {
        assertEquals("a b c", ChatboxFormatter.collapse("  a\n\nb\t c  "));
    }

    private static void assertWellFormed(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assertTrue(i + 1 < s.length());
                assertTrue(Character.isLowSurrogate(s.charAt(i + 1)));
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(c));
            }
        }
    }
}
