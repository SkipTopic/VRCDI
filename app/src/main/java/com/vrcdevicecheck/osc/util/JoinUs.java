package com.vrcdevicecheck.osc.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.vrcdevicecheck.osc.R;

/**
 * 「加入我们」弹窗：Discord 服务器、Telegram 群组与 QQ 群。
 *
 * 交互：
 *   - Discord / Telegram 链接是可点击超链接，点击用系统浏览器打开；
 *   - QQ 群号显示为蓝色，点击即复制到剪贴板。
 *
 * 中文界面显示 Discord + Telegram + QQ 群；其他语言只显示 Discord + Telegram
 * （国外基本不用 QQ）。
 */
public final class JoinUs {

    public static final String DISCORD = "https://discord.gg/ayjFK4KwC";
    public static final String TELEGRAM = "https://t.me/VRCDI";
    public static final String QQ_GROUP = "1134428559";

    /** 可点击文字用的蓝色，不依赖主题，深色/浅色背景下都能看清 */
    private static final int LINK_COLOR = Color.parseColor("#4FC3F7");

    private JoinUs() {
    }

    public static void show(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        String language = LocaleHelper.getLanguage(activity);
        boolean zh = "zh".equals(language);

        // 先用纯文本拼出完整内容，再按位置给链接与群号套 Span。
        // join_us_body 带 %3$s，no_qq 只用到前两个参数，多余的会被忽略。
        String intro = zh
                ? activity.getString(R.string.join_us_body, DISCORD, TELEGRAM, QQ_GROUP)
                : activity.getString(R.string.join_us_body_no_qq, DISCORD, TELEGRAM);
        final String body = intro;
        SpannableString span = new SpannableString(body);

        addUrlSpan(span, body, DISCORD);
        addUrlSpan(span, body, TELEGRAM);
        if (zh) addQqCopySpan(activity, span, body, QQ_GROUP);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.join_us_title)
                .setPositiveButton(R.string.join_us_ok, null)
                .setMessage(span)
                .create();
        dialog.show();

        // AlertDialog 的消息区是 TextView，套完 Span 必须开 MovementMethod 才可点
        if (dialog.findViewById(android.R.id.message) instanceof TextView) {
            TextView message = (TextView) dialog.findViewById(android.R.id.message);
            message.setMovementMethod(LinkMovementMethod.getInstance());
            message.setHighlightColor(Color.TRANSPARENT);
        }
    }

    /** 把出现的第 url 个 url 变成可点击的超链接 */
    private static void addUrlSpan(SpannableString span, String body, final String url) {
        int start = body.indexOf(url);
        if (start < 0) return;
        ClickableSpan clickable = new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                AboutLinks.open(widget.getContext(), url);
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setColor(LINK_COLOR);
                ds.setUnderlineText(true);
            }
        };
        span.setSpan(clickable, start, start + url.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        // 顺带补一个 URLSpan 让无障碍服务识别为链接
        span.setSpan(new URLSpan(url), start, start + url.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** QQ 群号：蓝色、点击复制 */
    private static void addQqCopySpan(final Activity activity, SpannableString span,
                                      String body, final String qq) {
        int start = body.indexOf(qq);
        if (start < 0) return;
        ClickableSpan clickable = new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                copyText(activity, qq);
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setColor(LINK_COLOR);
                ds.setUnderlineText(false);
            }
        };
        span.setSpan(clickable, start, start + qq.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static void copyText(Context context, String text) {
        if (context == null) return;
        try {
            ClipboardManager manager =
                    (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager != null) {
                manager.setPrimaryClip(ClipData.newPlainText("QQ", text));
            }
            Toast.makeText(context, context.getString(R.string.join_qq_copied, text),
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(context, context.getString(R.string.join_qq_copy_failed),
                    Toast.LENGTH_SHORT).show();
        }
    }
}
