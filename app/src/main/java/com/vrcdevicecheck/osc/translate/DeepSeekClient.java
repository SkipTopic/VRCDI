package com.vrcdevicecheck.osc.translate;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/**
 * DeepSeek API 客户端（纯 HttpURLConnection，不引入第三方网络库，和现有天气/更新模块保持一致）。
 *
 * - ASR：     POST https://api.deepseek.com/v1/tools/asr      （multipart/form-data，整段 WAV，非流式）
 * - 翻译：    POST https://api.deepseek.com/chat/completions  （deepseek-flash，必须显式关闭思考模式）
 * - 测试 Key：复用翻译接口翻一句问候语
 *
 * 所有方法都会阻塞，必须在子线程调用。异常统一抛 ApiException，由上层翻译成界面文案。
 */
public final class DeepSeekClient {

    public static final String URL_ASR = "https://api.deepseek.com/v1/tools/asr";
    public static final String URL_CHAT = "https://api.deepseek.com/chat/completions";
    public static final String MODEL = "deepseek-flash";

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 45000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    // 错误分类（上层按分类给多语言文案）
    public static final int ERR_NO_KEY = 0;
    public static final int ERR_AUTH = 1;
    public static final int ERR_BALANCE = 2;
    public static final int ERR_RATE_LIMIT = 3;
    public static final int ERR_BUSY = 4;
    public static final int ERR_TIMEOUT = 5;
    public static final int ERR_NETWORK = 6;
    public static final int ERR_BAD_AUDIO = 7;
    public static final int ERR_BAD_RESPONSE = 8;
    public static final int ERR_EMPTY = 9;
    public static final int ERR_UNKNOWN = 10;

    /** 带分类的 API 错误 */
    public static final class ApiException extends Exception {
        public final int kind;
        public final int httpCode;
        public final String detail;

        public ApiException(int kind, int httpCode, String detail) {
            super(kindName(kind) + (httpCode > 0 ? " HTTP " + httpCode : "")
                    + (detail == null || detail.isEmpty() ? "" : ": " + detail));
            this.kind = kind;
            this.httpCode = httpCode;
            this.detail = detail == null ? "" : detail;
        }

        public ApiException(int kind, String detail) {
            this(kind, 0, detail);
        }
    }

    public static String kindName(int kind) {
        switch (kind) {
            case ERR_NO_KEY: return "NO_KEY";
            case ERR_AUTH: return "AUTH";
            case ERR_BALANCE: return "BALANCE";
            case ERR_RATE_LIMIT: return "RATE_LIMIT";
            case ERR_BUSY: return "BUSY";
            case ERR_TIMEOUT: return "TIMEOUT";
            case ERR_NETWORK: return "NETWORK";
            case ERR_BAD_AUDIO: return "BAD_AUDIO";
            case ERR_BAD_RESPONSE: return "BAD_RESPONSE";
            case ERR_EMPTY: return "EMPTY";
            default: return "UNKNOWN";
        }
    }

    private DeepSeekClient() {
    }

    // ==================== ASR ====================

    /**
     * 上传一段 WAV，返回识别文本（非空）。
     */
    public static String transcribe(Context context, String apiKey, byte[] wav) throws ApiException {
        String key = requireKey(apiKey);
        if (wav == null || wav.length <= 44) {
            throw new ApiException(ERR_BAD_AUDIO, "empty wav");
        }

        String boundary = "----VRCDIBoundary" + System.currentTimeMillis();
        byte[] partHeader = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(UTF8);
        byte[] partFooter = ("\r\n--" + boundary + "--\r\n").getBytes(UTF8);
        long total = (long) partHeader.length + wav.length + partFooter.length;

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(URL_ASR).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "VRCDI-Android");
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setFixedLengthStreamingMode(total);

            OutputStream out = conn.getOutputStream();
            out.write(partHeader);
            out.write(wav);
            out.write(partFooter);
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            String body = readBody(conn, code);
            if (code != HttpURLConnection.HTTP_OK) {
                throw httpError(code, body);
            }
            try {
                JSONObject json = new JSONObject(body);
                String text = json.optString("text", "").trim();
                if (text.isEmpty()) {
                    throw new ApiException(ERR_EMPTY, "empty transcript");
                }
                return text;
            } catch (JSONException e) {
                throw new ApiException(ERR_BAD_RESPONSE, "asr json: " + trimDetail(body));
            }
        } catch (ApiException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw new ApiException(ERR_TIMEOUT, "asr timeout");
        } catch (IOException e) {
            throw new ApiException(ERR_NETWORK, e.getClass().getSimpleName() + ": " + trimDetail(String.valueOf(e.getMessage())));
        } catch (Throwable t) {
            throw new ApiException(ERR_UNKNOWN, t.getClass().getSimpleName() + ": " + trimDetail(String.valueOf(t.getMessage())));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== 翻译 ====================

    /**
     * 把 text 从 srcCode 翻译到 dstCode。
     *
     * @param srcCode "auto" 或 zh/en/ja/ko/ru
     * @param dstCode zh/en/ja/ko/ru
     * @param forward true = 自己说的话（正向，送往 Chatbox）；false = 游戏外放拾音（反向，给自己看）
     */
    public static String translate(Context context, String apiKey, String text,
                                   String srcCode, String dstCode, boolean forward) throws ApiException {
        String key = requireKey(apiKey);
        if (text == null || text.trim().isEmpty()) {
            throw new ApiException(ERR_EMPTY, "empty input");
        }
        String system = buildSystemPrompt(srcCode, dstCode, forward);

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(URL_CHAT).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "VRCDI-Android");

            JSONObject body = new JSONObject();
            body.put("model", MODEL);
            JSONObject thinking = new JSONObject();
            thinking.put("type", "disabled");
            body.put("thinking", thinking);
            body.put("stream", false);
            body.put("temperature", 0.2);

            JSONArray messages = new JSONArray();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", system);
            messages.put(sys);
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", text.trim());
            messages.put(user);
            body.put("messages", messages);

            byte[] payload = body.toString().getBytes(UTF8);
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            String respBody = readBody(conn, code);
            if (code != HttpURLConnection.HTTP_OK) {
                throw httpError(code, respBody);
            }
            try {
                JSONObject json = new JSONObject(respBody);
                JSONArray choices = json.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    throw new ApiException(ERR_BAD_RESPONSE, "no choices");
                }
                JSONObject message = choices.getJSONObject(0).optJSONObject("message");
                String content = message == null ? "" : message.optString("content", "");
                String cleaned = cleanTranslation(content);
                if (cleaned.isEmpty()) {
                    throw new ApiException(ERR_EMPTY, "empty translation");
                }
                return cleaned;
            } catch (JSONException e) {
                throw new ApiException(ERR_BAD_RESPONSE, "chat json: " + trimDetail(respBody));
            }
        } catch (ApiException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw new ApiException(ERR_TIMEOUT, "translate timeout");
        } catch (IOException e) {
            throw new ApiException(ERR_NETWORK, e.getClass().getSimpleName() + ": " + trimDetail(String.valueOf(e.getMessage())));
        } catch (JSONException e) {
            throw new ApiException(ERR_UNKNOWN, "build request: " + e.getMessage());
        } catch (Throwable t) {
            throw new ApiException(ERR_UNKNOWN, t.getClass().getSimpleName() + ": " + trimDetail(String.valueOf(t.getMessage())));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 测试 Key：翻一句问候语，返回英文结果（用于设置页「测试连接」） */
    public static String testConnection(String apiKey) throws ApiException {
        return translate(null, apiKey, "你好，能听到我说话吗？", "zh", "en", true);
    }

    // ==================== 提示词与后处理 ====================

    public static String buildSystemPrompt(String srcCode, String dstCode, boolean forward) {
        String target = TranslateSettings.promptLanguageName(dstCode);
        StringBuilder sb = new StringBuilder();
        if (forward) {
            sb.append("You are a real-time translation engine for VRChat chat. ")
                    .append("Translate the user's message into ").append(target).append(".\n");
        } else {
            sb.append("You are a real-time translation engine for VRChat game voice chat captured by a phone microphone. ")
                    .append("The input is an automatic speech recognition transcript and may contain errors or missing words. ")
                    .append("Translate the user's message into ").append(target).append(".\n");
        }
        if (srcCode != null && !srcCode.isEmpty() && !"auto".equals(srcCode)) {
            sb.append("The speaker's language is likely ")
                    .append(TranslateSettings.promptLanguageName(srcCode)).append(".\n");
        }
        sb.append("Rules:\n")
                .append("- Output ONLY the translation, with no quotes, no explanations, no emoji, no extra line breaks.\n")
                .append("- Keep it natural and conversational, suitable for spoken chat.\n")
                .append("- Prefer keeping the translation under 110 characters, because it will be shown in a VRChat chatbox.\n")
                .append("- Keep names, user IDs, world names and gaming terms as they are.\n")
                .append("- If the message is already in ").append(target)
                .append(", return it lightly cleaned up; do not answer or continue the conversation.");
        return sb.toString();
    }

    /** 清掉模型偶尔带出来的引号、代码块、前缀、多余空白 */
    public static String cleanTranslation(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline >= 0) s = s.substring(firstNewline + 1);
            int fence = s.lastIndexOf("```");
            if (fence >= 0) s = s.substring(0, fence);
            s = s.trim();
        }
        // 常见前缀，例如 "Translation: xxx" / "English: xxx"
        s = s.replaceAll("(?i)^(translation|translated text|english|chinese|japanese|korean|russian)\\s*[:：]\\s*", "");
        s = s.trim();
        // 成对引号
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')
                    || (first == '“' && last == '”') || (first == '「' && last == '」')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        // 换行压成空格（Chatbox 由格式化器决定是否用原文+换行+译文）
        s = s.replace('\r', ' ').replace('\n', ' ');
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    // ==================== 内部工具 ====================

    private static String requireKey(String apiKey) throws ApiException {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) throw new ApiException(ERR_NO_KEY, "api key missing");
        return key;
    }

    private static String readBody(HttpURLConnection conn, int code) throws IOException {
        InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) return "";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 256 * 1024) break; // 防御异常超大响应
            }
            return new String(out.toByteArray(), UTF8);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static ApiException httpError(int code, String body) {
        String detail = trimDetail(body);
        if (code == 400) {
            if (body != null && body.toLowerCase(Locale.US).contains("model")) {
                return new ApiException(ERR_BAD_RESPONSE, code, detail);
            }
            return new ApiException(ERR_BAD_AUDIO, code, detail);
        }
        if (code == 401 || code == 403) return new ApiException(ERR_AUTH, code, detail);
        if (code == 402) return new ApiException(ERR_BALANCE, code, detail);
        if (code == 429) return new ApiException(ERR_RATE_LIMIT, code, detail);
        if (code == 503) return new ApiException(ERR_BUSY, code, detail);
        if (code == 408 || code == 504) return new ApiException(ERR_TIMEOUT, code, detail);
        return new ApiException(ERR_UNKNOWN, code, detail);
    }

    private static String trimDetail(String body) {
        if (body == null) return "";
        String oneLine = body.replaceAll("\\s+", " ").trim();
        if (oneLine.length() > 240) oneLine = oneLine.substring(0, 240) + "…";
        return oneLine;
    }
}
