package com.vrcdevicecheck.osc.osc;

import android.content.Context;

/**
 * Chatbox 统一出口（翻译用）。
 *
 * 设计目的：
 * 1. 任意两条 /chatbox/input 间隔至少 2 秒（旧的「5 秒 5 条 + 30 秒冷却」口径虽然 2026.2.1 已放宽，
 *    但官方没有公布新阈值，保守节流最稳）；
 * 2. 提供一个全局的「最近一次发送时间」，让设备上报 / 歌词上报在恢复后也能错开；
 * 3. 调用方必须在子线程调用（sleep 等待间隔会阻塞当前线程）。
 *
 * 设备上报 ReporterService 仍然用自己的 OscSender 发（保持原逻辑不变），
 * 只在发送成功后调 noteExternalSend() 同步时间戳。
 */
public final class ChatboxArbiter {

    /** 两条 Chatbox 消息的最小间隔 */
    public static final long MIN_GAP_MS = 2000L;

    private static final Object LOCK = new Object();
    private static final Object TYPING_LOCK = new Object();

    private static long lastSendAt = 0L;
    private static final OscSender SENDER = new OscSender();
    private static final OscSender TYPING_SENDER = new OscSender();

    private ChatboxArbiter() {
    }

    /** 其他发送方（设备上报 / 歌词）成功发出后调用，让翻译发送时能避让 */
    public static void noteExternalSend() {
        synchronized (LOCK) {
            lastSendAt = System.currentTimeMillis();
        }
    }

    /**
     * 发送一条 Chatbox 文本。阻塞到满足 2 秒间隔后再发。
     *
     * @param notification 是否带提示音
     */
    public static OscSender.Result sendText(Context context, String host, int port,
                                            String text, boolean notification) {
        if (text == null || text.trim().isEmpty()) {
            return OscSender.Result.failure("empty text");
        }
        synchronized (LOCK) {
            long wait = lastSendAt + MIN_GAP_MS - System.currentTimeMillis();
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] packet = OscEncoder.chatboxInput(text, true, notification);
            OscSender.Result result = SENDER.send(context, host, port, packet);
            if (result.ok) {
                lastSendAt = System.currentTimeMillis();
            }
            return result;
        }
    }

    /** 「正在输入」指示，不占消息额度、不等 2 秒间隔 */
    public static void sendTyping(Context context, String host, int port, boolean typing) {
        if (host == null || host.trim().isEmpty()) return;
        if (port < 1 || port > 65535) return;
        synchronized (TYPING_LOCK) {
            try {
                TYPING_SENDER.send(context, host, port, OscEncoder.chatboxTyping(typing));
            } catch (Throwable ignored) {
                // 指示器失败不影响正文
            }
        }
    }
}
