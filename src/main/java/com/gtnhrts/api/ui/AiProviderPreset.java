package com.gtnhrts.api.ui;

/**
 * Built-in OpenAI-compatible AI provider presets for quick 1-click UI configuration.
 */
public enum AiProviderPreset {
    OPENAI(
            "OpenAI",
            "https://api.openai.com/v1",
            "gpt-4o-mini",
            true),
    DEEPSEEK(
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-chat",
            true),
    SILICONFLOW(
            "硅基流动 (SiliconFlow)",
            "https://api.siliconflow.cn/v1",
            "deepseek-ai/DeepSeek-V3",
            true),
    QWEN_DASHSCOPE(
            "通义千问 (DashScope)",
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "qwen-plus",
            true),
    GEMINI_OPENAI(
            "Google Gemini (OpenAI 兼容)",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "gemini-2.5-flash",
            true),
    OLLAMA_LOCAL(
            "Ollama 本地模型",
            "http://127.0.0.1:11434/v1",
            "qwen2.5:14b",
            false),
    LM_STUDIO_LOCAL(
            "LM Studio 本地模型",
            "http://127.0.0.1:1234/v1",
            "local-model",
            false);

    public final String displayName;
    public final String defaultBaseUrl;
    public final String defaultModel;
    public final boolean requiresApiKey;

    AiProviderPreset(String displayName, String defaultBaseUrl, String defaultModel, boolean requiresApiKey) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.requiresApiKey = requiresApiKey;
    }
}
