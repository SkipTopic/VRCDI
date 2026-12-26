package com.vrcdevicecheck.osc.translate;

import android.content.Context;
import android.content.SharedPreferences;

import com.vrcdevicecheck.osc.R;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 语音翻译的配置与每日用量。
 *
 * 所有值都存在原有 vrcdi_settings 里（和 AppSettings 同一个文件），
 * 这样备份/清理逻辑与现有设置保持一致。API Key 只保存在本机，不上传任何服务器。
 */
public class TranslateSettings {

    private static final String PREF_NAME = "vrcdi_settings";

    private static final String KEY_ENABLED = "translate_enabled";
    private static final String KEY_TRIGGER_MODE = "translate_trigger_mode";
    private static final String KEY_SENSITIVITY = "translate_sensitivity";
    private static final String KEY_FORWARD_SRC = "translate_forward_src";
    private static final String KEY_FORWARD_DST = "translate_forward_dst";
    private static final String KEY_REVERSE_DST = "translate_reverse_dst";
    private static final String KEY_CHATBOX_FORMAT = "translate_chatbox_format";
    private static final String KEY_PAUSE_REPORT = "translate_pause_report";
    private static final String KEY_REVERSE_ON = "translate_reverse_on";
    private static final String KEY_REVERSE_CHATBOX = "translate_reverse_chatbox";
    private static final String KEY_DAILY_LIMIT = "translate_daily_limit";
    private static final String KEY_USED_DATE = "translate_used_date";
    private static final String KEY_USED_COUNT = "translate_used_count";
    private static final String KEY_OVERLAY_X = "translate_overlay_x";
    private static final String KEY_OVERLAY_Y = "translate_overlay_y";

    // 多服务商：ASR / 翻译各自选择；Key 按厂商共享（同一家只填一次）
    private static final String KEY_ASR_PROVIDER = "translate_asr_provider";
    private static final String KEY_MT_PROVIDER = "translate_mt_provider";
    private static final String PREFIX_KEY = "translate_key_";
    private static final String PREFIX_MODEL = "translate_model_";
    private static final String PREFIX_BASE = "translate_base_";
    /** 旧版只有一个 DeepSeek Key，首次启动迁移到 translate_key_deepseek */
    private static final String KEY_LEGACY_API_KEY = "translate_api_key";
    private static final String LEGACY_MIGRATED = "translate_legacy_key_migrated";

    /** 触发方式：点按自动断句 */
    public static final int TRIGGER_AUTO = 0;
    /** 触发方式：按住说话、松手结束 */
    public static final int TRIGGER_HOLD = 1;

    /** Chatbox 格式：仅译文 */
    public static final int FORMAT_TRANSLATION_ONLY = 0;
    /** Chatbox 格式：原文 + 译文 */
    public static final int FORMAT_BILINGUAL = 1;

    public static final int DEFAULT_DAILY_LIMIT = 300;

    /** 正向源语言可选值：auto 表示自动检测 */
    public static final String[] SRC_CODES = {"auto", "zh", "en", "ja", "ko", "ru"};
    /** 目标语言可选值 */
    public static final String[] DST_CODES = {"zh", "en", "ja", "ko", "ru"};

    private final SharedPreferences sp;

    public TranslateSettings(Context context) {
        this.sp = context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        migrateLegacyKey();
    }

    /** 旧版 DeepSeek 单 Key → 厂商 Key；只迁移一次，之后清掉旧键避免复活 */
    private void migrateLegacyKey() {
        try {
            if (sp.getBoolean(LEGACY_MIGRATED, false)) return;
            String legacy = sp.getString(KEY_LEGACY_API_KEY, "");
            legacy = legacy == null ? "" : legacy.trim();
            SharedPreferences.Editor editor = sp.edit();
            if (!legacy.isEmpty() && sp.getString(PREFIX_KEY + "deepseek", "").trim().isEmpty()) {
                editor.putString(PREFIX_KEY + "deepseek", legacy);
            }
            editor.remove(KEY_LEGACY_API_KEY);
            editor.putBoolean(LEGACY_MIGRATED, true);
            editor.apply();
        } catch (Throwable ignored) {
        }
    }

    // ---------------- API Key / 总开关 ----------------

    /** 兼容旧调用：等于 DeepSeek 厂商的 Key */
    public String getApiKey() {
        return getKey("deepseek");
    }

    /** 兼容旧调用：写入 DeepSeek 厂商的 Key */
    public void setApiKey(String value) {
        setKey("deepseek", value);
    }

    /** 按厂商读取 Key（厂商 id 见 TranslateProvider.keyId） */
    public String getKey(String keyId) {
        if (keyId == null || keyId.isEmpty()) return "";
        String value = sp.getString(PREFIX_KEY + keyId, "");
        return value == null ? "" : value.trim();
    }

    public void setKey(String keyId, String value) {
        if (keyId == null || keyId.isEmpty()) return;
        sp.edit().putString(PREFIX_KEY + keyId, value == null ? "" : value.trim()).apply();
    }

    // ---------------- 服务商选择 ----------------

    public String getAsrProviderId() {
        String value = sp.getString(KEY_ASR_PROVIDER, "");
        return TranslateProvider.findAsr(value).id;
    }

    public void setAsrProviderId(String id) {
        sp.edit().putString(KEY_ASR_PROVIDER, TranslateProvider.findAsr(id).id).apply();
    }

    public String getMtProviderId() {
        String value = sp.getString(KEY_MT_PROVIDER, "");
        return TranslateProvider.findMt(value).id;
    }

    public void setMtProviderId(String id) {
        sp.edit().putString(KEY_MT_PROVIDER, TranslateProvider.findMt(id).id).apply();
    }

    public TranslateProvider getAsrProvider() {
        return TranslateProvider.findAsr(getAsrProviderId());
    }

    public TranslateProvider getMtProvider() {
        return TranslateProvider.findMt(getMtProviderId());
    }

    /** 某服务商的模型覆盖（空 = 用默认模型） */
    public String getModelOverride(String providerId) {
        String value = sp.getString(PREFIX_MODEL + providerId, "");
        return value == null ? "" : value.trim();
    }

    public void setModelOverride(String providerId, String value) {
        if (providerId == null || providerId.isEmpty()) return;
        sp.edit().putString(PREFIX_MODEL + providerId, value == null ? "" : value.trim()).apply();
    }

    /** 某服务商的 Base URL 覆盖（仅自定义服务商使用） */
    public String getBaseUrlOverride(String providerId) {
        String value = sp.getString(PREFIX_BASE + providerId, "");
        return value == null ? "" : value.trim();
    }

    public void setBaseUrlOverride(String providerId, String value) {
        if (providerId == null || providerId.isEmpty()) return;
        sp.edit().putString(PREFIX_BASE + providerId,
                TranslateProvider.normalizeBaseUrl(value)).apply();
    }

    /** 实际生效的 Base URL（去掉结尾斜杠；自定义服务商为空表示未配置） */
    public String effectiveBaseUrl(TranslateProvider p) {
        if (p == null) return "";
        String override = TranslateProvider.normalizeBaseUrl(getBaseUrlOverride(p.id));
        if (!override.isEmpty()) return override;
        return TranslateProvider.normalizeBaseUrl(p.baseUrl);
    }

    /** 实际生效的模型名（覆盖优先，否则默认模型） */
    public String effectiveModel(TranslateProvider p) {
        if (p == null) return "";
        String override = getModelOverride(p.id);
        return override.isEmpty() ? p.model : override;
    }

    public String getKeyFor(TranslateProvider p) {
        return p == null ? "" : getKey(p.keyId);
    }

    public boolean hasAsrKey() {
        return !getKeyFor(getAsrProvider()).isEmpty();
    }

    public boolean hasMtKey() {
        return !getKeyFor(getMtProvider()).isEmpty();
    }

    /** ASR 与翻译两个服务商的 Key 都填了才算就绪 */
    public boolean hasApiKey() {
        return hasAsrKey() && hasMtKey();
    }

    /** 某个服务商是否已配置完整（有 Key；自定义服务商还要有合法 Base URL 和模型名） */
    public boolean isProviderConfigured(TranslateProvider p) {
        if (p == null || getKeyFor(p).isEmpty()) return false;
        if (p.usesModel && effectiveModel(p).isEmpty()) return false;
        String base = effectiveBaseUrl(p);
        if (base.isEmpty()) return false;
        return base.startsWith("http://") || base.startsWith("https://");
    }

    public boolean isAsrConfigured() {
        return isProviderConfigured(getAsrProvider());
    }

    public boolean isMtConfigured() {
        return isProviderConfigured(getMtProvider());
    }

    public boolean isEnabled() {
        return sp.getBoolean(KEY_ENABLED, false);
    }

    public void setEnabled(boolean enabled) {
        sp.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    // ---------------- 录音与语言 ----------------

    public int getTriggerMode() {
        int value = sp.getInt(KEY_TRIGGER_MODE, TRIGGER_AUTO);
        return value == TRIGGER_HOLD ? TRIGGER_HOLD : TRIGGER_AUTO;
    }

    public void setTriggerMode(int mode) {
        sp.edit().putInt(KEY_TRIGGER_MODE, mode == TRIGGER_HOLD ? TRIGGER_HOLD : TRIGGER_AUTO).apply();
    }

    /** 0 灵敏 / 1 标准 / 2 安静 */
    public int getSensitivity() {
        int value = sp.getInt(KEY_SENSITIVITY, 1);
        if (value < 0) value = 0;
        if (value > 2) value = 2;
        return value;
    }

    public void setSensitivity(int value) {
        if (value < 0) value = 0;
        if (value > 2) value = 2;
        sp.edit().putInt(KEY_SENSITIVITY, value).apply();
    }

    public String getForwardSrc() {
        return normalize(sp.getString(KEY_FORWARD_SRC, "auto"), SRC_CODES, "auto");
    }

    public void setForwardSrc(String code) {
        sp.edit().putString(KEY_FORWARD_SRC, normalize(code, SRC_CODES, "auto")).apply();
    }

    public String getForwardDst() {
        return normalize(sp.getString(KEY_FORWARD_DST, "en"), DST_CODES, "en");
    }

    public void setForwardDst(String code) {
        sp.edit().putString(KEY_FORWARD_DST, normalize(code, DST_CODES, "en")).apply();
    }

    public String getReverseDst() {
        return normalize(sp.getString(KEY_REVERSE_DST, "zh"), DST_CODES, "zh");
    }

    public void setReverseDst(String code) {
        sp.edit().putString(KEY_REVERSE_DST, normalize(code, DST_CODES, "zh")).apply();
    }

    // ---------------- 输出与上报 ----------------

    public int getChatboxFormat() {
        int value = sp.getInt(KEY_CHATBOX_FORMAT, FORMAT_BILINGUAL);
        return value == FORMAT_TRANSLATION_ONLY ? FORMAT_TRANSLATION_ONLY : FORMAT_BILINGUAL;
    }

    public void setChatboxFormat(int format) {
        sp.edit().putInt(KEY_CHATBOX_FORMAT,
                format == FORMAT_TRANSLATION_ONLY ? FORMAT_TRANSLATION_ONLY : FORMAT_BILINGUAL).apply();
    }

    /** 翻译进行时暂停「设备状态 / 歌词」上屏；默认开 */
    public boolean isPauseReportDuringTranslate() {
        return sp.getBoolean(KEY_PAUSE_REPORT, true);
    }

    public void setPauseReportDuringTranslate(boolean value) {
        sp.edit().putBoolean(KEY_PAUSE_REPORT, value).apply();
    }

    /** 反向监听（外放拾音）开关；默认关，重启后保持上次选择 */
    public boolean isReverseOn() {
        return sp.getBoolean(KEY_REVERSE_ON, false);
    }

    public void setReverseOn(boolean value) {
        sp.edit().putBoolean(KEY_REVERSE_ON, value).apply();
    }

    /** 反向译文是否同步发到 Chatbox；默认关（只在手机悬浮窗看） */
    public boolean isReverseToChatbox() {
        return sp.getBoolean(KEY_REVERSE_CHATBOX, false);
    }

    public void setReverseToChatbox(boolean value) {
        sp.edit().putBoolean(KEY_REVERSE_CHATBOX, value).apply();
    }

    // ---------------- 每日上限 ----------------

    public int getDailyLimit() {
        int value = sp.getInt(KEY_DAILY_LIMIT, DEFAULT_DAILY_LIMIT);
        if (value < 0) value = 0;
        return value;
    }

    /** 传 0 表示不限制 */
    public void setDailyLimit(int value) {
        if (value < 0) value = 0;
        sp.edit().putInt(KEY_DAILY_LIMIT, value).apply();
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** 今日已用次数（跨天自动归零，不改动存储；真正写入在 consume 时） */
    public int getUsedToday() {
        if (!today().equals(sp.getString(KEY_USED_DATE, ""))) return 0;
        return sp.getInt(KEY_USED_COUNT, 0);
    }

    public boolean hasQuota() {
        int limit = getDailyLimit();
        return limit <= 0 || getUsedToday() < limit;
    }

    /** 消耗一次额度；超过当日上限返回 false（不计入） */
    public synchronized boolean tryConsumeQuota() {
        String today = today();
        int used = today.equals(sp.getString(KEY_USED_DATE, "")) ? sp.getInt(KEY_USED_COUNT, 0) : 0;
        int limit = getDailyLimit();
        if (limit > 0 && used >= limit) {
            // 跨天时把计数写回去
            if (used == 0) {
                sp.edit().putString(KEY_USED_DATE, today).putInt(KEY_USED_COUNT, 0).apply();
            }
            return false;
        }
        sp.edit().putString(KEY_USED_DATE, today).putInt(KEY_USED_COUNT, used + 1).apply();
        return true;
    }

    // ---------------- 悬浮球位置 ----------------

    public int getOverlayX() {
        return sp.getInt(KEY_OVERLAY_X, -1);
    }

    public int getOverlayY() {
        return sp.getInt(KEY_OVERLAY_Y, -1);
    }

    public void saveOverlayPosition(int x, int y) {
        sp.edit().putInt(KEY_OVERLAY_X, x).putInt(KEY_OVERLAY_Y, y).apply();
    }

    // ---------------- 语言代码 ----------------

    private static String normalize(String code, String[] allowed, String fallback) {
        if (code != null) {
            for (String item : allowed) {
                if (item.equals(code)) return code;
            }
        }
        return fallback;
    }

    public static String languageLabel(Context context, String code) {
        if ("auto".equals(code)) return context.getString(R.string.translate_lang_auto);
        if ("zh".equals(code)) return context.getString(R.string.translate_lang_zh);
        if ("en".equals(code)) return context.getString(R.string.translate_lang_en);
        if ("ja".equals(code)) return context.getString(R.string.translate_lang_ja);
        if ("ko".equals(code)) return context.getString(R.string.translate_lang_ko);
        if ("ru".equals(code)) return context.getString(R.string.translate_lang_ru);
        return code;
    }

    /** 给翻译提示词用的英文语言名 */
    public static String promptLanguageName(String code) {
        if ("zh".equals(code)) return "Simplified Chinese";
        if ("en".equals(code)) return "English";
        if ("ja".equals(code)) return "Japanese";
        if ("ko".equals(code)) return "Korean";
        if ("ru".equals(code)) return "Russian";
        return "English";
    }
}
