package com.vrcdevicecheck.osc.translate;

import android.content.Context;

import com.vrcdevicecheck.osc.R;

/** 把 DeepSeek 错误 / 麦克风错误映射成多语言界面文案 */
public final class TranslateErrors {

    private TranslateErrors() {
    }

    public static String apiError(Context context, DeepSeekClient.ApiException e) {
        switch (e.kind) {
            case DeepSeekClient.ERR_NO_KEY:
                return context.getString(R.string.translate_err_no_key);
            case DeepSeekClient.ERR_AUTH:
                return context.getString(R.string.translate_err_auth);
            case DeepSeekClient.ERR_BALANCE:
                return context.getString(R.string.translate_err_balance);
            case DeepSeekClient.ERR_RATE_LIMIT:
                return context.getString(R.string.translate_err_rate_limit);
            case DeepSeekClient.ERR_BUSY:
                return context.getString(R.string.translate_err_busy);
            case DeepSeekClient.ERR_TIMEOUT:
                return context.getString(R.string.translate_err_timeout);
            case DeepSeekClient.ERR_NETWORK:
                return context.getString(R.string.translate_err_network);
            case DeepSeekClient.ERR_BAD_AUDIO:
                return context.getString(R.string.translate_err_bad_audio);
            case DeepSeekClient.ERR_BAD_RESPONSE:
                return context.getString(R.string.translate_err_bad_response);
            case DeepSeekClient.ERR_EMPTY:
                return context.getString(R.string.translate_err_no_speech);
            default:
                return context.getString(R.string.translate_err_unknown,
                        DeepSeekClient.kindName(e.kind) + (e.httpCode > 0 ? " " + e.httpCode : ""));
        }
    }

    public static String micError(Context context, int code) {
        if (code == MicSession.ERR_PERMISSION) {
            return context.getString(R.string.translate_err_no_mic_permission);
        }
        if (code == MicSession.ERR_NO_SPEECH) {
            return context.getString(R.string.translate_err_no_speech);
        }
        if (code == MicSession.ERR_SILENT) {
            return context.getString(R.string.translate_err_mic_silent);
        }
        return context.getString(R.string.translate_err_mic_busy);
    }
}
