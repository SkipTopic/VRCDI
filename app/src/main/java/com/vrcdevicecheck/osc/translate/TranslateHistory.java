package com.vrcdevicecheck.osc.translate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

/**
 * 最近 20 条翻译记录，只存在内存里：退出进程即清空，不落盘。
 * 用于悬浮小面板回看和设置页排查，不保存音频。
 */
public final class TranslateHistory {

    public static final int MAX_ENTRIES = 20;

    public static final class Entry {
        public final long timeMs;
        public final boolean reverse;
        public final String source;
        public final String translation;

        Entry(long timeMs, boolean reverse, String source, String translation) {
            this.timeMs = timeMs;
            this.reverse = reverse;
            this.source = source == null ? "" : source;
            this.translation = translation == null ? "" : translation;
        }
    }

    private static final LinkedList<Entry> ENTRIES = new LinkedList<Entry>();

    private TranslateHistory() {
    }

    public static void add(boolean reverse, String source, String translation) {
        synchronized (ENTRIES) {
            ENTRIES.addFirst(new Entry(System.currentTimeMillis(), reverse, source, translation));
            while (ENTRIES.size() > MAX_ENTRIES) ENTRIES.removeLast();
        }
    }

    public static List<Entry> snapshot() {
        synchronized (ENTRIES) {
            return Collections.unmodifiableList(new ArrayList<Entry>(ENTRIES));
        }
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }
}
