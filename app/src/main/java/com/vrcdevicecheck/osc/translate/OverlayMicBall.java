package com.vrcdevicecheck.osc.translate;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.vrcdevicecheck.osc.R;

import java.util.List;

/**
 * 悬浮麦克风球 + 可展开小面板（纯代码构建 View，不依赖 AndroidX）。
 *
 * 交互：
 *  - 点按模式（TRIGGER_AUTO）：点一下球 = 开始/结束正向录音；长按 0.5 秒 = 展开/收起面板
 *  - 按住模式（TRIGGER_HOLD）：按住球说话、松手结束；轻点一下 = 展开/收起面板
 *  - 面板：状态文字、反向监听开关、最近译文（最近 3 条）
 *  - 拖动球：按住拖动可移动位置，松手后位置记到设置里
 *
 * 需要 SYSTEM_ALERT_WINDOW；没有权限时 show() 返回 false，由 Service 决定如何提示。
 */
public class OverlayMicBall {

    public static final int STATE_IDLE = 0;
    public static final int STATE_RECORDING = 1;
    public static final int STATE_PROCESSING = 2;
    public static final int STATE_ERROR = 3;
    public static final int STATE_REVERSE_ON = 4;

    public interface Callback {
        void onForwardTap();

        void onHoldStart();

        void onHoldEnd();

        void onHoldCancel();

        void onReverseToggle(boolean on);
    }

    private final Context context;
    private final Callback callback;
    private final TranslateSettings settings;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final LinearLayout root;
    private final FrameLayout ball;
    private final GradientDrawable ballBg;
    private final LinearLayout panel;
    private final TextView statusView;
    private final CheckBox reverseCheck;
    private final TextView historyView;

    private WindowManager.LayoutParams params;
    private boolean shown;
    private int triggerMode;
    private boolean suppressReverseCallback;
    private int ballState = STATE_IDLE;

    public OverlayMicBall(Context context, TranslateSettings settings, Callback callback) {
        this.context = context;
        this.settings = settings;
        this.callback = callback;
        this.wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.triggerMode = settings.getTriggerMode();

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);

        // ---- 悬浮球 ----
        ball = new FrameLayout(context);
        int size = dp(56);
        LinearLayout.LayoutParams ballParams = new LinearLayout.LayoutParams(size, size);
        ballBg = new GradientDrawable();
        ballBg.setShape(GradientDrawable.OVAL);
        ballBg.setColor(0xCC0277BD);
        ball.setBackground(ballBg);
        ball.setElevation(dp(4));
        ball.setContentDescription(context.getString(R.string.translate_ball_desc));
        ball.setOnTouchListener(new BallTouchListener());

        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_mic);
        icon.setColorFilter(Color.WHITE);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(dp(28), dp(28));
        iconParams.gravity = Gravity.CENTER;
        ball.addView(icon, iconParams);

        root.addView(ball, ballParams);

        // ---- 展开面板 ----
        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setVisibility(View.GONE);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(0xE61E2429);
        panelBg.setCornerRadius(dp(14));
        panel.setBackground(panelBg);
        int pPad = dp(12);
        panel.setPadding(pPad, dp(10), pPad, dp(10));

        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(dp(238),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        panelParams.setMarginStart(dp(6));
        root.addView(panel, panelParams);

        // 标题行
        LinearLayout titleRow = new LinearLayout(context);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(context);
        title.setText(R.string.translate_panel_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titleRow.addView(title, titleParams);

        TextView close = new TextView(context);
        close.setText("×");
        close.setTextColor(0xCCFFFFFF);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        close.setPadding(dp(10), 0, dp(2), dp(4));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPanelExpanded(false);
            }
        });
        titleRow.addView(close);
        panel.addView(titleRow);

        // 状态
        statusView = new TextView(context);
        statusView.setTextColor(0xCCFFFFFF);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusView.setLineSpacing(dp(2), 1f);
        statusView.setPadding(0, dp(4), 0, dp(2));
        statusView.setText(R.string.translate_status_idle);
        panel.addView(statusView);

        // 反向监听开关
        reverseCheck = new CheckBox(context);
        reverseCheck.setText(R.string.translate_reverse_listen);
        reverseCheck.setTextColor(Color.WHITE);
        reverseCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        reverseCheck.setPadding(0, dp(2), 0, dp(2));
        reverseCheck.setChecked(settings.isReverseOn());
        reverseCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (suppressReverseCallback) return;
                callback.onReverseToggle(isChecked);
            }
        });
        panel.addView(reverseCheck);

        // 最近译文
        historyView = new TextView(context);
        historyView.setTextColor(0xDDFFFFFF);
        historyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        historyView.setLineSpacing(dp(2), 1f);
        historyView.setPadding(0, dp(4), 0, 0);
        panel.addView(historyView);
        renderHistory();
    }

    // ---------------- 对外控制（主线程调用） ----------------

    public boolean show() {
        if (shown) return true;
        try {
            params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    // 必须带 NOT_TOUCH_MODAL：否则窗口外点击可能被悬浮窗吞掉，导致手机其他区域点不动
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(0, settings.getOverlayX());
            params.y = Math.max(0, settings.getOverlayY() < 0 ? dp(180) : settings.getOverlayY());
            wm.addView(root, params);
            shown = true;
            TranslateLog.i("Overlay", "shown x=" + params.x + " y=" + params.y);
            return true;
        } catch (Throwable t) {
            shown = false;
            TranslateLog.e("Overlay", "show failed (overlay permission / OEM restriction?)", t);
            return false;
        }
    }

    public void hide() {
        if (!shown) return;
        try {
            settings.saveOverlayPosition(params.x, params.y);
            wm.removeView(root);
        } catch (Throwable ignored) {
        }
        shown = false;
    }

    public boolean isShown() {
        return shown;
    }

    public void setTriggerMode(int mode) {
        this.triggerMode = mode;
    }

    public void setBallState(int state, String statusText) {
        this.ballState = state;
        int color;
        switch (state) {
            case STATE_RECORDING:
                color = 0xCCD32F2F;
                break;
            case STATE_PROCESSING:
                color = 0xCCB26A00;
                break;
            case STATE_ERROR:
                color = 0xCCB71C1C;
                break;
            case STATE_REVERSE_ON:
                color = 0xCC2E7D32;
                break;
            case STATE_IDLE:
            default:
                color = 0xCC0277BD;
                break;
        }
        ballBg.setColor(color);
        if (statusText != null) statusView.setText(statusText);
    }

    public void setStatus(String statusText) {
        if (statusText != null) statusView.setText(statusText);
    }

    /** 设置是否允许反向开关（没填 Key 时可禁用） */
    public void setReverseEnabled(boolean enabled) {
        reverseCheck.setEnabled(enabled);
        reverseCheck.setAlpha(enabled ? 1f : 0.5f);
    }

    /** 不触发回调地同步反向开关显示（从设置页返回 / 服务校正时用） */
    public void setReverseChecked(boolean checked) {
        suppressReverseCallback = true;
        reverseCheck.setChecked(checked);
        suppressReverseCallback = false;
        if (checked && ballState == STATE_IDLE) {
            ballBg.setColor(0xCC2E7D32);
        } else if (!checked && ballState == STATE_IDLE) {
            ballBg.setColor(0xCC0277BD);
        }
    }

    public boolean isPanelExpanded() {
        return panel.getVisibility() == View.VISIBLE;
    }

    public void setPanelExpanded(boolean expanded) {
        panel.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (expanded) {
            renderHistory();
            main.post(new Runnable() {
                @Override
                public void run() {
                    clampIntoScreen();
                }
            });
        }
    }

    /** 刷新最近译文（最近 3 条，正向 ▶ / 反向 ◀） */
    public void renderHistory() {
        List<TranslateHistory.Entry> list = TranslateHistory.snapshot();
        if (list.isEmpty()) {
            historyView.setText(R.string.translate_history_empty);
            return;
        }
        StringBuilder sb = new StringBuilder();
        int count = Math.min(3, list.size());
        for (int i = 0; i < count; i++) {
            TranslateHistory.Entry e = list.get(i);
            if (i > 0) sb.append("\n\n");
            sb.append(e.reverse ? "◀ " : "▶ ");
            sb.append(shorten(e.source, 40));
            sb.append("\n   ");
            sb.append(shorten(e.translation, 46));
        }
        historyView.setText(sb.toString());
    }

    // ---------------- 内部 ----------------

    private void clampIntoScreen() {
        if (!shown || params == null || root.getWidth() <= 0) return;
        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        int w = root.getWidth();
        int h = root.getHeight();
        boolean changed = false;
        if (params.x + w > screenW) {
            params.x = Math.max(0, screenW - w);
            changed = true;
        }
        if (params.y + h > screenH) {
            params.y = Math.max(0, screenH - h);
            changed = true;
        }
        if (changed) {
            try {
                wm.updateViewLayout(root, params);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String shorten(String text, int max) {
        if (text == null) return "";
        if (text.length() <= max) return text;
        return text.substring(0, max - 1) + "…";
    }

    private int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private class BallTouchListener implements View.OnTouchListener {
        private float downRawX;
        private float downRawY;
        private int downX;
        private int downY;
        private boolean moved;
        private boolean holdStarted;
        private long downTime;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downX = params == null ? 0 : params.x;
                    downY = params == null ? 0 : params.y;
                    moved = false;
                    holdStarted = false;
                    downTime = System.currentTimeMillis();
                    if (triggerMode == TranslateSettings.TRIGGER_HOLD) {
                        // 立刻开始采集，避免丢了第一个字；快速轻点会在抬起时取消并当作「打开面板」
                        callback.onHoldStart();
                        holdStarted = true;
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    int slop = dp(16);
                    if (!moved && (dx * dx + dy * dy) > slop * slop) {
                        moved = true;
                        if (holdStarted) {
                            callback.onHoldCancel();
                            holdStarted = false;
                        }
                    }
                    if (moved && params != null) {
                        int screenW = context.getResources().getDisplayMetrics().widthPixels;
                        int screenH = context.getResources().getDisplayMetrics().heightPixels;
                        params.x = Math.max(0, Math.min(downX + (int) dx, Math.max(0, screenW - dp(56))));
                        params.y = Math.max(0, Math.min(downY + (int) dy, Math.max(0, screenH - dp(56))));
                        try {
                            wm.updateViewLayout(root, params);
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (moved) {
                        if (params != null) settings.saveOverlayPosition(params.x, params.y);
                        return true;
                    }
                    long held = System.currentTimeMillis() - downTime;
                    if (triggerMode == TranslateSettings.TRIGGER_HOLD) {
                        if (holdStarted) {
                            holdStarted = false;
                            if (held >= 180) {
                                callback.onHoldEnd();
                            } else {
                                callback.onHoldCancel();
                                togglePanel();
                            }
                        }
                    } else {
                        if (held >= 500) {
                            togglePanel();
                        } else {
                            callback.onForwardTap();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (holdStarted) {
                        holdStarted = false;
                        callback.onHoldCancel();
                    }
                    return true;
                default:
                    return false;
            }
        }

        private void togglePanel() {
            setPanelExpanded(!isPanelExpanded());
        }
    }
}
