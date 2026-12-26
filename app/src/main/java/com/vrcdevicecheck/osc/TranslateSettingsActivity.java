package com.vrcdevicecheck.osc;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.vrcdevicecheck.osc.theme.ThemeManager;
import com.vrcdevicecheck.osc.translate.DeepSeekClient;
import com.vrcdevicecheck.osc.translate.TranslateErrors;
import com.vrcdevicecheck.osc.translate.TranslateLog;
import com.vrcdevicecheck.osc.translate.TranslateService;
import com.vrcdevicecheck.osc.translate.TranslateSettings;

/**
 * 语音翻译设置页。
 *
 * 启动语音翻译的要求（按顺序）：
 *  1. 填好 DeepSeek API Key（只存在本机）；
 *  2. 授予录音权限（运行时权限）；
 *  3. 授予悬浮窗权限（SYSTEM_ALERT_WINDOW，跳系统设置授予）；
 *  4. 由本页（可见 Activity）启动 TranslateService——麦克风类型的前台服务必须从可见界面启动。
 *
 * 悬浮球只负责开始/停止录音，不会从后台另起服务。
 */
public class TranslateSettingsActivity extends BaseActivity {

    private static final int REQ_MIC = 3001;

    private TranslateSettings ts;
    private LinearLayout formRoot;
    private Switch enableSwitch;
    private EditText keyInput;
    private EditText limitInput;
    private CheckBox showKeyCheck;
    private TextView testStatus;
    private TextView permStatus;
    private TextView quotaStatus;
    private TextView logView;
    private Button testButton;

    private boolean suppressEnable;
    private boolean pendingEnable;
    private boolean waitingOverlay;
    private boolean skipSyncOnce;
    private boolean testing;

    private final Handler main = new Handler(Looper.getMainLooper());

    // ---------------- 生命周期 ----------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.translate_title);
        ts = new TranslateSettings(this);
        TranslateLog.init(this);
        TranslateLog.i("UI", "TranslateSettingsActivity opened");
        buildUi();
        refreshPermissions();
        refreshQuota();
        syncSwitchWithService();
        ThemeManager.apply(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPermissions();
        refreshQuota();
        refreshLogView();
        if (waitingOverlay) {
            waitingOverlay = false;
            if (pendingEnable && hasMicPermission() && canDrawOverlay()) {
                doEnableService();
            } else if (pendingEnable) {
                pendingEnable = false;
                resetEnableSwitch();
                toast(getString(R.string.translate_err_overlay_permission));
            }
        }
        if (skipSyncOnce) {
            skipSyncOnce = false;
        } else if (!pendingEnable && !suppressEnable) {
            syncSwitchWithService();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_MIC) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        refreshPermissions();
        if (granted) {
            if (pendingEnable) continueAfterMic();
        } else if (pendingEnable) {
            pendingEnable = false;
            resetEnableSwitch();
            toast(getString(R.string.translate_err_no_mic_permission));
        }
    }

    // ---------------- 界面构建 ----------------

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(14);
        root.setPadding(padding, padding, padding, padding);
        scroll.addView(root);
        formRoot = root;

        // 简介
        TextView intro = new TextView(this);
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.text_secondary));
        intro.setLineSpacing(dp(2), 1f);
        intro.setText(R.string.translate_intro);
        root.addView(intro);

        // ---- API Key ----
        root.addView(sectionTitle(R.string.translate_section_key), topMargin(14));

        keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setTextSize(13f);
        keyInput.setHint(R.string.translate_key_hint);
        keyInput.setText(ts.getApiKey());
        root.addView(keyInput, matchWrap());

        showKeyCheck = new CheckBox(this);
        showKeyCheck.setText(R.string.translate_show_key);
        showKeyCheck.setTextSize(13f);
        showKeyCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                int sel = keyInput.getSelectionEnd();
                keyInput.setInputType(isChecked
                        ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                if (sel >= 0) keyInput.setSelection(Math.min(sel, keyInput.getText().length()));
            }
        });
        root.addView(showKeyCheck);

        LinearLayout keyRow = new LinearLayout(this);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        Button saveKeyButton = new Button(this);
        saveKeyButton.setText(R.string.common_save);
        saveKeyButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveKey();
                toast(getString(R.string.translate_key_saved));
            }
        });
        keyRow.addView(saveKeyButton, weightWrap(1f));

        testButton = new Button(this);
        testButton.setText(R.string.translate_test);
        testButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runConnectionTest();
            }
        });
        keyRow.addView(testButton, weightWrap(1f));
        root.addView(keyRow, topMargin(6));

        testStatus = new TextView(this);
        testStatus.setTextSize(12f);
        testStatus.setLineSpacing(dp(2), 1f);
        testStatus.setTextColor(getColor(R.color.text_secondary));
        root.addView(testStatus, topMargin(4));

        TextView keyNote = new TextView(this);
        keyNote.setTextSize(11f);
        keyNote.setTextColor(getColor(R.color.text_secondary));
        keyNote.setLineSpacing(dp(2), 1f);
        keyNote.setText(R.string.translate_key_local_note);
        root.addView(keyNote, topMargin(2));

        // ---- 总开关 ----
        root.addView(sectionTitle(R.string.translate_section_switch), topMargin(16));

        enableSwitch = new Switch(this);
        enableSwitch.setText(R.string.translate_enable_switch);
        enableSwitch.setTextSize(14f);
        enableSwitch.setChecked(ts.isEnabled());
        enableSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (suppressEnable) return;
                if (isChecked) {
                    saveKey();
                    if (!ts.hasApiKey()) {
                        toast(getString(R.string.translate_enable_need_key));
                        resetEnableSwitch();
                        return;
                    }
                    pendingEnable = true;
                    requestEnableFlow();
                } else {
                    pendingEnable = false;
                    waitingOverlay = false;
                    TranslateLog.i("UI", "user toggled voice translate OFF");
                    TranslateService.stop(TranslateSettingsActivity.this);
                    ts.setEnabled(false);
                }
            }
        });
        root.addView(enableSwitch, topMargin(2));

        // ---- 权限 ----
        permStatus = new TextView(this);
        permStatus.setTextSize(12f);
        permStatus.setTextColor(getColor(R.color.text_secondary));
        permStatus.setLineSpacing(dp(2), 1f);
        root.addView(permStatus, topMargin(6));

        LinearLayout permRow = new LinearLayout(this);
        permRow.setOrientation(LinearLayout.HORIZONTAL);
        Button micButton = new Button(this);
        micButton.setText(R.string.translate_perm_grant_mic);
        micButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (hasMicPermission()) {
                    toast(getString(R.string.translate_perm_ok_toast));
                } else {
                    pendingEnable = false;
                    requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                }
            }
        });
        permRow.addView(micButton, weightWrap(1f));

        Button overlayButton = new Button(this);
        overlayButton.setText(R.string.translate_perm_grant_overlay);
        overlayButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (canDrawOverlay()) {
                    toast(getString(R.string.translate_perm_ok_toast));
                } else {
                    openOverlaySettings();
                }
            }
        });
        permRow.addView(overlayButton, weightWrap(1f));
        root.addView(permRow, topMargin(2));

        // ---- 语言 ----
        root.addView(sectionTitle(R.string.translate_section_language), topMargin(16));
        addLanguageSpinner(R.string.translate_src_label, TranslateSettings.SRC_CODES,
                ts.getForwardSrc(), new StringSetter() {
                    @Override
                    public void set(String value) {
                        ts.setForwardSrc(value);
                        TranslateService.onSettingsChanged();
                    }
                });
        addLanguageSpinner(R.string.translate_forward_dst_label, TranslateSettings.DST_CODES,
                ts.getForwardDst(), new StringSetter() {
                    @Override
                    public void set(String value) {
                        ts.setForwardDst(value);
                        TranslateService.onSettingsChanged();
                    }
                });
        addLanguageSpinner(R.string.translate_reverse_dst_label, TranslateSettings.DST_CODES,
                ts.getReverseDst(), new StringSetter() {
                    @Override
                    public void set(String value) {
                        ts.setReverseDst(value);
                        TranslateService.onSettingsChanged();
                    }
                });

        // ---- 触发方式 / 灵敏度 / 格式 ----
        root.addView(sectionTitle(R.string.translate_section_trigger), topMargin(16));
        addChoiceSpinner(R.string.translate_trigger_label,
                new int[]{R.string.translate_trigger_auto, R.string.translate_trigger_hold},
                ts.getTriggerMode(), new IntSetter() {
                    @Override
                    public void set(int value) {
                        ts.setTriggerMode(value);
                        TranslateService.onSettingsChanged();
                    }
                });
        addChoiceSpinner(R.string.translate_sensitivity_label,
                new int[]{R.string.translate_sens_high, R.string.translate_sens_mid, R.string.translate_sens_low},
                ts.getSensitivity(), new IntSetter() {
                    @Override
                    public void set(int value) {
                        ts.setSensitivity(value);
                        TranslateService.onSettingsChanged();
                    }
                });
        addChoiceSpinner(R.string.translate_format_label,
                new int[]{R.string.translate_format_translation, R.string.translate_format_bilingual},
                ts.getChatboxFormat(), new IntSetter() {
                    @Override
                    public void set(int value) {
                        ts.setChatboxFormat(value);
                        TranslateService.onSettingsChanged();
                    }
                });

        CheckBox pauseReport = new CheckBox(this);
        pauseReport.setText(R.string.translate_pause_report);
        pauseReport.setTextSize(13f);
        pauseReport.setChecked(ts.isPauseReportDuringTranslate());
        pauseReport.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                ts.setPauseReportDuringTranslate(isChecked);
            }
        });
        root.addView(pauseReport, topMargin(4));

        CheckBox reverseChatbox = new CheckBox(this);
        reverseChatbox.setText(R.string.translate_reverse_chatbox);
        reverseChatbox.setTextSize(13f);
        reverseChatbox.setChecked(ts.isReverseToChatbox());
        reverseChatbox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                ts.setReverseToChatbox(isChecked);
            }
        });
        root.addView(reverseChatbox, topMargin(2));

        // ---- 每日额度 ----
        root.addView(sectionTitle(R.string.translate_section_quota), topMargin(16));

        TextView limitLabel = new TextView(this);
        limitLabel.setTextSize(12f);
        limitLabel.setTextColor(getColor(R.color.text_primary));
        limitLabel.setText(R.string.translate_daily_limit_label);
        root.addView(limitLabel);

        LinearLayout limitRow = new LinearLayout(this);
        limitRow.setOrientation(LinearLayout.HORIZONTAL);
        limitInput = new EditText(this);
        limitInput.setSingleLine(true);
        limitInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        limitInput.setTextSize(13f);
        limitInput.setText(String.valueOf(ts.getDailyLimit()));
        limitRow.addView(limitInput, weightWrap(1f));

        Button saveLimit = new Button(this);
        saveLimit.setText(R.string.translate_save_limit);
        saveLimit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String raw = limitInput.getText() == null ? "" : limitInput.getText().toString().trim();
                int value = 0;
                if (!raw.isEmpty()) {
                    try {
                        value = Integer.parseInt(raw);
                    } catch (NumberFormatException e) {
                        value = 0;
                    }
                }
                ts.setDailyLimit(value);
                limitInput.setText(String.valueOf(ts.getDailyLimit()));
                refreshQuota();
                toast(getString(R.string.translate_limit_saved));
            }
        });
        limitRow.addView(saveLimit, weightWrap(1f));
        root.addView(limitRow, topMargin(2));

        quotaStatus = new TextView(this);
        quotaStatus.setTextSize(12f);
        quotaStatus.setTextColor(getColor(R.color.text_secondary));
        root.addView(quotaStatus, topMargin(4));

        // ---- 使用说明 ----
        root.addView(sectionTitle(R.string.translate_section_help), topMargin(16));
        TextView help = new TextView(this);
        help.setTextSize(12f);
        help.setLineSpacing(dp(3), 1f);
        help.setTextColor(getColor(R.color.text_secondary));
        help.setText(R.string.translate_help);
        root.addView(help, topMargin(2));

        // ---- 调试日志 ----
        root.addView(sectionTitle(R.string.translate_section_log), topMargin(18));

        TextView logHint = new TextView(this);
        logHint.setTextSize(11f);
        logHint.setLineSpacing(dp(2), 1f);
        logHint.setTextColor(getColor(R.color.text_secondary));
        logHint.setText(R.string.translate_log_hint);
        root.addView(logHint, topMargin(2));

        LinearLayout logRow1 = new LinearLayout(this);
        logRow1.setOrientation(LinearLayout.HORIZONTAL);
        Button refreshLog = new Button(this);
        refreshLog.setText(R.string.translate_log_refresh);
        refreshLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshLogView();
            }
        });
        logRow1.addView(refreshLog, weightWrap(1f));

        Button copyLog = new Button(this);
        copyLog.setText(R.string.translate_log_copy);
        copyLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyLogToClipboard();
            }
        });
        logRow1.addView(copyLog, weightWrap(1f));
        root.addView(logRow1, topMargin(4));

        LinearLayout logRow2 = new LinearLayout(this);
        logRow2.setOrientation(LinearLayout.HORIZONTAL);
        Button shareLog = new Button(this);
        shareLog.setText(R.string.translate_log_share);
        shareLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLogText();
            }
        });
        logRow2.addView(shareLog, weightWrap(1f));

        Button clearLog = new Button(this);
        clearLog.setText(R.string.translate_log_clear);
        clearLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TranslateLog.clear();
                refreshLogView();
            }
        });
        logRow2.addView(clearLog, weightWrap(1f));
        root.addView(logRow2, topMargin(2));

        logView = new TextView(this);
        logView.setTextSize(10f);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextColor(getColor(R.color.text_secondary));
        logView.setLineSpacing(dp(1), 1f);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(8), dp(8), dp(8), dp(8));
        android.graphics.drawable.GradientDrawable logBg = new android.graphics.drawable.GradientDrawable();
        logBg.setColor(0xFFF7F8FA);
        logBg.setCornerRadius(dp(8));
        logBg.setStroke(dp(1), 0xFFE2E6EA);
        logView.setBackground(logBg);
        root.addView(logView, topMargin(6));
        refreshLogView();

        setContentView(scroll);
    }

    private void refreshLogView() {
        if (logView == null) return;
        String text = TranslateLog.tail(120);
        logView.setText(text.isEmpty() ? getString(R.string.translate_log_empty) : text);
    }

    private void copyLogToClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            cm.setPrimaryClip(ClipData.newPlainText("VRCDI translate log", TranslateLog.exportText()));
            toast(getString(R.string.translate_log_copied));
        } catch (Throwable t) {
            toast(getString(R.string.translate_err_unknown, t.getClass().getSimpleName()));
        }
    }

    private void shareLogText() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "VRCDI translate log");
            send.putExtra(Intent.EXTRA_TEXT, TranslateLog.exportText());
            startActivity(Intent.createChooser(send, getString(R.string.translate_log_share)));
        } catch (Throwable t) {
            toast(getString(R.string.translate_err_unknown, t.getClass().getSimpleName()));
        }
    }

    // ---------------- 启用流程 ----------------

    private void requestEnableFlow() {
        if (!hasMicPermission()) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        continueAfterMic();
    }

    private void continueAfterMic() {
        if (!canDrawOverlay()) {
            waitingOverlay = true;
            openOverlaySettings();
            return;
        }
        doEnableService();
    }

    private void doEnableService() {
        pendingEnable = false;
        ts.setEnabled(true);
        TranslateLog.i("UI", "doEnableService: starting TranslateService (micPerm=" + hasMicPermission()
                + " overlayPerm=" + canDrawOverlay() + ")");
        TranslateService.start(this);
        skipSyncOnce = true;
        suppressEnable = true;
        enableSwitch.setChecked(true);
        suppressEnable = false;
        toast(getString(R.string.translate_started));
    }

    private void resetEnableSwitch() {
        suppressEnable = true;
        enableSwitch.setChecked(false);
        suppressEnable = false;
        ts.setEnabled(false);
    }

    private void syncSwitchWithService() {
        boolean running = TranslateService.isRunning();
        suppressEnable = true;
        enableSwitch.setChecked(running);
        suppressEnable = false;
        if (!running) ts.setEnabled(false);
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canDrawOverlay() {
        return Settings.canDrawOverlays(this);
    }

    private void openOverlaySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable t2) {
                toast(getString(R.string.translate_err_overlay_permission));
            }
        }
    }

    private void refreshPermissions() {
        String ok = getString(R.string.translate_perm_granted);
        String no = getString(R.string.translate_perm_denied);
        permStatus.setText(getString(R.string.translate_perm_state,
                hasMicPermission() ? ok : no,
                canDrawOverlay() ? ok : no));
    }

    // ---------------- Key / 测试 ----------------

    private void saveKey() {
        String value = keyInput.getText() == null ? "" : keyInput.getText().toString().trim();
        ts.setApiKey(value);
        keyInput.setText(value);
    }

    private void runConnectionTest() {
        if (testing) return;
        saveKey();
        final String key = ts.getApiKey();
        if (key.isEmpty()) {
            testStatus.setText(R.string.translate_err_no_key);
            return;
        }
        testing = true;
        testButton.setEnabled(false);
        testStatus.setText(R.string.translate_testing);
        TranslateLog.i("UI", "connection test started");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final long start = SystemClock.uptimeMillis();
                String message;
                int color = getColor(R.color.ok);
                try {
                    String translated = DeepSeekClient.testConnection(key);
                    long cost = SystemClock.uptimeMillis() - start;
                    message = getString(R.string.translate_test_ok, translated, cost);
                    TranslateLog.i("UI", "connection test ok in " + cost + "ms, result=" + translated);
                } catch (DeepSeekClient.ApiException e) {
                    message = getString(R.string.translate_test_fail, TranslateErrors.apiError(TranslateSettingsActivity.this, e));
                    color = getColor(R.color.err);
                    TranslateLog.e("UI", "connection test failed kind=" + DeepSeekClient.kindName(e.kind)
                            + " http=" + e.httpCode + " detail=" + e.detail, e);
                } catch (Throwable t) {
                    message = getString(R.string.translate_test_fail,
                            getString(R.string.translate_err_unknown, t.getClass().getSimpleName()));
                    color = getColor(R.color.err);
                    TranslateLog.e("UI", "connection test unexpected error", t);
                }
                final String fMessage = message;
                final int fColor = color;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        testing = false;
                        testButton.setEnabled(true);
                        testStatus.setTextColor(fColor);
                        testStatus.setText(fMessage);
                    }
                });
            }
        }, "vrcdi-translate-test").start();
    }

    // ---------------- 额度 ----------------

    private void refreshQuota() {
        int used = ts.getUsedToday();
        int limit = ts.getDailyLimit();
        if (limit <= 0) {
            quotaStatus.setText(getString(R.string.translate_quota_unlimited, used));
        } else {
            quotaStatus.setText(getString(R.string.translate_quota_status, used, limit));
        }
    }

    // ---------------- 控件辅助 ----------------

    private interface StringSetter {
        void set(String value);
    }

    private interface IntSetter {
        void set(int value);
    }

    private void addLanguageSpinner(int labelRes, String[] codes, String current, final StringSetter setter) {
        final String[] labels = new String[codes.length];
        int selected = 0;
        for (int i = 0; i < codes.length; i++) {
            labels[i] = TranslateSettings.languageLabel(this, codes[i]);
            if (codes[i].equals(current)) selected = i;
        }
        final String[] values = codes;
        addSpinner(labelRes, labels, selected, new IntSetter() {
            @Override
            public void set(int value) {
                if (value >= 0 && value < values.length) setter.set(values[value]);
            }
        });
    }

    private void addChoiceSpinner(int labelRes, int[] labelResIds, int selected, final IntSetter setter) {
        final String[] labels = new String[labelResIds.length];
        for (int i = 0; i < labelResIds.length; i++) labels[i] = getString(labelResIds[i]);
        final int[] indexValues = new int[labelResIds.length];
        for (int i = 0; i < indexValues.length; i++) indexValues[i] = i;
        addSpinner(labelRes, labels, selected, new IntSetter() {
            @Override
            public void set(int value) {
                if (value >= 0 && value < indexValues.length) setter.set(indexValues[value]);
            }
        });
    }

    private void addSpinner(int labelRes, String[] labels, int selected, final IntSetter setter) {
        TextView label = new TextView(this);
        label.setTextSize(12f);
        label.setTextColor(getColor(R.color.text_primary));
        label.setText(labelRes);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.topMargin = dp(8);
        formRoot.addView(label, labelParams);

        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected, false);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int lastPos = selected;

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // 初始布局也会回调一次，只有位置真的变了才算用户操作
                if (position == lastPos) return;
                lastPos = position;
                setter.set(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        formRoot.addView(spinner, matchWrap());
    }

    private TextView sectionTitle(int resId) {
        TextView tv = new TextView(this);
        tv.setText(resId);
        tv.setTextSize(15f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(getColor(R.color.text_primary));
        return tv;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams weightWrap(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private LinearLayout.LayoutParams topMargin(int dp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(dp);
        return params;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
