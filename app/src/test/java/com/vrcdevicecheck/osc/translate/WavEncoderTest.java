package com.vrcdevicecheck.osc.translate;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class WavEncoderTest {

    @Test
    public void silenceIsRejected() {
        byte[] silent = new byte[6400];
        assertNull(WavEncoder.encodeMono16(silent));
        assertEquals(0, WavEncoder.peakAbs(silent));
    }

    @Test
    public void quietSpeechIsNormalizedWithValidWavHeader() {
        byte[] pcm = sine(1000, 1600, 1000);
        assertEquals(1000, WavEncoder.peakAbs(pcm));

        byte[] wav = WavEncoder.encodeMono16(pcm);
        assertNotNull(wav);
        assertEquals(44 + pcm.length, wav.length);
        assertEquals((byte) 'R', wav[0]);
        assertEquals((byte) 'I', wav[1]);
        assertEquals((byte) 'F', wav[2]);
        assertEquals((byte) 'F', wav[3]);
        assertEquals((byte) 'W', wav[8]);
        assertEquals((byte) 'A', wav[9]);
        assertEquals((byte) 'V', wav[10]);
        assertEquals((byte) 'E', wav[11]);

        int sampleRate = (wav[24] & 0xFF) | ((wav[25] & 0xFF) << 8)
                | ((wav[26] & 0xFF) << 16) | ((wav[27] & 0xFF) << 24);
        assertEquals(16000, sampleRate);
        int dataLen = (wav[40] & 0xFF) | ((wav[41] & 0xFF) << 8)
                | ((wav[42] & 0xFF) << 16) | ((wav[43] & 0xFF) << 24);
        assertEquals(pcm.length, dataLen);

        byte[] normalized = new byte[pcm.length];
        System.arraycopy(wav, 44, normalized, 0, pcm.length);
        int peak = WavEncoder.peakAbs(normalized);
        assertTrue("quiet audio should be boosted, peak=" + peak, peak > 5000);
        assertTrue("must not clip, peak=" + peak, peak <= 32767);
    }

    @Test
    public void loudAudioDoesNotClip() {
        byte[] pcm = sine(28000, 1600, 1600);
        byte[] wav = WavEncoder.encodeMono16(pcm);
        assertNotNull(wav);
        byte[] data = new byte[pcm.length];
        System.arraycopy(wav, 44, data, 0, pcm.length);
        assertTrue(WavEncoder.peakAbs(data) <= 32767);
    }

    private static byte[] sine(int amplitude, int samples, int freqUnused) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double t = i / 16000.0;
            int v = (int) Math.round(amplitude * Math.sin(2 * Math.PI * 440 * t));
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return pcm;
    }
}
