package com.vrcdevicecheck.osc.osc;

import java.util.ArrayList;
import java.util.List;

/**
 * VRChat Chatbox 文本格式化与限长（纯逻辑，无 Android 依赖，可跑 JVM 单测）。
 *
 * VRChat 官方 Wiki：/chatbox/input 的文本上限 144 字符、最多 9 行，支持 UTF-8。
 * 超出部分会被客户端截断，不会自动拆条，所以发送前必须自己压到 144 字符以内。
 */
public final class ChatboxFormatter {

    /** VRChat Chatbox 单条文本上限（Unicode 码点） */
    public static final int MAX_CHARS = 144;
    /** VRChat Chatbox 最多行数 */
    public static final int MAX_LINES = 9;

    private ChatboxFormatter() {
    }

    /**
     * @param source      原文（识别结果），可为空
     * @param translation 译文
     * @param bilingual   true 显示「原文 + 换行 + 译文」；false 只显示译文
     */
    public static String format(String source, String translation, boolean bilingual) {
        String src = collapse(source);
        String trans = collapse(translation);
        if (trans.isEmpty()) {
            return truncate(src, MAX_CHARS);
        }
        if (!bilingual) {
            return truncateWithEllipsis(trans, MAX_CHARS);
        }
        if (src.isEmpty()) {
            return truncate(trans, MAX_CHARS);
        }
        int srcLen = codePointLength(src);
        int transLen = codePointLength(trans);
        // 原文 + '\n' + 译文
        if (srcLen + 1 + transLen <= MAX_CHARS) {
            return src + "\n" + trans;
        }
        if (transLen <= MAX_CHARS) {
            // 优先保译文，原文按剩余空间截断；剩余太短就只发译文，避免只留一个字的原文
            int budget = MAX_CHARS - 1 - transLen;
            if (budget >= 8) {
                return truncateWithEllipsis(src, budget) + "\n" + trans;
            }
            return trans;
        }
        // 译文本身就超长：只发截断后的译文
        return truncateWithEllipsis(trans, MAX_CHARS);
    }

    /**
     * 多语言模式：第一行原文，后面每行一种译文（顺序由调用方给定，界面固定为 英→日→韩→俄）。
     * 总码点数不超过 144、行数不超过 9；放不下时按行均分剩余空间截断并加省略号，
     * 短行用不完的空间留给后面的行，尽量保证每种所选语言都能显示出来。
     */
    public static String formatMultilingual(String source, List<String> translations) {
        List<String> lines = new ArrayList<String>();
        String src = collapse(source);
        if (!src.isEmpty()) lines.add(src);
        if (translations != null) {
            for (String t : translations) {
                String c = collapse(t);
                if (!c.isEmpty()) lines.add(c);
            }
        }
        if (lines.isEmpty()) return "";
        if (lines.size() > MAX_LINES) {
            lines = new ArrayList<String>(lines.subList(0, MAX_LINES));
        }
        int n = lines.size();
        int total = n - 1;
        boolean fits = true;
        for (String line : lines) {
            total += codePointLength(line);
            if (total > MAX_CHARS) {
                fits = false;
                break;
            }
        }
        if (fits) {
            StringBuilder all = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (i > 0) all.append('\n');
                all.append(lines.get(i));
            }
            return all.toString();
        }
        StringBuilder sb = new StringBuilder();
        int remainingBudget = MAX_CHARS - (n - 1);
        for (int i = 0; i < n; i++) {
            int remainingLines = n - i;
            int allot = Math.max(2, remainingBudget / remainingLines);
            String line = lines.get(i);
            String out = codePointLength(line) <= allot ? line : truncateWithEllipsis(line, allot);
            if (i > 0) sb.append('\n');
            sb.append(out);
            remainingBudget -= codePointLength(out);
        }
        return sb.toString();
    }

    /** 去掉换行、压缩连续空白；Chatbox 里单行更稳，原文/译文统一在这里清洗 */
    public static String collapse(String text) {
        if (text == null) return "";
        String cleaned = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        StringBuilder sb = new StringBuilder(cleaned.length());
        boolean lastSpace = false;
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            boolean space = Character.isWhitespace(c);
            if (space) {
                if (!lastSpace) sb.append(' ');
                lastSpace = true;
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        return sb.toString().trim();
    }

    public static int codePointLength(String text) {
        if (text == null) return 0;
        return text.codePointCount(0, text.length());
    }

    /** 按 Unicode 码点截断（不拆 emoji 代理对），不加省略号 */
    public static String truncate(String text, int maxCodePoints) {
        if (text == null) return "";
        if (maxCodePoints <= 0) return "";
        int len = codePointLength(text);
        if (len <= maxCodePoints) return text;
        int end = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, end);
    }

    /** 超长时优先在词边界截断，并在末尾加省略号 */
    public static String truncateWithEllipsis(String text, int maxCodePoints) {
        if (text == null) return "";
        if (maxCodePoints <= 0) return "";
        int len = codePointLength(text);
        if (len <= maxCodePoints) return text;
        if (maxCodePoints == 1) return "…";
        String cut = truncate(text, maxCodePoints - 1);
        int lastSpace = cut.lastIndexOf(' ');
        // 只在词边界落在后半段时才切到词边界，避免英文长句被砍掉一大半
        if (lastSpace > cut.length() / 2) {
            cut = cut.substring(0, lastSpace);
        }
        cut = cut.trim();
        if (cut.isEmpty()) cut = truncate(text, maxCodePoints - 1).trim();
        return cut + "…";
    }
}
