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
