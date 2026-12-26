package com.vrcdevicecheck.osc;

import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.vrcdevicecheck.osc.data.AppSettings;
import com.vrcdevicecheck.osc.theme.ThemeManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 卡片排序：按住每行右侧 ≡ 上下拖动调整主界面卡片的显示顺序。
 * 「还原」把列表恢复成默认顺序（还没保存），「保存」写入本机配置并返回；
 * 主界面回到前台时会自动按新顺序重排。
 */
public class CardOrderActivity extends BaseActivity {

    private AppSettings settings;
    private LinearLayout listContainer;
    private final Map<View, String> rowKeys = new HashMap<View, String>();
    private int handleSlop;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.card_order_title);
        settings = new AppSettings(this);
        handleSlop = Math.max(4, dp(4));
        buildUi();
        rebuildRows(settings.getCardOrder());
        ThemeManager.apply(this);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(14);
        root.setPadding(padding, padding, padding, padding);

        TextView hint = new TextView(this);
        hint.setTextSize(12f);
        hint.setTextColor(getColor(R.color.text_secondary));
        hint.setLineSpacing(dp(2), 1f);
        hint.setText(R.string.card_order_hint);
        root.addView(hint);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollParams.topMargin = dp(10);
        root.addView(scroll, scrollParams);

        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);

        Button reset = new Button(this);
        reset.setText(R.string.card_order_reset);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rebuildRows(new ArrayList<String>(Arrays.asList(AppSettings.DEFAULT_CARD_ORDER)));
                toast(getString(R.string.card_order_reset_done));
            }
        });
        buttonRow.addView(reset, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button save = new Button(this);
        save.setText(R.string.card_order_save);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                settings.setCardOrder(currentOrder());
                toast(getString(R.string.card_order_saved));
                finish();
            }
        });
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        saveParams.leftMargin = dp(8);
        buttonRow.addView(save, saveParams);

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(10);
        root.addView(buttonRow, rowParams);

        setContentView(root);
    }

    private void rebuildRows(List<String> order) {
        listContainer.removeAllViews();
        rowKeys.clear();
        for (int i = 0; i < order.size(); i++) {
            final String key = order.get(i);
            final LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(14), dp(6), dp(14));
            // 交给 ThemeManager 按当前主题重上卡片底色
            row.setTag("card");
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(getColor(R.color.card_bg));
            bg.setCornerRadius(dp(8));
            bg.setStroke(dp(1), getColor(R.color.divider));
            row.setBackground(bg);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = i == 0 ? 0 : dp(8);
            row.setLayoutParams(rowParams);
            rowKeys.put(row, key);

            TextView name = new TextView(this);
            name.setText(cardLabel(key));
            name.setTextSize(15f);
            name.setTextColor(getColor(R.color.text_primary));
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView handle = new TextView(this);
            handle.setText("≡");
            handle.setTextSize(26f);
            handle.setGravity(Gravity.CENTER);
            handle.setPadding(dp(12), dp(2), dp(12), dp(2));
            handle.setTextColor(getColor(R.color.text_secondary));
            handle.setContentDescription(getString(R.string.card_order_handle_desc));
            handle.setOnTouchListener(new DragTouchListener(row));
            row.addView(handle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            listContainer.addView(row);
        }
    }

    private final class DragTouchListener implements View.OnTouchListener {
        private final LinearLayout row;
        private float downRawY;
        private boolean dragging;

        DragTouchListener(LinearLayout row) {
            this.row = row;
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawY = event.getRawY();
                    dragging = false;
                    row.setAlpha(0.55f);
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float y = event.getRawY();
                    if (!dragging && Math.abs(y - downRawY) < handleSlop) return true;
                    dragging = true;
                    int from = listContainer.indexOfChild(row);
                    if (from < 0) return true;
                    for (int i = 0; i < listContainer.getChildCount(); i++) {
                        View other = listContainer.getChildAt(i);
                        if (other == row) continue;
                        int[] loc = new int[2];
                        other.getLocationOnScreen(loc);
                        float mid = loc[1] + other.getHeight() / 2f;
                        if ((from < i && y > mid) || (from > i && y < mid)) {
                            listContainer.removeView(row);
                            listContainer.addView(row, i);
                            break;
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    row.setAlpha(1f);
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    return true;
                default:
                    return false;
            }
        }
    }

    private List<String> currentOrder() {
        List<String> order = new ArrayList<String>();
        for (int i = 0; i < listContainer.getChildCount(); i++) {
            String key = rowKeys.get(listContainer.getChildAt(i));
            if (key != null) order.add(key);
        }
        return order;
    }

    private String cardLabel(String key) {
        if ("connection".equals(key)) return getString(R.string.card_connection);
        if ("relay".equals(key)) return getString(R.string.card_relay);
        if ("privilege".equals(key)) return getString(R.string.card_privilege);
        if ("fields".equals(key)) return getString(R.string.card_fields);
        if ("control".equals(key)) return getString(R.string.card_control);
        if ("translate".equals(key)) return getString(R.string.card_translate);
        if ("preview".equals(key)) return getString(R.string.card_preview);
        if ("log".equals(key)) return getString(R.string.card_log);
        return key;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
