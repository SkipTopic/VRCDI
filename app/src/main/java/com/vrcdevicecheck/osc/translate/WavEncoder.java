package com.vrcdevicecheck.osc.translate;

/**
 * PCM 16-bit little-endian → 16-bit PCM WAV，并做一次峰值响度归一化。
 *
 * DeepSeek ASR 只收 16 位 PCM WAV 或 Ogg Opus；单声道 16kHz、120 秒也只有 3.66 MiB，
 * 不会超过 8 MiB 上限。第三方实测提示：音量偏小的录音容易丢句首/句尾，所以上传前归一化。
 */
public final class WavEncoder {

    public static final int SAMPLE_RATE = 16000;

    private WavEncoder() {
    }

    /** 返回 PCM 采样绝对峰值（0..32767），用于判断是否录到有效声音 */
    public static int peakAbs(byte[] pcm16le) {
        if (pcm16le == null) return 0;
        int peak = 0;
        int n = pcm16le.length / 2;
        for (int i = 0; i < n; i++) {
            int lo = pcm16le[i * 2] & 0xFF;
            int hi = pcm16le[i * 2 + 1];
            int value = (short) ((hi << 8) | lo);
            int abs = value < 0 ? -value : value;
            if (abs > peak) peak = abs;
        }
        return peak;
    }

    /**
     * 把 16k 单声道 PCM16 包成 WAV。
     * 静音（峰值 < 80）返回 null，避免把空白音频拿去花额度。
     *
     * @param pcm16le 原始 PCM 数据（小端 16 位有符号）
     */
    public static byte[] encodeMono16(byte[] pcm16le) {
        if (pcm16le == null || pcm16le.length < 2) return null;
        int peak = peakAbs(pcm16le);
        if (peak < 80) return null;

        // 归一化到约 -1.4 dBFS；最大增益 8 倍，避免把底噪一起放大
        double target = 32767.0 * 0.85;
        double gain = target / peak;
        if (gain > 8.0) gain = 8.0;
        if (gain < 0.1) gain = 1.0; // 已经很大声就不压，避免削波
        if (peak > target) gain = 1.0;

        int dataLen = pcm16le.length;
        int outLen = dataLen + 44;
        byte[] out = new byte[outLen];

        writeAscii(out, 0, "RIFF");
        writeIntLE(out, 4, 36 + dataLen);
        writeAscii(out, 8, "WAVE");
        writeAscii(out, 12, "fmt ");
        writeIntLE(out, 16, 16);              // PCM fmt chunk size
        writeShortLE(out, 20, 1);             // PCM format
        writeShortLE(out, 22, 1);             // mono
        writeIntLE(out, 24, SAMPLE_RATE);     // sample rate
        writeIntLE(out, 28, SAMPLE_RATE * 2); // byte rate
        writeShortLE(out, 32, 2);             // block align
        writeShortLE(out, 34, 16);            // bits per sample
        writeAscii(out, 36, "data");
        writeIntLE(out, 40, dataLen);

        int samples = dataLen / 2;
        boolean applyGain = Math.abs(gain - 1.0) > 0.001;
        for (int i = 0; i < samples; i++) {
            int lo = pcm16le[i * 2] & 0xFF;
            int hi = pcm16le[i * 2 + 1];
            int value = (short) ((hi << 8) | lo);
            int outValue = value;
            if (applyGain) {
                outValue = (int) Math.round(value * gain);
                if (outValue > 32767) outValue = 32767;
                if (outValue < -32768) outValue = -32768;
            }
            out[44 + i * 2] = (byte) (outValue & 0xFF);
            out[44 + i * 2 + 1] = (byte) ((outValue >> 8) & 0xFF);
        }
        return out;
    }

    private static void writeAscii(byte[] out, int offset, String text) {
        for (int i = 0; i < text.length(); i++) out[offset + i] = (byte) text.charAt(i);
    }

    private static void writeIntLE(byte[] out, int offset, int value) {
        out[offset] = (byte) (value & 0xFF);
        out[offset + 1] = (byte) ((value >> 8) & 0xFF);
        out[offset + 2] = (byte) ((value >> 16) & 0xFF);
        out[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static void writeShortLE(byte[] out, int offset, int value) {
        out[offset] = (byte) (value & 0xFF);
        out[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }
}
