package com.vrcdevicecheck.osc.translate;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class TranslateProviderTest {

    @Test
    public void idsAreUniqueWithinEachRole() {
        Set<String> asrIds = new HashSet<>();
        for (TranslateProvider p : TranslateProvider.ASR) {
            assertTrue("duplicate asr id: " + p.id, asrIds.add(p.id));
            assertFalse(p.label.isEmpty());
            assertFalse(p.keyId.isEmpty());
        }
        Set<String> mtIds = new HashSet<>();
        for (TranslateProvider p : TranslateProvider.MT) {
            assertTrue("duplicate mt id: " + p.id, mtIds.add(p.id));
            assertFalse(p.label.isEmpty());
            assertFalse(p.keyId.isEmpty());
        }
    }

    @Test
    public void deepSeekSharesOneKeyAcrossAsrAndMt() {
        TranslateProvider asr = TranslateProvider.findAsr("deepseek_asr");
        TranslateProvider mt = TranslateProvider.findMt("deepseek_mt");
        assertEquals("deepseek", asr.keyId);
        assertEquals("deepseek", mt.keyId);
        assertSame(TranslateProvider.DEFAULT_ASR, asr);
        assertSame(TranslateProvider.DEFAULT_MT, mt);
    }

    @Test
    public void unknownIdFallsBackToDefault() {
        assertSame(TranslateProvider.DEFAULT_ASR, TranslateProvider.findAsr("nope"));
        assertSame(TranslateProvider.DEFAULT_MT, TranslateProvider.findMt(null));
    }

    @Test
    public void protocolsMatchRole() {
        for (TranslateProvider p : TranslateProvider.ASR) {
            assertTrue(p.id,
                    p.protocol == TranslateProvider.PROTO_DEEPSEEK_ASR
                            || p.protocol == TranslateProvider.PROTO_OPENAI_ASR);
            assertFalse(p.id, p.thinkingOff);
        }
        for (TranslateProvider p : TranslateProvider.MT) {
            assertTrue(p.id,
                    p.protocol == TranslateProvider.PROTO_OPENAI_CHAT
                            || p.protocol == TranslateProvider.PROTO_DEEPL);
        }
    }

    @Test
    public void customProvidersRequireUserBaseUrlAndHaveNoDefaultModel() {
        TranslateProvider asr = TranslateProvider.findAsr("custom_asr");
        TranslateProvider mt = TranslateProvider.findMt("custom_mt");
        assertTrue(asr.custom);
        assertTrue(mt.custom);
        assertEquals("", asr.baseUrl);
        assertEquals("", mt.baseUrl);
        assertEquals("", mt.model);
        assertTrue(asr.usesModel);
        assertTrue(mt.usesModel);
    }

    @Test
    public void builtInProvidersHaveHttpsBaseUrlAndValidModels() {
        for (TranslateProvider p : TranslateProvider.ASR) {
            if (p.custom) continue;
            assertTrue(p.id, p.baseUrl.startsWith("https://"));
            assertFalse(p.id, p.baseUrl.endsWith("/"));
        }
        for (TranslateProvider p : TranslateProvider.MT) {
            if (p.custom) continue;
            assertTrue(p.id, p.baseUrl.startsWith("https://"));
            assertFalse(p.id, p.baseUrl.endsWith("/"));
            if (p.protocol != TranslateProvider.PROTO_DEEPL) {
                assertFalse("model default missing: " + p.id, p.model.isEmpty());
            }
        }
    }

    @Test
    public void normalizeBaseUrlStripsTrailingSlashes() {
        assertEquals("https://api.example.com/v1",
                TranslateProvider.normalizeBaseUrl("  https://api.example.com/v1/// "));
        assertEquals("", TranslateProvider.normalizeBaseUrl(null));
    }

    @Test
    public void silenceWavIsValidMono16kPcmHeader() {
        byte[] wav = DeepSeekClient.silenceWav();
        assertNotNull(wav);
        assertEquals(44 + 16000 * 3 / 10 * 2, wav.length);
        assertEquals('R', wav[0]);
        assertEquals('I', wav[1]);
        assertEquals('F', wav[2]);
        assertEquals('F', wav[3]);
        assertEquals('W', wav[8]);
        assertEquals('A', wav[9]);
        assertEquals('V', wav[10]);
        assertEquals('E', wav[11]);
        int sampleRate = (wav[24] & 0xFF) | ((wav[25] & 0xFF) << 8)
                | ((wav[26] & 0xFF) << 16) | ((wav[27] & 0xFF) << 24);
        assertEquals(16000, sampleRate);
        int channels = (wav[22] & 0xFF) | ((wav[23] & 0xFF) << 8);
        assertEquals(1, channels);
        int bits = (wav[34] & 0xFF) | ((wav[35] & 0xFF) << 8);
        assertEquals(16, bits);
        int dataLen = (wav[40] & 0xFF) | ((wav[41] & 0xFF) << 8)
                | ((wav[42] & 0xFF) << 16) | ((wav[43] & 0xFF) << 24);
        assertEquals(wav.length - 44, dataLen);
    }
}
