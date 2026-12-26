package com.vrcdevicecheck.osc.translate;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import com.vrcdevicecheck.osc.R;
import com.vrcdevicecheck.osc.TranslateSettingsActivity;
import com.vrcdevicecheck.osc.data.AppSettings;
import com.vrcdevicecheck.osc.osc.ChatboxArbiter;
import com.vrcdevicecheck.osc.osc.ChatboxFormatter;
import com.vrcdevicecheck.osc.osc.OscSender;
import com.vrcdevicecheck.osc.util.LocaleHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 语音翻译前台服务（microphone 类型）+ 会话状态机。
 *
 * 职责：
 *  - 承载悬浮麦克风球（OverlayMicBall）与常驻通知；
 *  - 管理麦克风会话：正向（点按自动断句 / 按住说话）与反向监听（外放拾音，可同时常驻）；
 *  - 把录到的 WAV 交给单线程 executor 调 DeepSeek ASR + 翻译；
 *  - 正向译文按格式整理后经 ChatboxArbiter 发到 VRChat，反向译文只更新悬浮窗（可选同步 Chatbox）；
 *  - 通过 isReportSuppressed() 告诉 ReporterService：翻译进行中先别往 Chatbox 发设备状态/歌词。
 *
 * 重要：服务必须由可见的 Activity（语音翻译设置页）调用 start() 启动，
 * 这样 microphone 前台服务才拿得到「使用时」麦克风权限；悬浮球只做开关，不会从后台另起服务。
 */
public class TranslateService extends Service implements OverlayMicBall.Callback {

    public static final String ACTION_START = "com.vrcdevicecheck.osc.translate.action.START";
    public static final String ACTION_STOP = "com.vrcdevicecheck.osc.translate.action.STOP";

    private static final String CHANNEL_ID = "vrcdi_translate";
    private static final int NOTIF_ID = 1002;
    /** 译文发出后保持不被设备上报覆盖的时间窗 */
    private static final long HOLD_MS = 6000L;

    private static volatile TranslateService instance;
    private static volatile boolean running;
    private static volatile long holdUntilMs = 0L;

    // ---- 界面线程读写、上层可读的状态 ----
    private volatile boolean forwardRecording;
    private volatile boolean forwardProcessing;
    private volatile boolean reverseActive;

    private TranslateSettings settings;
    private AppSettings appSettings;
    private OverlayMicBall overlay;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger reversePending = new AtomicInteger(0);

    private MicSession session;
    private boolean forwardFinishPending;
    private boolean destroyed;

    // ---------------- 静态查询 ----------------

    public static boolean isRunning() {
        return running;
    }

    /**
     * 设备状态 / 歌词上报是否需要暂停上屏。
     * 仅当：服务在跑 + 用户开了开关 + （正在录正向 / 正在翻译 / 刚发完译文 6 秒内）。
     * 反向监听只在真的发 Chatbox 时才会经 holdUntil 影响到上报；只看悬浮字幕不抢 Chatbox。
     */
    public static boolean isReportSuppressed() {
        TranslateService s = instance;
        if (s == null || !running) return false;
        TranslateSettings ts = s.settings;
        if (ts != null && !ts.isPauseReportDuringTranslate()) return false;
        return s.forwardRecording || s.forwardProcessing
                || System.currentTimeMillis() < holdUntilMs;
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, TranslateService.class).setAction(ACTION_START);
        context.startForegroundService(intent);
    }

    public static void stop(Context context) {
        try {
            context.startService(new Intent(context, TranslateService.class).setAction(ACTION_STOP));
        } catch (Throwable t) {
            try {
                context.stopService(new Intent(context, TranslateService.class));
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        settings = new TranslateSettings(this);
        appSettings = new AppSettings(this);
        executor = Executors.newSingleThreadExecutor();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startAsForeground();
        if (!running) {
            running = true;
            destroyed = false;
            if (overlay == null) {
                overlay = new OverlayMicBall(this, settings, this);
            }
            boolean shown = overlay.show();
            if (!shown) {
                Toast.makeText(this, R.string.translate_err_overlay_permission, Toast.LENGTH_LONG).show();
                stopSelf();
                return START_NOT_STICKY;
            }
            overlay.setTriggerMode(settings.getTriggerMode());
            updateOverlayIdle();
            overlay.setReverseChecked(false);
            if (settings.isReverseOn()) {
                if (settings.hasApiKey() && hasMicPermission()) {
                    startReverse();
                } else {
                    settings.setReverseOn(false);
                    overlay.setReverseChecked(false);
                }
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        holdUntilMs = 0L;
        forwardRecording = false;
        forwardProcessing = false;
        reverseActive = false;
        if (session != null) {
            session.stop();
            session = null;
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        if (overlay != null) {
            overlay.hide();
            overlay = null;
        }
        if (instance == this) instance = null;
        stopForeground(true);
        super.onDestroy();
    }

    // ---------------- 悬浮球回调（主线程） ----------------

    @Override
    public void onForwardTap() {
        if (!running || destroyed) return;
        if (forwardProcessing) return;
        if (forwardRecording) {
            // 再点一次：手动结束当前段
            if (session != null) {
                session.finishNow();
            } else {
                forwardFinishPending = true;
            }
            return;
        }
        if (!ensureReady()) return;
        startForward(MicSession.MODE_FORWARD_AUTO);
    }

    @Override
    public void onHoldStart() {
        if (!running || destroyed) return;
        if (forwardProcessing || forwardRecording) return;
        if (!ensureReady()) return;
        startForward(MicSession.MODE_FORWARD_HOLD);
    }

    @Override
    public void onHoldEnd() {
        if (!running || destroyed) return;
        if (!forwardRecording) return;
        if (session != null && session.getMode() == MicSession.MODE_FORWARD_HOLD) {
            session.finishNow();
        } else if (session == null) {
            forwardFinishPending = true;
        }
    }

    @Override
    public void onHoldCancel() {
        if (!running || destroyed) return;
        if (!forwardRecording) return;
        if (session != null && session.getMode() == MicSession.MODE_FORWARD_HOLD) {
            session.stop();
            session = null;
            forwardRecording = false;
            forwardFinishPending = false;
            restoreAfterCancel();
        }
    }

    @Override
    public void onReverseToggle(final boolean on) {
        if (!running || destroyed) return;
        if (on) {
            if (!ensureReady()) {
                settings.setReverseOn(false);
                if (overlay != null) overlay.setReverseChecked(false);
                return;
            }
            settings.setReverseOn(true);
            if (!forwardRecording && !forwardProcessing) {
                startReverse();
            }
            // 正在正向时：等正向结束后的 afterForwardEnd() 会自动启动反向
        } else {
            settings.setReverseOn(false);
            if (reverseActive) {
                stopReverseSession();
                if (!forwardRecording && !forwardProcessing) {
                    updateOverlayIdle();
                }
            }
        }
    }

    // ---------------- 正向流程 ----------------

    private void startForward(final int mode) {
        forwardRecording = true;
        forwardFinishPending = false;
        // 反向监听和正向共用麦克风：先停掉反向，等正向结束后自动恢复
        boolean hadReverse = reverseActive || session != null;
        if (hadReverse) {
            if (session != null) {
                session.stop();
                session = null;
            }
            reverseActive = false;
        }
        renderState(OverlayMicBall.STATE_RECORDING,
                str(mode == MicSession.MODE_FORWARD_HOLD
                        ? R.string.translate_status_hold_recording
                        : R.string.translate_status_recording));
        if (hadReverse) {
            // 给旧 AudioRecord 一点释放时间，避免两个采集会话打架
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    createForwardSession(mode);
                }
            }, 140L);
        } else {
            createForwardSession(mode);
        }
    }

    private void createForwardSession(int mode) {
        if (destroyed || !running || !forwardRecording) return;
        MicSession s = new MicSession(this, mode, settings.getSensitivity(), micListener);
        session = s;
        s.start();
        if (forwardFinishPending) {
            forwardFinishPending = false;
            s.finishNow();
        }
    }

    private final MicSession.Listener micListener = new MicSession.Listener() {
        @Override
        public void onSegment(final byte[] wav, final int mode) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || !running) return;
                    if (mode == MicSession.MODE_REVERSE) {
                        submitReverse(wav);
                    } else {
                        submitForward(wav);
                    }
                }
            });
        }

        @Override
        public void onError(final int code, final int mode) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || !running) return;
                    if (mode == MicSession.MODE_REVERSE) {
                        reverseActive = false;
                        session = null;
                        // 麦克风出错（被占用/权限没了）就别继续反向监听了，避免死循环报错
                        settings.setReverseOn(false);
                        if (overlay != null) overlay.setReverseChecked(false);
                        showErrorTemporarily(mapMicError(code));
                    } else {
                        forwardRecording = false;
                        forwardFinishPending = false;
                        session = null;
                        showErrorTemporarily(mapMicError(code));
                        afterForwardEnd(true);
                    }
                }
            });
        }
    };

    private void submitForward(final byte[] wav) {
        if (executor == null || executor.isShutdown()) return;
        forwardRecording = false;
        forwardFinishPending = false;
        session = null;
        forwardProcessing = true;
        renderState(OverlayMicBall.STATE_PROCESSING, str(R.string.translate_status_processing));
        executor.execute(new Runnable() {
            @Override
            public void run() {
                doForward(wav);
            }
        });
    }

    private void doForward(byte[] wav) {
        final String key = settings.getApiKey();
        final String ip = appSettings.getTargetIp();
        final int port = appSettings.getTargetPort();
        final boolean sound = appSettings.isNotificationSound();

        boolean typing = false;
        boolean failed = false;
        String error = null;
        String doneText = null;
        try {
            if (!settings.tryConsumeQuota()) {
                failed = true;
                error = str(R.string.translate_err_quota, settings.getDailyLimit());
            } else {
                if (ip != null && !ip.trim().isEmpty()) {
                    ChatboxArbiter.sendTyping(this, ip, port, true);
                    typing = true;
                }
                String src = DeepSeekClient.transcribe(this, key, wav);
                String trans = DeepSeekClient.translate(this, key, src,
                        settings.getForwardSrc(), settings.getForwardDst(), true);
                String formatted = ChatboxFormatter.format(src, trans,
                        settings.getChatboxFormat() == TranslateSettings.FORMAT_BILINGUAL);
                TranslateHistory.add(false, src, trans);

                if (ip == null || ip.trim().isEmpty()) {
                    failed = true;
                    error = str(R.string.translate_err_no_target);
                } else {
                    OscSender.Result r = ChatboxArbiter.sendText(this, ip, port, formatted, sound);
                    if (!r.ok) {
                        failed = true;
                        error = str(R.string.translate_err_send, r.message == null ? "" : r.message);
                    } else {
                        holdUntilMs = System.currentTimeMillis() + HOLD_MS;
                        doneText = trans;
                    }
                }
            }
        } catch (DeepSeekClient.ApiException e) {
            failed = true;
            error = mapApiError(e);
        } catch (Throwable t) {
            failed = true;
            error = str(R.string.translate_err_unknown, t.getClass().getSimpleName());
        } finally {
            if (typing && ip != null && !ip.trim().isEmpty()) {
                ChatboxArbiter.sendTyping(this, ip, port, false);
            }
        }

        final boolean fFailed = failed;
        final String fError = error;
        final String fDone = doneText;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (destroyed) return;
                forwardProcessing = false;
                if (fFailed) {
                    showErrorTemporarily(fError);
                    afterForwardEnd(true);
                } else {
                    if (reverseActive) {
                        renderState(OverlayMicBall.STATE_REVERSE_ON,
                                str(R.string.translate_status_sent, fDone));
                    } else {
                        renderState(OverlayMicBall.STATE_IDLE,
                                str(R.string.translate_status_sent, fDone));
                    }
                    if (overlay != null) overlay.renderHistory();
                    try {
                        Toast.makeText(TranslateService.this,
                                str(R.string.translate_status_sent, fDone), Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                    }
                    afterForwardEnd(false);
                }
            }
        });
    }

    private void afterForwardEnd(boolean delayForError) {
        if (destroyed || !running) return;
        if (settings.isReverseOn()) {
            long delay = delayForError ? 1500L : 900L;
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || !running) return;
                    if (forwardRecording || forwardProcessing || reverseActive) return;
                    if (settings.isReverseOn()) startReverse();
                }
            }, delay);
        } else if (!delayForError) {
            // 状态已由调用方设置，这里不用动
        }
    }

    private void restoreAfterCancel() {
        if (destroyed || !running) return;
        if (settings.isReverseOn()) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!destroyed && running && !forwardRecording && !forwardProcessing && !reverseActive) {
                        startReverse();
                    }
                }
            }, 160L);
        } else {
            updateOverlayIdle();
        }
    }

    // ---------------- 反向流程 ----------------

    private void startReverse() {
        if (destroyed || !running || reverseActive) return;
        if (!settings.isReverseOn()) return;
        if (forwardRecording || forwardProcessing) return;
        if (!settings.hasApiKey() || !hasMicPermission()) {
            settings.setReverseOn(false);
            if (overlay != null) overlay.setReverseChecked(false);
            return;
        }
        if (!settings.hasQuota()) {
            settings.setReverseOn(false);
            if (overlay != null) overlay.setReverseChecked(false);
            showErrorTemporarily(str(R.string.translate_err_quota, settings.getDailyLimit()));
            return;
        }
        if (session != null) {
            session.stop();
            session = null;
        }
        MicSession s = new MicSession(this, MicSession.MODE_REVERSE, settings.getSensitivity(), micListener);
        session = s;
        reverseActive = true;
        s.start();
        if (overlay != null) overlay.setReverseChecked(true);
        renderState(OverlayMicBall.STATE_REVERSE_ON, str(R.string.translate_status_reverse_listening));
    }

    private void stopReverseSession() {
        reverseActive = false;
        if (session != null) {
            session.stop();
            session = null;
        }
    }

    private void submitReverse(final byte[] wav) {
        if (executor == null || executor.isShutdown()) return;
        if (!settings.isReverseOn()) return;
        if (reversePending.incrementAndGet() > 2) {
            reversePending.decrementAndGet();
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    doReverse(wav);
                } finally {
                    reversePending.decrementAndGet();
                }
            }
        });
    }

    private void doReverse(byte[] wav) {
        final String key = settings.getApiKey();
        final String ip = appSettings.getTargetIp();
        final int port = appSettings.getTargetPort();
        final boolean sound = appSettings.isNotificationSound();
        boolean failed = false;
        String error = null;
        String srcResult = null;
        String transResult = null;
        try {
            if (!settings.tryConsumeQuota()) {
                failed = true;
                error = str(R.string.translate_err_quota, settings.getDailyLimit());
            } else {
                String src = DeepSeekClient.transcribe(this, key, wav);
                String trans = DeepSeekClient.translate(this, key, src,
                        "auto", settings.getReverseDst(), false);
                TranslateHistory.add(true, src, trans);
                srcResult = src;
                transResult = trans;
                if (settings.isReverseToChatbox()) {
                    if (ip == null || ip.trim().isEmpty()) {
                        failed = true;
                        error = str(R.string.translate_err_no_target);
                    } else {
                        String formatted = ChatboxFormatter.format(src, trans,
                                settings.getChatboxFormat() == TranslateSettings.FORMAT_BILINGUAL);
                        OscSender.Result r = ChatboxArbiter.sendText(this, ip, port, formatted, sound);
                        if (!r.ok) {
                            failed = true;
                            error = str(R.string.translate_err_send, r.message == null ? "" : r.message);
                        } else {
                            holdUntilMs = System.currentTimeMillis() + HOLD_MS;
                        }
                    }
                }
            }
        } catch (DeepSeekClient.ApiException e) {
            failed = true;
            error = mapApiError(e);
        } catch (Throwable t) {
            failed = true;
            error = str(R.string.translate_err_unknown, t.getClass().getSimpleName());
        }

        final boolean fFailed = failed;
        final String fError = error;
        final String fTrans = transResult;
        final String fSrc = srcResult;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (destroyed) return;
                if (overlay != null) overlay.renderHistory();
                if (forwardRecording || forwardProcessing) return; // 正向优先，不抢状态
                if (fFailed) {
                    showErrorTemporarily(fError);
                } else if (reverseActive) {
                    renderState(OverlayMicBall.STATE_REVERSE_ON,
                            str(R.string.translate_status_reverse_heard, fTrans));
                }
            }
        });
    }

    // ---------------- 状态与错误 ----------------

    private boolean ensureReady() {
        if (!settings.hasApiKey()) {
            showErrorTemporarily(str(R.string.translate_err_no_key));
            return false;
        }
        if (!hasMicPermission()) {
            showErrorTemporarily(str(R.string.translate_err_no_mic_permission));
            return false;
        }
        if (appSettings.getTargetIp().trim().isEmpty()) {
            showErrorTemporarily(str(R.string.translate_err_no_target));
            return false;
        }
        if (!settings.hasQuota()) {
            showErrorTemporarily(str(R.string.translate_err_quota, settings.getDailyLimit()));
            return false;
        }
        return true;
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void renderState(int state, String text) {
        if (overlay != null) overlay.setBallState(state, text);
    }

    private void updateOverlayIdle() {
        if (overlay == null) return;
        if (reverseActive) {
            renderState(OverlayMicBall.STATE_REVERSE_ON, str(R.string.translate_status_reverse_listening));
        } else {
            int idleRes = settings.getTriggerMode() == TranslateSettings.TRIGGER_HOLD
                    ? R.string.translate_status_idle_hold : R.string.translate_status_idle;
            renderState(OverlayMicBall.STATE_IDLE, str(idleRes));
        }
    }

    private void showErrorTemporarily(final String msg) {
        if (overlay == null) return;
        final String text = msg == null ? str(R.string.translate_err_unknown, "") : msg;
        renderState(OverlayMicBall.STATE_ERROR, text);
        // 面板收着的时候也要能看见错误原因（Key/权限/目标地址/限流/没听清……）
        try {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (destroyed || !running) return;
                if (forwardRecording || forwardProcessing) return;
                if (reverseActive) {
                    renderState(OverlayMicBall.STATE_REVERSE_ON, str(R.string.translate_status_reverse_listening));
                } else if (!settings.isReverseOn()) {
                    updateOverlayIdle();
                } else if (!forwardProcessing && !forwardRecording) {
                    // 反向想开着但没跑起来（Key/额度/权限问题），回到空闲
                    updateOverlayIdle();
                }
            }
        }, 2800L);
    }

    private String mapMicError(int code) {
        return TranslateErrors.micError(this, code);
    }

    private String mapApiError(DeepSeekClient.ApiException e) {
        return TranslateErrors.apiError(this, e);
    }

    /** 设置页改了触发方式 / 反向开关等之后，让正在运行的悬浮球立刻同步 */
    public static void onSettingsChanged() {
        final TranslateService s = instance;
        if (s == null || !running || s.overlay == null || s.destroyed) return;
        s.main.post(new Runnable() {
            @Override
            public void run() {
                if (s.destroyed || s.overlay == null) return;
                s.overlay.setTriggerMode(s.settings.getTriggerMode());
                if (!s.forwardRecording && !s.forwardProcessing) {
                    if (s.settings.isReverseOn()) {
                        if (!s.reverseActive) {
                            s.startReverse();
                        } else {
                            s.overlay.setReverseChecked(true);
                        }
                    } else {
                        if (s.reverseActive) {
                            s.stopReverseSession();
                            s.updateOverlayIdle();
                        } else if (s.overlay != null) {
                            s.overlay.setReverseChecked(false);
                            s.updateOverlayIdle();
                        }
                    }
                }
            }
        });
    }

    private String str(int resId, Object... args) {
        return LocaleHelper.str(this, resId, args);
    }

    // ---------------- 通知 ----------------

    private void createChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                str(R.string.translate_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(str(R.string.translate_notif_channel_desc));
        manager.createNotificationChannel(channel);
    }

    private void startAsForeground() {
        try {
            startForeground(NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (Throwable t) {
            try {
                startForeground(NOTIF_ID, buildNotification());
            } catch (Throwable t2) {
                stopSelf();
            }
        }
    }

    private Notification buildNotification() {
        Intent contentIntent = new Intent(this, TranslateSettingsActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, TranslateService.class).setAction(ACTION_STOP);
        PendingIntent stop = PendingIntent.getService(this, 3, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(str(R.string.translate_notif_title))
                .setContentText(str(R.string.translate_notif_text))
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notification),
                        str(R.string.translate_notif_stop),
                        stop).build())
                .build();
    }
}
