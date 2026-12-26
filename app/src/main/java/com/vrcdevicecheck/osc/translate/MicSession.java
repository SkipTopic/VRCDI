package com.vrcdevicecheck.osc.translate;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * 麦克风采集 + 能量 VAD 断句。
 *
 * 三种模式：
 *  - FORWARD_AUTO：点按开始，检测到人声后等到停顿 silenceMs 自动断句；
 *                  同时整段缓冲 pcmAll：即使 VAD 被环境噪声干扰没触发，
 *                  再点一次球（finishNow）或到 9 秒兜底时也会把录到的音频送去识别，而不是直接报「没听清」。
 *  - FORWARD_HOLD：按住说话，松手（finishNow）立即把已录内容封成一段；
 *  - REVERSE：   持续监听（游戏外放），每检测到一段人声就产出一段，然后继续。
 *
 * 所有回调都在采集线程上执行，调用方不要在这里做耗时/界面操作。
 * 每个关键步骤与每秒统计都会写入 TranslateLog（含 rms/峰值/阈值/底噪/是否在说话），方便定位现场问题。
 */
public class MicSession {

    public static final int MODE_FORWARD_AUTO = 0;
    public static final int MODE_FORWARD_HOLD = 1;
    public static final int MODE_REVERSE = 2;

    public static final int ERR_PERMISSION = 0;
    public static final int ERR_MIC_INIT = 1;
    public static final int ERR_NO_SPEECH = 2;
    /** 录到了数据但全是静音（路由到蓝牙耳机 / 被系统或其他应用静音） */
    public static final int ERR_SILENT = 3;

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
    /** 自适应底噪封顶：防止外放音乐/环境噪音把门限推得过高导致永远不触发 */
    private static final double MAX_NOISE_FLOOR = 0.02;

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
        TranslateLog.init(this.appContext);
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
        TranslateLog.i("Mic", "stop() requested mode=" + modeName(mode) + " running=" + running);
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
        TranslateLog.i("Mic", "captureLoop start mode=" + modeName(mode) + " sens=" + sensitivity
                + " sdk=" + android.os.Build.VERSION.SDK_INT);
        if (appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            TranslateLog.e("Mic", "RECORD_AUDIO not granted", null);
            deliverError(ERR_PERMISSION);
            return;
        }

        AudioRecord rec = null;
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(minBuf, FRAME_SAMPLES * 2 * 6);
            TranslateLog.i("Mic", "buffer minBuf=" + minBuf + " bufBytes=" + bufBytes);

            // 先看系统中是否已有其他录音在进行：有的话直接用隐私敏感源（优先级更高），
            // 不必等被静音后再重试（也覆盖部分机型 ourRecordingConfig 返回 null 的情况）。
            int activeBefore = countActiveRecordings();
            TranslateLog.i("Mic", "activeRecordingsBefore=" + activeBefore + " -> "
                    + (activeBefore > 0 ? "start with VOICE_COMMUNICATION(priority-first)"
                    : "start with VOICE_RECOGNITION"));

            if (activeBefore > 0) {
                rec = createStartedRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        "VOICE_COMMUNICATION(priority-first)", bufBytes);
                if (rec == null) {
                    rec = createStartedRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                            "VOICE_RECOGNITION(fallback)", bufBytes);
                }
                if (rec == null) {
                    rec = createStartedRecord(MediaRecorder.AudioSource.MIC, "MIC(fallback)", bufBytes);
                }
            } else {
                rec = createStartedRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        "VOICE_RECOGNITION", bufBytes);
                if (rec == null) {
                    rec = createStartedRecord(MediaRecorder.AudioSource.MIC, "MIC(fallback)", bufBytes);
                }
            }
            if (rec == null) {
                TranslateLog.e("Mic", "no usable AudioRecord (all sources failed)", null);
                deliverError(ERR_MIC_INIT);
                return;
            }

            if (needsPriorityRetry(rec)) {
                if (activeBefore == 0) {
                    // 备用分支：开始前没看到别的录音，但一开录就被系统静音（或拿不到自己的 config 且系统里多出录音）
                    TranslateLog.w("Mic", "recording looks SILENCED/contested at start — retry with"
                            + " privacy-sensitive source VOICE_COMMUNICATION");
                    stopAndRelease(rec);
                    rec = null;
                    AudioRecord pri = createStartedRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                            "VOICE_COMMUNICATION(priority)", bufBytes);
                    if (pri != null) {
                        TranslateLog.i("Mic", "priority retry result: silenced=" + isOurRecordingSilenced(pri)
                                + " routed=" + deviceInfo(pri.getRoutedDevice()));
                        rec = pri;
                    } else {
                        TranslateLog.w("Mic", "VOICE_COMMUNICATION failed, revert to normal source");
                        rec = createStartedRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                                "VOICE_RECOGNITION(retry)", bufBytes);
                        if (rec == null) {
                            rec = createStartedRecord(MediaRecorder.AudioSource.MIC, "MIC(retry)", bufBytes);
                        }
                    }
                    if (rec == null) {
                        TranslateLog.e("Mic", "retry recording failed", null);
                        deliverError(ERR_MIC_INIT);
                        return;
                    }
                } else {
                    TranslateLog.w("Mic", "still silenced/contested even with priority source"
                            + " (another call or higher-priority recorder active?)");
                }
            }
            record = rec;

            if (mode == MODE_FORWARD_HOLD) {
                runHoldLoop(rec);
            } else {
                runVadLoop(rec);
            }
        } catch (SecurityException e) {
            TranslateLog.e("Mic", "SecurityException while recording", e);
            deliverError(ERR_PERMISSION);
        } catch (Throwable t) {
            if (!cancelRequested) {
                TranslateLog.e("Mic", "captureLoop error", t);
                deliverError(ERR_MIC_INIT);
            }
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
            TranslateLog.i("Mic", "captureLoop finished mode=" + modeName(mode)
                    + " cancel=" + cancelRequested + " finish=" + finishRequested);
        }
    }

    // ---------------- AudioRecord 创建 / 内置麦绑定 ----------------

    private AudioRecord createStartedRecord(int source, String sourceName, int bufBytes) {
        AudioRecord r = null;
        try {
            r = new AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufBytes);
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                TranslateLog.w("Mic", "AudioRecord init failed src=" + sourceName + " state=" + r.getState());
                stopAndRelease(r);
                return null;
            }
        } catch (Throwable t) {
            TranslateLog.w("Mic", "AudioRecord create failed src=" + sourceName + ": " + t);
            stopAndRelease(r);
            return null;
        }
        bindBuiltinMic(r, sourceName);
        try {
            r.startRecording();
        } catch (Throwable t) {
            TranslateLog.w("Mic", "startRecording threw src=" + sourceName + ": " + t);
            stopAndRelease(r);
            return null;
        }
        if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            TranslateLog.w("Mic", "startRecording failed src=" + sourceName + " state=" + r.getRecordingState());
            stopAndRelease(r);
            return null;
        }
        TranslateLog.i("Mic", "recording started src=" + sourceName
                + " routedDevice=" + deviceInfo(r.getRoutedDevice())
                + " silenced=" + isOurRecordingSilenced(r));
        logOurRecordingConfig(r);
        return r;
    }

    /** 优先绑定手机内置麦克风，避免被蓝牙耳机（SCO/LE）抢走录音路由拿到全 0 数据 */
    private void bindBuiltinMic(AudioRecord r, String sourceName) {
        try {
            AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            AudioDeviceInfo builtin = null;
            AudioDeviceInfo[] ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
            if (ins != null) {
                for (AudioDeviceInfo d : ins) {
                    if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                        builtin = d;
                        break;
                    }
                }
            }
            if (builtin != null) {
                boolean ok = r.setPreferredDevice(builtin);
                TranslateLog.i("Mic", "setPreferredDevice[" + sourceName + "] builtinMic id=" + builtin.getId()
                        + " name=" + builtin.getProductName() + " ok=" + ok);
            } else {
                TranslateLog.w("Mic", "setPreferredDevice[" + sourceName + "]: no TYPE_BUILTIN_MIC found");
            }
        } catch (Throwable t) {
            TranslateLog.w("Mic", "setPreferredDevice[" + sourceName + "] failed: " + t);
        }
    }

    private static void stopAndRelease(AudioRecord r) {
        if (r == null) return;
        try {
            if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) r.stop();
        } catch (Throwable ignored) {
        }
        try {
            r.release();
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 按住说话：整段录制，松手封包 ----------------

    private void runHoldLoop(AudioRecord rec) {
        short[] frame = new short[FRAME_SAMPLES];
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        long startAt = SystemClock.uptimeMillis();
        TranslateLog.i("Mic", "hold loop start");
        while (running) {
            int n = rec.read(frame, 0, frame.length);
            if (n > 0) {
                writeFrame(pcm, frame, n);
            }
            long now = SystemClock.uptimeMillis();
            boolean timeUp = now - startAt >= 15000L;
            if (cancelRequested) {
                TranslateLog.i("Mic", "hold loop cancelled after " + (now - startAt) + "ms");
                return;
            }
            if (finishRequested || timeUp) {
                byte[] raw = pcm.toByteArray();
                long durMs = raw.length / 2L * 1000L / SAMPLE_RATE;
                int peak = WavEncoder.peakAbs(raw);
                TranslateLog.i("Mic", "hold loop finish reason=" + (timeUp ? "timeUp" : "release")
                        + " durMs=" + durMs + " bytes=" + raw.length + " peak=" + peak
                        + " routed=" + deviceInfo(rec.getRoutedDevice())
                        + " silenced=" + isOurRecordingSilenced(rec));
                if (raw.length < 400) { // 不足 200ms
                    TranslateLog.w("Mic", "hold too short (<200ms), report no speech");
                    deliverError(ERR_NO_SPEECH);
                } else if (peak < 5) {
                    TranslateLog.w("Mic", "hold audio is entirely silent (peak=" + peak
                            + ") — mic blocked/routed to inactive Bluetooth device?");
                    deliverError(ERR_SILENT);
                } else {
                    byte[] wav = WavEncoder.encodeMono16(raw);
                    if (wav == null) {
                        TranslateLog.w("Mic", "hold encoded null (too quiet, peak=" + peak + ")");
                        deliverError(ERR_NO_SPEECH);
                    } else {
                        deliverSegment(wav);
                    }
                }
                return;
            }
        }
        TranslateLog.w("Mic", "hold loop exit because running=false");
    }

    // ---------------- 自动断句 / 持续监听：能量 VAD ----------------

    private void runVadLoop(AudioRecord rec) {
        final double minRms = MIN_RMS[sensitivity];
        final double noiseMult = NOISE_MULT[sensitivity];
        final int silenceMs = mode == MODE_REVERSE ? 650 : 700;
        final long maxMs = mode == MODE_REVERSE ? 12000L : 10000L;
        final int minSamples = 8000; // 500ms
        final long autoStartTimeoutMs = 8000L;

        short[] frame = new short[FRAME_SAMPLES];
        ArrayDeque<byte[]> preRoll = new ArrayDeque<byte[]>();
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        // 正向自动模式：整段一直缓冲，作为「VAD 没触发 / 手动再点一次」的兜底
        ByteArrayOutputStream pcmAll = mode == MODE_FORWARD_AUTO ? new ByteArrayOutputStream() : null;

        double noiseFloor = 0.006;
        boolean inSpeech = false;
        int aboveCount = 0;
        double keepThreshold = minRms;
        long speechStartAt = 0;
        long lastLoudAt = 0;
        long sessionStartAt = SystemClock.uptimeMillis();
        long lastStatsAt = sessionStartAt;
        long framesRead = 0;
        double maxRmsSeen = 0;
        int maxPeakSeen = 0;
        boolean silentWarned = false;

        TranslateLog.i("Mic", "vad loop start mode=" + modeName(mode)
                + " minRms=" + fmt(minRms) + " noiseMult=" + noiseMult
                + " silenceMs=" + silenceMs + " maxMs=" + maxMs);

        while (running) {
            int n = rec.read(frame, 0, frame.length);
            if (n <= 0) {
                if (!running) break;
                continue;
            }
            if (cancelRequested) {
                TranslateLog.i("Mic", "vad loop cancelled");
                return;
            }

            framesRead++;
            double rms = rms(frame, n);
            int framePeak = peak(frame, n);
            if (rms > maxRmsSeen) maxRmsSeen = rms;
            if (framePeak > maxPeakSeen) maxPeakSeen = framePeak;
            byte[] bytes = frameBytes(frame, n);
            long now = SystemClock.uptimeMillis();
            if (pcmAll != null) writeFrame(pcmAll, frame, n);

            // 手动「再点一次 / 松手」
            if (finishRequested) {
                if (mode == MODE_FORWARD_AUTO) {
                    boolean useSpeech = inSpeech && pcm.size() / 2 >= minSamples;
                    byte[] raw = useSpeech ? pcm.toByteArray()
                            : (pcmAll != null ? pcmAll.toByteArray() : new byte[0]);
                    long durMs = raw.length / 2L * 1000L / SAMPLE_RATE;
                    int peak = WavEncoder.peakAbs(raw);
                    TranslateLog.i("Mic", "tap-finish useSpeech=" + useSpeech + " durMs=" + durMs
                            + " peak=" + peak + " pcmBytes=" + pcm.size()
                            + " pcmAllBytes=" + (pcmAll == null ? 0 : pcmAll.size()));
                    if (raw.length / 2 >= minSamples) {
                        byte[] wav = WavEncoder.encodeMono16(raw);
                        if (wav != null) {
                            deliverSegment(wav);
                            return;
                        }
                    }
                    TranslateLog.w("Mic", "tap-finish no usable audio (durMs=" + durMs + " peak=" + peak + ")");
                    deliverError(peak < 5 ? ERR_SILENT : ERR_NO_SPEECH);
                    return;
                }
                // 反向模式收到 finish 请求：把当前段收尾（正常不会走到）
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

            // 每秒一行统计
            if (now - lastStatsAt >= 1000L) {
                double startThrNow = Math.max(minRms, Math.min(noiseFloor, MAX_NOISE_FLOOR) * noiseMult);
                int bufferedMs = (pcmAll != null ? pcmAll.size() : pcm.size()) / 2 * 1000 / SAMPLE_RATE;
                TranslateLog.i("Mic", "stat " + modeName(mode)
                        + " t=" + (now - sessionStartAt) + "ms"
                        + " frames=" + framesRead
                        + " rms=" + fmt(rms)
                        + " peak=" + framePeak
                        + " floor=" + fmt(noiseFloor)
                        + " thr=" + fmt(startThrNow)
                        + " keep=" + fmt(keepThreshold)
                        + " inSpeech=" + inSpeech
                        + " above=" + aboveCount
                        + " bufferedMs=" + bufferedMs);
                lastStatsAt = now;
                if (!silentWarned && framesRead > 25 && maxPeakSeen == 0) {
                    silentWarned = true;
                    TranslateLog.w("Mic", "input entirely SILENT (peak=0, rms=0) for >1s — mic blocked"
                            + " / occupied by another app / routed to inactive Bluetooth device"
                            + " | routed=" + deviceInfo(rec.getRoutedDevice()));
                    deliverError(ERR_SILENT);
                    return;
                }
                if (framesRead > 25 && isOurRecordingSilenced(rec)) {
                    TranslateLog.w("Mic", "our AudioRecord is SILENCED by system for >1s"
                            + " (another app holds the mic?) routed=" + deviceInfo(rec.getRoutedDevice()));
                    deliverError(ERR_MIC_INIT);
                    return;
                }
            }

            // 正向总时长保护：VAD 没结束也把整段发去识别
            if (pcmAll != null) {
                long totalMs = pcmAll.size() / 2L * 1000L / SAMPLE_RATE;
                if (totalMs >= maxMs) {
                    byte[] raw = pcmAll.toByteArray();
                    int peak = WavEncoder.peakAbs(raw);
                    TranslateLog.i("Mic", "auto max duration reached totalMs=" + totalMs
                            + " inSpeech=" + inSpeech + " peak=" + peak);
                    if (raw.length / 2 >= minSamples && peak >= 80) {
                        byte[] wav = WavEncoder.encodeMono16(raw);
                        if (wav != null) {
                            deliverSegment(wav);
                            return;
                        }
                    }
                    deliverError(peak < 5 ? ERR_SILENT : ERR_NO_SPEECH);
                    return;
                }
            }

            if (!inSpeech) {
                double thresholdBase = Math.min(noiseFloor, MAX_NOISE_FLOOR);
                double startThreshold = Math.max(minRms, thresholdBase * noiseMult);
                if (rms >= startThreshold) {
                    aboveCount++;
                } else {
                    aboveCount = 0;
                }
                preRoll.addLast(bytes);
                while (preRoll.size() > PRE_ROLL_FRAMES) preRoll.removeFirst();

                if (aboveCount >= 2) {
                    inSpeech = true;
                    keepThreshold = Math.max(minRms * 0.6, startThreshold * 0.55);
                    pcm.reset();
                    for (byte[] pre : preRoll) pcm.write(pre, 0, pre.length);
                    preRoll.clear();
                    aboveCount = 0;
                    speechStartAt = now;
                    lastLoudAt = now;
                    TranslateLog.i("Mic", "speech start at t=" + (now - sessionStartAt) + "ms rms=" + fmt(rms)
                            + " thr=" + fmt(startThreshold) + " floor=" + fmt(noiseFloor)
                            + " keep=" + fmt(keepThreshold));
                } else {
                    noiseFloor = 0.97 * noiseFloor + 0.03 * Math.min(rms, 0.08);
                    if (noiseFloor < 0.002) noiseFloor = 0.002;
                    if (noiseFloor > MAX_NOISE_FLOOR) noiseFloor = MAX_NOISE_FLOOR;

                    if (mode == MODE_FORWARD_AUTO && now - sessionStartAt >= autoStartTimeoutMs) {
                        if (pcmAll != null) {
                            byte[] raw = pcmAll.toByteArray();
                            int peak = WavEncoder.peakAbs(raw);
                            long durMs = raw.length / 2L * 1000L / SAMPLE_RATE;
                            if (raw.length / 2 >= minSamples && peak >= 80) {
                                TranslateLog.w("Mic", "VAD never triggered in " + durMs + "ms"
                                        + " (floor=" + fmt(noiseFloor) + " peak=" + peak
                                        + ") — fallback: submit recorded audio to ASR");
                                byte[] wav = WavEncoder.encodeMono16(raw);
                                if (wav != null) {
                                    deliverSegment(wav);
                                    return;
                                }
                            } else {
                                TranslateLog.w("Mic", "VAD never triggered and audio is silent (durMs=" + durMs
                                        + " peak=" + peak + " floor=" + fmt(noiseFloor) + ")");
                            }
                        }
                        deliverError(peakAll(pcmAll) < 5 ? ERR_SILENT : ERR_NO_SPEECH);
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
                long durMs = raw.length / 2L * 1000L / SAMPLE_RATE;
                pcm.reset();
                inSpeech = false;
                aboveCount = 0;
                preRoll.clear();
                sessionStartAt = now;
                TranslateLog.i("Mic", "speech end reason=" + (silenceEnd ? "silence" : "max")
                        + " durMs=" + durMs + " bytes=" + raw.length);

                if (raw.length / 2 >= minSamples) {
                    byte[] wav = WavEncoder.encodeMono16(raw);
                    if (wav != null) {
                        deliverSegment(wav);
                        if (mode == MODE_FORWARD_AUTO) return;
                    } else if (mode == MODE_FORWARD_AUTO) {
                        TranslateLog.w("Mic", "encoded null (too quiet)");
                        deliverError(ERR_NO_SPEECH);
                        return;
                    }
                } else if (mode == MODE_FORWARD_AUTO) {
                    TranslateLog.i("Mic", "segment too short (<500ms), keep listening");
                }
            }
        }
        TranslateLog.i("Mic", "vad loop exit running=" + running + " cancel=" + cancelRequested);
    }

    // ---------------- 工具 ----------------

    private void deliverSegment(byte[] wav) {
        TranslateLog.i("Mic", "deliverSegment mode=" + modeName(mode) + " wavBytes=" + wav.length
                + " durMs=" + (wav.length - 44) / 2L * 1000L / SAMPLE_RATE);
        try {
            listener.onSegment(wav, mode);
        } catch (Throwable t) {
            TranslateLog.e("Mic", "listener.onSegment threw", t);
        }
    }

    private void deliverError(int code) {
        if (cancelRequested) return;
        TranslateLog.w("Mic", "deliverError code=" + codeName(code) + " mode=" + modeName(mode));
        try {
            listener.onError(code, mode);
        } catch (Throwable ignored) {
        }
    }

    private static String modeName(int mode) {
        if (mode == MODE_FORWARD_AUTO) return "AUTO";
        if (mode == MODE_FORWARD_HOLD) return "HOLD";
        return "REVERSE";
    }

    private static String codeName(int code) {
        if (code == ERR_PERMISSION) return "PERMISSION";
        if (code == ERR_MIC_INIT) return "MIC_INIT";
        if (code == ERR_SILENT) return "SILENT";
        return "NO_SPEECH";
    }

    // ---------------- 音频路由 / 静音检测辅助 ----------------

    private static String deviceInfo(AudioDeviceInfo d) {
        if (d == null) return "null";
        try {
            return "type=" + d.getType() + " name=" + d.getProductName() + " id=" + d.getId();
        } catch (Throwable t) {
            return "?";
        }
    }

    private void logOurRecordingConfig(AudioRecord rec) {
        try {
            AudioRecordingConfiguration cfg = rec.getActiveRecordingConfiguration();
            if (cfg == null) {
                TranslateLog.i("Mic", "ourRecordingConfig=null");
                return;
            }
            TranslateLog.i("Mic", "ourRecordingConfig=" + cfg + extraConfig(cfg));
        } catch (Throwable t) {
            TranslateLog.w("Mic", "getActiveRecordingConfiguration failed: " + t);
        }
    }

    private static AudioRecordingConfiguration getOurConfig(AudioRecord rec) {
        try {
            return rec.getActiveRecordingConfiguration();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isOurRecordingSilenced(AudioRecord rec) {
        try {
            AudioRecordingConfiguration cfg = getOurConfig(rec);
            if (cfg == null) return false;
            Method m = cfg.getClass().getMethod("isClientSilenced");
            Object v = m.invoke(cfg);
            return Boolean.TRUE.equals(v);
        } catch (Throwable t) {
            return false;
        }
    }

    private int countActiveRecordings() {
        try {
            AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return 0;
            java.util.List<AudioRecordingConfiguration> list = am.getActiveRecordingConfigurations();
            return list == null ? 0 : list.size();
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 是否需要换隐私敏感音源重试：
     *  - 自己的录音被系统标记 silenced=true；
     *  - 或拿不到自己的 config（部分 ROM 返回 null），但系统里同时存在多于 1 个录音客户端（另一个是别人的）。
     */
    private boolean needsPriorityRetry(AudioRecord rec) {
        if (isOurRecordingSilenced(rec)) return true;
        if (getOurConfig(rec) == null) {
            int count = countActiveRecordings();
            return count > 1;
        }
        return false;
    }

    public static String extraConfig(AudioRecordingConfiguration cfg) {
        if (cfg == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            sb.append(" source=").append(cfg.getClientAudioSource())
                    .append(" session=").append(cfg.getClientAudioSessionId());
        } catch (Throwable ignored) {
        }
        try {
            Method m = cfg.getClass().getMethod("getClientPackageName");
            Object v = m.invoke(cfg);
            if (v != null) sb.append(" pkg=").append(v);
        } catch (Throwable ignored) {
        }
        try {
            Method m = cfg.getClass().getMethod("isClientSilenced");
            Object v = m.invoke(cfg);
            sb.append(" silenced=").append(v);
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static int peakAll(ByteArrayOutputStream out) {
        if (out == null) return 0;
        return WavEncoder.peakAbs(out.toByteArray());
    }

    private static String fmt(double value) {
        return String.format(Locale.US, "%.4f", value);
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

    private static int peak(short[] frame, int count) {
        int peak = 0;
        for (int i = 0; i < count; i++) {
            int abs = frame[i] < 0 ? -frame[i] : frame[i];
            if (abs > peak) peak = abs;
        }
        return peak;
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
