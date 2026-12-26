package com.vrcdevicecheck.osc.translate;

/**
 * 云端服务商定义（只做云端 API，绝不本地部署模型）。
 *
 * ASR（语音转文字）与 MT（翻译）各自独立下拉选择，可以混搭，
 * 例如：硅基流动识别 + DeepSeek 翻译、Groq 识别 + DeepL 翻译。
 *
 * 密钥按 vendor（keyId）共享：同一家厂商在 ASR / MT 里用同一个 Key，
 * 比如 DeepSeek 只要填一次。
 */
public final class TranslateProvider {

    /** DeepSeek 专用 ASR 端点：multipart file → {text} */
    public static final int PROTO_DEEPSEEK_ASR = 0;
    /** OpenAI 兼容 ASR 端点：/audio/transcriptions，multipart file + model → {text} */
    public static final int PROTO_OPENAI_ASR = 1;
    /** OpenAI 兼容 Chat Completions：/chat/completions */
    public static final int PROTO_OPENAI_CHAT = 2;
    /** DeepL 翻译 API：/v2/translate（非 OpenAI 兼容） */
    public static final int PROTO_DEEPL = 3;

    public final String id;
    public final String keyId;
    public final String label;
    public final int protocol;
    /** 默认 Base URL（不含结尾斜杠；自定义服务商为空，由用户填） */
    public final String baseUrl;
    /** 默认模型名（不需要模型的服务商为空） */
    public final String model;
    /** 是否必须由用户填写 Base URL / 模型名 */
    public final boolean custom;
    /** 是否在请求体里带 thinking:{type:disabled}（避免推理模型思考过慢） */
    public final boolean thinkingOff;
    /** 该服务商是否需要模型名 */
    public final boolean usesModel;

    private TranslateProvider(String id, String keyId, String label, int protocol,
                              String baseUrl, String model, boolean custom,
                              boolean thinkingOff, boolean usesModel) {
        this.id = id;
        this.keyId = keyId;
        this.label = label;
        this.protocol = protocol;
        this.baseUrl = baseUrl;
        this.model = model;
        this.custom = custom;
        this.thinkingOff = thinkingOff;
        this.usesModel = usesModel;
    }

    /** 语音转文字（ASR）可选服务商 */
    public static final TranslateProvider[] ASR = {
            new TranslateProvider("deepseek_asr", "deepseek", "DeepSeek", PROTO_DEEPSEEK_ASR,
                    "https://api.deepseek.com/v1", "", false, false, false),
            new TranslateProvider("siliconflow_asr", "siliconflow", "硅基流动 SiliconFlow", PROTO_OPENAI_ASR,
                    "https://api.siliconflow.cn/v1", "FunAudioLLM/SenseVoiceSmall", false, false, true),
            new TranslateProvider("groq_asr", "groq", "Groq", PROTO_OPENAI_ASR,
                    "https://api.groq.com/openai/v1", "whisper-large-v3-turbo", false, false, true),
            new TranslateProvider("openai_asr", "openai", "OpenAI", PROTO_OPENAI_ASR,
                    "https://api.openai.com/v1", "gpt-4o-mini-transcribe", false, false, true),
            new TranslateProvider("custom_asr", "custom_asr", "自定义（OpenAI 兼容）", PROTO_OPENAI_ASR,
                    "", "", true, false, true),
    };

    /** 翻译（MT）可选服务商 */
    public static final TranslateProvider[] MT = {
            new TranslateProvider("deepseek_mt", "deepseek", "DeepSeek", PROTO_OPENAI_CHAT,
                    "https://api.deepseek.com/v1", "deepseek-flash", false, true, true),
            new TranslateProvider("dashscope_mt", "dashscope", "通义千问（阿里云百炼）", PROTO_OPENAI_CHAT,
                    "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-flash", false, false, true),
            new TranslateProvider("zhipu_mt", "zhipu", "智谱 GLM", PROTO_OPENAI_CHAT,
                    "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash", false, false, true),
            new TranslateProvider("siliconflow_mt", "siliconflow", "硅基流动 SiliconFlow", PROTO_OPENAI_CHAT,
                    "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct", false, false, true),
            new TranslateProvider("moonshot_mt", "moonshot", "Kimi（月之暗面）", PROTO_OPENAI_CHAT,
                    "https://api.moonshot.cn/v1", "moonshot-v1-8k", false, false, true),
            new TranslateProvider("volcengine_mt", "volcengine", "火山方舟（豆包）", PROTO_OPENAI_CHAT,
                    "https://ark.cn-beijing.volces.com/api/v3", "doubao-seed-2-2-turbo-261215", false, true, true),
            new TranslateProvider("groq_mt", "groq", "Groq", PROTO_OPENAI_CHAT,
                    "https://api.groq.com/openai/v1", "openai/gpt-oss-20b", false, false, true),
            new TranslateProvider("openai_mt", "openai", "OpenAI", PROTO_OPENAI_CHAT,
                    "https://api.openai.com/v1", "gpt-4o-mini", false, false, true),
            new TranslateProvider("gemini_mt", "gemini", "Google Gemini", PROTO_OPENAI_CHAT,
                    "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", false, false, true),
            new TranslateProvider("deepl_mt", "deepl", "DeepL", PROTO_DEEPL,
                    "https://api.deepl.com", "", false, false, false),
            new TranslateProvider("custom_mt", "custom_mt", "自定义（OpenAI 兼容）", PROTO_OPENAI_CHAT,
                    "", "", true, false, true),
    };

    public static final TranslateProvider DEFAULT_ASR = ASR[0];
    public static final TranslateProvider DEFAULT_MT = MT[0];

    /** 按 id 查找 ASR 服务商，找不到返回默认 */
    public static TranslateProvider findAsr(String id) {
        if (id != null) {
            for (TranslateProvider p : ASR) {
                if (p.id.equals(id)) return p;
            }
        }
        return DEFAULT_ASR;
    }

    /** 按 id 查找翻译服务商，找不到返回默认 */
    public static TranslateProvider findMt(String id) {
        if (id != null) {
            for (TranslateProvider p : MT) {
                if (p.id.equals(id)) return p;
            }
        }
        return DEFAULT_MT;
    }

    /** 把用户填的 Base URL 规范成不带结尾斜杠的形式 */
    public static String normalizeBaseUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
