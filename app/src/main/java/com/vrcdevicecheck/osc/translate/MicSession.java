package com.vrcdevicecheck.osc.translate;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/**
 * 麦克风采集 + 能量 VAD 断句。
 *
 * 三种模式：
 *  - FORWARD_AUTO：点按开始，检测到人声后等到停顿 silenceMs 自动断句，只产出一段就结束；
 *  - FORWARD_HOLD：按住说话，松手（finishNow）立即把已录内容封成一段；
 *  - REVERSE：   持续监听（游戏外放），每检测到一段人声就产出一段，然后继续。
 *
 * 所有回调都在采集线程上执行，调用方不要在这里做耗时/界面操作。
 * 这是纯能量 VAD：安静房间和近讲很可靠；嘈杂环境有误触发风险，所以另有「按住说话」保底。
 */
public class MicSession {

    public static final int MODE_FORWARD_AUTO = 0;
    public static final int MODE_FORWARD_HOLD = 1;
    public static final int MODE_REVERSE = 2;

    public static final int ERR_PERMISSION = 0;
    public static final int ERR_MIC_INIT = 1;
    public static final int ERR_NO_SPEECH = 2;

    public interface Listener {
        void onSegment(byte[] wav, int mode);

        void onError(int code, int mode);
    }

    private static final int SAMPLE_RATE = 16000;
    /** 每帧 40ms（640 个采样） */
    private static final int FRAME_SAMPLES = 640;
    /** 预录 8 帧 = 320ms，保证句首不被切掉 */
    private static final int PRE_ROLL_FRAMES = 8;

    private static final double[] MIN_RMS = {0.007, 0.013, 0.026};
    private static final double[] NOISE_MULT = {2.0, 2.6, 3.6};

    private final Context appContext;
    private final int mode;
    private final int sensitivity;
    private final Listener listener;

    private volatile boolean running;
    private volatile boolean finishRequested;
    private volatile boolean cancelRequested;
    private volatile AudioRecord record;
    private Thread thread;

    public MicSession(Context context, int mode, int sensitivity, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.mode = mode;
        this.sensitivity = Math.max(0, Math.min(2, sensitivity));
        this.listener = listener;
    }

    public int getMode() {
        return mode;
    }

    public void start() {
        if (running) return;
        running = true;
        finishRequested = false;
        cancelRequested = false;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                captureLoop();
            }
        }, "vrcdi-mic");
        thread.start();
    }

    /** 丢弃当前会话（不产出结果），用于取消/切到正向录音 */
    public void stop() {
        running = false;
        cancelRequested = true;
        AudioRecord r = record;
        if (r != null) {
            try {
                r.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 立刻结束当前段并产出（正向用：再点一次球 / 按住说话松手） */
    public void finishNow() {
        finishRequested = true;
    }

    @SuppressLint("MissingPermission")
    private void captureLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        if (appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            deliverError(ERR_PERMISSION);
            return;
        }

        AudioRecord rec = null;
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(minBuf, FRAME_SAMPLES * 2 * 6);
            int source = MediaRecorder.AudioSource.VOICE_RECOGNITION;
            try {
                rec = new AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, bufBytes);
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    rec.release();
                    rec = null;
                }
            } catch (Throwable ignored) {
                rec = null;
            }
            if (rec == null) {
                // 个别机型不认 VOICE_RECOGNITION，退到 MIC
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
            }
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                deliverError(ERR_MIC_INIT);
                return;
            }
            record = rec;
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                deliverError(ERR_MIC_INIT);
                return;
            }

            if (mode == MODE_FORWARD_HOLD) {
                runHoldLoop(rec);
            } else {
                runVadLoop(rec);
            }
        } catch (SecurityException e) {
            deliverError(ERR_PERMISSION);
        } catch (Throwable t) {
            if (!cancelRequested) deliverError(ERR_MIC_INIT);
        } finally {
            record = null;
            if (rec != null) {
                try {
                    if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) rec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    rec.release();
                } catch (Throwable ignored) {
                }
            }
            running = false;
        }
    }

    // ---------------- 按住说话：整段录制，松手封包 ----------------

    private void runHoldLoop(AudioRecord rec) {
        short[] frame = new short[FRAME_SAMPLES];
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        long startAt = SystemClock.uptimeMillis();
        while (running) {
            int n = rec.read(frame, 0, frame.length);
            if (n > 0) {
                writeFrame(pcm, frame, n);
            }
            long now = SystemClock.uptimeMillis();
            boolean timeUp = now - startAt >= 15000L;
            if (cancelRequested) return;
            if (finishRequested || timeUp) {
                byte[] raw = pcm.toByteArray();
                if (raw.length < 400) { // 不足 200ms
                    deliverError(ERR_NO_SPEECH);
                } else {
                    byte[] wav = WavEncoder.encodeMono16(raw);
                    if (wav == null) deliverError(ERR_NO_SPEECH);
                    else deliverSegment(wav);
                }
                return;
            }
        }
    }

    // ---------------- 自动断句 / 持续监听：能量 VAD ----------------

    private void runVadLoop(AudioRecord rec) {
        final double minRms = MIN_RMS[sensitivity];
        final double noiseMult = NOISE_MULT[sensitivity];
        final int silenceMs = mode == MODE_REVERSE ? 650 : 700;
        final long maxMs = mode == MODE_REVERSE ? 12000L : 15000L;
        final int minSamples = mode == MODE_REVERSE ? 8000 : 8000; // 500ms
        final long autoStartTimeoutMs = 9000L;

        short[] frame = new short[FRAME_SAMPLES];
        ArrayDeque<byte[]> preRoll = new ArrayDeque<byte[]>();
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();

        double noiseFloor = 0.006;
        boolean inSpeech = false;
        int aboveCount = 0;
        double keepThreshold = minRms;
        long speechStartAt = 0;
        long lastLoudAt = 0;
        long sessionStartAt = SystemClock.uptimeMillis();

        while (running) {
            int n = rec.read(frame, 0, frame.length);
            if (n <= 0) {
                if (!running) break;
                continue;
            }
            if (cancelRequested) return;

            double rms = rms(frame, n);
            byte[] bytes = frameBytes(frame, n);
            long now = SystemClock.uptimeMillis();

            // 手动「收起」当前段
            if (finishRequested) {
                if (inSpeech) {
                    byte[] raw = pcm.toByteArray();
                    inSpeech = false;
                    pcm.reset();
                    if (raw.length / 2 >= minSamples) {
                        byte[] wav = WavEncoder.encodeMono16(raw);
                        if (wav != null) {
                            deliverSegment(wav);
                            return;
                        }
                    }
                }
                deliverError(ERR_NO_SPEECH);
                return;
            }

            if (!inSpeech) {
                double startThreshold = Math.max(minRms, noiseFloor * noiseMult);
                if (rms >= startThreshold) {
                    aboveCount++;
                } else {
                    aboveCount = 0;
                }
                preRoll.addLast(bytes);
                while (preRoll.size() > PRE_ROLL_FRAMES) preRoll.removeFirst();

                if (aboveCount >= 2) {
                    // 进入人声段：把预录缓存拼到句首
                    inSpeech = true;
                    keepThreshold = Math.max(minRms * 0.6, startThreshold * 0.55);
                    pcm.reset();
                    for (byte[] pre : preRoll) pcm.write(pre, 0, pre.length);
                    preRoll.clear();
                    aboveCount = 0;
                    speechStartAt = now;
                    lastLoudAt = now;
                } else {
                    // 底噪自适应（只有非人声段更新，且限幅防止被突发噪声拉高）
                    noiseFloor = 0.97 * noiseFloor + 0.03 * Math.min(rms, 0.08);
                    if (noiseFloor < 0.002) noiseFloor = 0.002;
                    if (noiseFloor > 0.05) noiseFloor = 0.05;

                    if (mode == MODE_FORWARD_AUTO && now - sessionStartAt >= autoStartTimeoutMs) {
                        deliverError(ERR_NO_SPEECH);
                        return;
                    }
                }
                continue;
            }

            // 人声段内
            pcm.write(bytes, 0, bytes.length);
            if (rms >= keepThreshold) lastLoudAt = now;
            boolean silenceEnd = now - lastLoudAt >= silenceMs;
            boolean maxEnd = now - speechStartAt >= maxMs;
            if (silenceEnd || maxEnd) {
                byte[] raw = pcm.toByteArray();
                pcm.reset();
                inSpeech = false;
                aboveCount = 0;
                preRoll.clear();
                sessionStartAt = now;

                if (raw.length / 2 >= minSamples) {
                    byte[] wav = WavEncoder.encodeMono16(raw);
                    if (wav != null) {
                        deliverSegment(wav);
                        if (mode == MODE_FORWARD_AUTO) return;
                    } else if (mode == MODE_FORWARD_AUTO) {
                        deliverError(ERR_NO_SPEECH);
                        return;
                    }
                } else if (mode == MODE_FORWARD_AUTO) {
                    // 太短（像咳嗽/关门）：继续等下一句，别急着报错
                }
            }
        }
    }

    // ---------------- 工具 ----------------

    private void deliverSegment(byte[] wav) {
        try {
            listener.onSegment(wav, mode);
        } catch (Throwable ignored) {
        }
    }

    private void deliverError(int code) {
        if (cancelRequested) return;
        try {
            listener.onError(code, mode);
        } catch (Throwable ignored) {
        }
    }

    private static double rms(short[] frame, int count) {
        double sum = 0;
        for (int i = 0; i < count; i++) {
            double v = frame[i] / 32768.0;
            sum += v * v;
        }
        if (count <= 0) return 0;
        return Math.sqrt(sum / count);
    }

    private static byte[] frameBytes(short[] frame, int count) {
        byte[] out = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            int v = frame[i];
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    private static void writeFrame(ByteArrayOutputStream out, short[] frame, int count) {
        for (int i = 0; i < count; i++) {
            int v = frame[i];
            out.write(v & 0xFF);
            out.write((v >> 8) & 0xFF);
        }
    }
}
