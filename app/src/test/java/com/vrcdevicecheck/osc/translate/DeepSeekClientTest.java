package com.vrcdevicecheck.osc.translate;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DeepSeekClientTest {

    @Test
    public void stripsQuotesCodeFenceAndPrefix() {
        assertEquals("Hello", DeepSeekClient.cleanTranslation("\"Hello\""));
        assertEquals("Hello", DeepSeekClient.cleanTranslation("“Hello”"));
        assertEquals("Hello world", DeepSeekClient.cleanTranslation("```text\nHello\nworld\n```"));
        assertEquals("Hello there", DeepSeekClient.cleanTranslation("Translation: Hello there"));
        assertEquals("Hello", DeepSeekClient.cleanTranslation("  English：  Hello \n"));
    }

    @Test
    public void systemPromptContainsTargetAndOnlyOutputRule() {
        String p = DeepSeekClient.buildSystemPrompt("zh", "en", true);
        assertTrue(p.contains("Translate the user's message into English"));
        assertTrue(p.contains("Output ONLY the translation"));
        assertTrue(p.contains("Simplified Chinese"));
        assertTrue(p.contains("VRChat chat"));
    }

    @Test
    public void systemPromptForReverseMentionsGameAudioAndAutoSourceOmitsLikelyLine() {
        String p = DeepSeekClient.buildSystemPrompt("auto", "zh", false);
        assertTrue(p.contains("Translate the user's message into Simplified Chinese"));
        assertTrue(p.contains("game voice chat"));
        assertTrue(p.contains("speech recognition transcript"));
        assertFalse(p.contains("language is likely"));
    }

    @Test
    public void errorKindsHaveNames() {
        assertEquals("NO_KEY", DeepSeekClient.kindName(DeepSeekClient.ERR_NO_KEY));
        assertEquals("AUTH", DeepSeekClient.kindName(DeepSeekClient.ERR_AUTH));
        assertEquals("UNKNOWN", DeepSeekClient.kindName(DeepSeekClient.ERR_UNKNOWN));
    }
}
