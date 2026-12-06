package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;

/**
 * Built-in OpenAI-compatible AI provider presets for quick 1-click UI configuration.
 */
public enum AiProviderPreset {
    OPENAI(
            "OpenAI",
            "OpenAI",
            "https://api.openai.com/v1",
            "gpt-4o-mini",
            true),
    DEEPSEEK(
            "DeepSeek",
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-chat",
            true),
    SILICONFLOW(
            "硅基流动 (SiliconFlow)",
            "SiliconFlow",
            "https://api.siliconflow.cn/v1",
            "deepseek-ai/DeepSeek-V3",
            true),
    QWEN_DASHSCOPE(
            "通义千问 (DashScope)",
            "Qwen (DashScope)",
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "qwen-plus",
            true),
    GEMINI_OPENAI(
            "Google Gemini (OpenAI 兼容)",
            "Google Gemini (OpenAI-Compatible)",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "gemini-2.5-flash",
            true),
    OLLAMA_LOCAL(
            "Ollama 本地模型",
            "Ollama (Local)",
            "http://127.0.0.1:11434/v1",
            "qwen2.5:14b",
            false),
    LM_STUDIO_LOCAL(
            "LM Studio 本地模型",
            "LM Studio (Local)",
            "http://127.0.0.1:1234/v1",
            "local-model",
            false);

    private final String displayNameZh;
    private final String displayNameEn;
    public final String displayName;
    public final String defaultBaseUrl;
    public final String defaultModel;
    public final boolean requiresApiKey;

    AiProviderPreset(String displayNameZh, String displayNameEn, String defaultBaseUrl, String defaultModel, boolean requiresApiKey) {
        this.displayNameZh = displayNameZh;
        this.displayNameEn = displayNameEn;
        this.displayName = RtsI18n.zhEn(displayNameZh, displayNameEn);
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.requiresApiKey = requiresApiKey;
    }

    /** Dynamically localized preset display name matching the active client language. */
    public String displayName() {
        return RtsI18n.zhEn(displayNameZh, displayNameEn);
    }

    public String getDisplayName() {
        return displayName();
    }
}
