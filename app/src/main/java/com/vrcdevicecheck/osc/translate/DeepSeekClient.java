package com.vrcdevicecheck.osc.translate;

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

/**
 * 云端 API 客户端（纯 HttpURLConnection，不引入第三方网络库）。
 * 类名沿用 DeepSeekClient 只为兼容旧引用，实际支持多家服务商，全部是云端接口，不做本地部署。
 *
 * 协议：
 *  - PROTO_DEEPSEEK_ASR：POST {base}/tools/asr            multipart file → {text}
 *  - PROTO_OPENAI_ASR：  POST {base}/audio/transcriptions multipart file + model → {text}
 *  - PROTO_OPENAI_CHAT： POST {base}/chat/completions     OpenAI 兼容，取 choices[0].message.content
 *  - PROTO_DEEPL：       POST {base}/v2/translate         DeepL 专有 JSON 协议
 *
 * 所有方法都会阻塞，必须在子线程调用。异常统一抛 ApiException，由上层翻译成界面文案。
 */
public final class DeepSeekClient {

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 45000;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String USER_AGENT = "VRCDI-Android";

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
    public static String transcribe(TranslateProvider p, String baseUrl, String model,
                                    String apiKey, byte[] wav) throws ApiException {
        return transcribe(p, baseUrl, model, apiKey, wav, false);
    }

    /**
     * @param allowEmpty true 时允许返回空文本（用于「测试连接」发静音样本）
     */
    public static String transcribe(TranslateProvider p, String baseUrl, String model,
                                    String apiKey, byte[] wav, boolean allowEmpty) throws ApiException {
        String key = requireKey(apiKey);
        if (wav == null || wav.length <= 44) {
            throw new ApiException(ERR_BAD_AUDIO, "empty wav");
        }
        if (p == null) p = TranslateProvider.DEFAULT_ASR;
        String base = normalizeBase(baseUrl);
        if (base.isEmpty()) {
            throw new ApiException(ERR_BAD_RESPONSE, "base url missing");
        }

        boolean deepseek = p.protocol == TranslateProvider.PROTO_DEEPSEEK_ASR;
        if (!deepseek && (model == null || model.trim().isEmpty())) {
            throw new ApiException(ERR_BAD_RESPONSE, "model missing");
        }
        String url = base + (deepseek ? "/tools/asr" : "/audio/transcriptions");

        String boundary = "----VRCDIBoundary" + System.currentTimeMillis();
        ByteArrayOutputStream multipart = new ByteArrayOutputStream();
        try {
            if (!deepseek) {
                writeTextPart(multipart, boundary, "model", model.trim());
            }
            multipart.write(("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                    + "Content-Type: audio/wav\r\n\r\n").getBytes(UTF8));
            multipart.write(wav);
            multipart.write(("\r\n--" + boundary + "--\r\n").getBytes(UTF8));
        } catch (IOException e) {
            throw new ApiException(ERR_UNKNOWN, "build multipart: " + e.getMessage());
        }
        byte[] payload = multipart.toByteArray();

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setFixedLengthStreamingMode(payload.length);

            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            String body = readBody(conn, code);
            if (code != HttpURLConnection.HTTP_OK) {
                throw httpError(code, body, true);
            }
            try {
                JSONObject json = new JSONObject(body);
                String text = json.optString("text", "").trim();
                if (text.isEmpty()) {
                    if (allowEmpty) return "";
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

    private static void writeTextPart(ByteArrayOutputStream out, String boundary,
                                      String name, String value) throws IOException {
        out.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(UTF8));
    }

    // ==================== 翻译 ====================

    /**
     * 把 text 从 srcCode 翻译到 dstCode。
     *
     * @param srcCode "auto" 或 zh/en/ja/ko/ru
     * @param dstCode zh/en/ja/ko/ru
     * @param forward true = 自己说的话（正向，送往 Chatbox）；false = 游戏外放拾音（反向，给自己看）
     */
    public static String translate(TranslateProvider p, String baseUrl, String model,
                                   String apiKey, String text,
                                   String srcCode, String dstCode, boolean forward) throws ApiException {
        String key = requireKey(apiKey);
        if (text == null || text.trim().isEmpty()) {
            throw new ApiException(ERR_EMPTY, "empty input");
        }
        if (p == null) p = TranslateProvider.DEFAULT_MT;
        if (p.protocol == TranslateProvider.PROTO_DEEPL) {
            return translateDeepl(p, baseUrl, key, text, srcCode, dstCode);
        }
        return translateChat(p, baseUrl, model, key, text, srcCode, dstCode, forward);
    }

    private static String translateChat(TranslateProvider p, String baseUrl, String model,
                                        String key, String text,
                                        String srcCode, String dstCode, boolean forward) throws ApiException {
        String base = normalizeBase(baseUrl);
        if (base.isEmpty()) {
            throw new ApiException(ERR_BAD_RESPONSE, "base url missing");
        }
        String useModel = model == null ? "" : model.trim();
        if (useModel.isEmpty()) useModel = p.model;
        if (useModel.isEmpty()) {
            throw new ApiException(ERR_BAD_RESPONSE, "model missing");
        }
        String url = base + "/chat/completions";
        String system = buildSystemPrompt(srcCode, dstCode, forward);

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);

            JSONObject body = new JSONObject();
            body.put("model", useModel);
            if (p.thinkingOff) {
                JSONObject thinking = new JSONObject();
                thinking.put("type", "disabled");
                body.put("thinking", thinking);
            }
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
                throw httpError(code, respBody, false);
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

    /** DeepL 专有协议（免费 Key 以 :fx 结尾，走 api-free.deepl.com） */
    private static String translateDeepl(TranslateProvider p, String baseUrl, String key,
                                         String text, String srcCode, String dstCode) throws ApiException {
        String base = normalizeBase(baseUrl);
        if (base.isEmpty()) {
            base = key.endsWith(":fx") ? "https://api-free.deepl.com" : "https://api.deepl.com";
        } else if ("https://api.deepl.com".equals(base) && key.endsWith(":fx")) {
            base = "https://api-free.deepl.com";
        }
        String url = base + "/v2/translate";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "DeepL-Auth-Key " + key);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);

            JSONObject body = new JSONObject();
            JSONArray texts = new JSONArray();
            texts.put(text.trim());
            body.put("text", texts);
            body.put("target_lang", deeplTarget(dstCode));
            String srcLang = deeplSource(srcCode);
            if (!srcLang.isEmpty()) body.put("source_lang", srcLang);
            byte[] payload = body.toString().getBytes(UTF8);
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            String respBody = readBody(conn, code);
            if (code != HttpURLConnection.HTTP_OK) {
                throw httpError(code, respBody, false);
            }
            try {
                JSONObject json = new JSONObject(respBody);
                JSONArray translations = json.optJSONArray("translations");
                if (translations == null || translations.length() == 0) {
                    throw new ApiException(ERR_BAD_RESPONSE, "no translations");
                }
                String translated = translations.getJSONObject(0).optString("text", "");
                String cleaned = cleanTranslation(translated);
                if (cleaned.isEmpty()) {
                    throw new ApiException(ERR_EMPTY, "empty translation");
                }
                return cleaned;
            } catch (JSONException e) {
                throw new ApiException(ERR_BAD_RESPONSE, "deepl json: " + trimDetail(respBody));
            }
        } catch (ApiException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw new ApiException(ERR_TIMEOUT, "deepl timeout");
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

    private static String deeplTarget(String dstCode) {
        if ("zh".equals(dstCode)) return "ZH-HANS";
        if ("en".equals(dstCode)) return "EN-US";
        if ("ja".equals(dstCode)) return "JA";
        if ("ko".equals(dstCode)) return "KO";
        if ("ru".equals(dstCode)) return "RU";
        return "EN-US";
    }

    private static String deeplSource(String srcCode) {
        if (srcCode == null || srcCode.isEmpty() || "auto".equals(srcCode)) return "";
        if ("zh".equals(srcCode)) return "ZH";
        if ("en".equals(srcCode)) return "EN";
        if ("ja".equals(srcCode)) return "JA";
        if ("ko".equals(srcCode)) return "KO";
        if ("ru".equals(srcCode)) return "RU";
        return "";
    }

    // ==================== 连接测试 ====================

    /** 测试翻译服务商：翻一句问候语，返回结果（用于设置页「测试连接」） */
    public static String testConnection(TranslateProvider p, String baseUrl, String model, String apiKey) throws ApiException {
        return translate(p, baseUrl, model, apiKey, "你好，能听到我说话吗？", "zh", "en", true);
    }

    /**
     * 测试 ASR 服务商：上传 0.3 秒静音 WAV，只要鉴权通过、接口返回 200 即算成功。
     * 返回识别文本（静音时通常为空）。
     */
    public static String testAsr(TranslateProvider p, String baseUrl, String model, String apiKey) throws ApiException {
        return transcribe(p, baseUrl, model, apiKey, silenceWav(), true);
    }

    /** 生成 0.3s 16kHz 单声道 16-bit 静音 WAV（用于 ASR 连接测试） */
    static byte[] silenceWav() {
        int sampleRate = 16000;
        int samples = sampleRate * 3 / 10;
        int dataLen = samples * 2;
        byte[] wav = new byte[44 + dataLen];
        wav[0] = 'R'; wav[1] = 'I'; wav[2] = 'F'; wav[3] = 'F';
        putIntLE(wav, 4, 36 + dataLen);
        wav[8] = 'W'; wav[9] = 'A'; wav[10] = 'V'; wav[11] = 'E';
        wav[12] = 'f'; wav[13] = 'm'; wav[14] = 't'; wav[15] = ' ';
        putIntLE(wav, 16, 16);
        putShortLE(wav, 20, 1);
        putShortLE(wav, 22, 1);
        putIntLE(wav, 24, sampleRate);
        putIntLE(wav, 28, sampleRate * 2);
        putShortLE(wav, 32, 2);
        putShortLE(wav, 34, 16);
        wav[36] = 'd'; wav[37] = 'a'; wav[38] = 't'; wav[39] = 'a';
        putIntLE(wav, 40, dataLen);
        return wav;
    }

    private static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void putShortLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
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

    private static String normalizeBase(String baseUrl) {
        return TranslateProvider.normalizeBaseUrl(baseUrl);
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

    private static ApiException httpError(int code, String body, boolean asr) {
        String detail = trimDetail(body);
        if (code == 400) {
            String lower = body == null ? "" : body.toLowerCase(Locale.US);
            if (!asr || lower.contains("model")) {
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
