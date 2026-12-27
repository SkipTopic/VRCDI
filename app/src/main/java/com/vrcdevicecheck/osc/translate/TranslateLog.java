package com.vrcdevicecheck.osc.translate;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedList;
import java.util.Locale;

/**
 * 语音翻译调试日志。
 *
 * - 内存环形缓冲最近 {@link #MAX_LINES} 行；
 * - 同时追加写本机文件 files/translate_debug.log（上限约 250 KB，超出自动裁剪旧内容）；
 * - 同时输出到 logcat（TAG 前缀 VRCDI-Tr-）；
 * - 绝不写 API Key、不保存录音，也不写识别原文 / 译文内容（只写长度、耗时与错误信息），
 *   因为设置页允许用户把这份日志分享给开发者排查问题。
 *
 * 设置页可以查看 / 复制 / 分享 / 清空。
 */
public final class TranslateLog {

    public static final int MAX_LINES = 500;
    private static final long MAX_FILE_BYTES = 250L * 1024L;
    private static final Object LOCK = new Object();

    private static final LinkedList<String> LINES = new LinkedList<String>();
    private static final SimpleDateFormat TIME =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static File logFile;

    private TranslateLog() {
    }

    public static void init(Context context) {
        if (logFile == null) {
            logFile = new File(context.getApplicationContext().getFilesDir(), "translate_debug.log");
        }
    }

    public static void i(String tag, String message) {
        write('I', tag, message, null);
    }

    public static void w(String tag, String message) {
        write('W', tag, message, null);
    }

    public static void e(String tag, String message, Throwable t) {
        write('E', tag, message, t);
    }

    private static void write(char level, String tag, String message, Throwable t) {
        String line = TIME.format(new Date()) + " " + level + "/" + tag + ": "
                + (message == null ? "" : message)
                + (t == null ? "" : " | " + t.getClass().getSimpleName() + ": " + t.getMessage());
        try {
            if (level == 'E') Log.e("VRCDI-Tr-" + tag, line);
            else if (level == 'W') Log.w("VRCDI-Tr-" + tag, line);
            else Log.i("VRCDI-Tr-" + tag, line);
        } catch (Throwable ignored) {
        }
        synchronized (LOCK) {
            LINES.addLast(line);
            while (LINES.size() > MAX_LINES) LINES.removeFirst();
            appendToFileLocked(line);
        }
    }

    private static void appendToFileLocked(String line) {
        if (logFile == null) return;
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(logFile, true);
            out.write((line + "\n").getBytes("UTF-8"));
            out.flush();
        } catch (Throwable ignored) {
            return;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            if (logFile.length() > MAX_FILE_BYTES) {
                FileInputStream in = new FileInputStream(logFile);
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] tmp = new byte[8192];
                int n;
                while ((n = in.read(tmp)) != -1) buf.write(tmp, 0, n);
                in.close();
                byte[] all = buf.toByteArray();
                int keep = (int) (MAX_FILE_BYTES / 2);
                int start = Math.max(0, all.length - keep);
                while (start < all.length && all[start] != '\n') start++;
                if (start < all.length) start++;
                FileOutputStream rewrite = new FileOutputStream(logFile, false);
                rewrite.write(all, start, all.length - start);
                rewrite.flush();
                rewrite.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 最近 maxLines 行（新的在最后） */
    public static String tail(int maxLines) {
        synchronized (LOCK) {
            int skip = Math.max(0, LINES.size() - maxLines);
            StringBuilder sb = new StringBuilder();
            int i = 0;
            for (String line : LINES) {
                if (i++ < skip) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            return sb.toString();
        }
    }

    public static String exportText() {
        String tail = tail(MAX_LINES);
        return tail.isEmpty() ? "(no log)" : tail;
    }

    public static File getFile() {
        return logFile;
    }

    public static void clear() {
        synchronized (LOCK) {
            LINES.clear();
            if (logFile != null && logFile.exists()) {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    logFile.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
