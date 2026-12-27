package com.gtnhrts.api.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.ai.AiAgentController;
import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.ai.OpenAiCompatClient;
import com.gtnhrts.client.RtsI18n;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * GTNH-RTS 纯客户端 AI 助手与本地 HTTP+JSON 工具服务的完整 UI API。
 *
 * <p>未绑定任何聊天指令——请将自定义 Minecraft GUI / ModularUI / 悬浮层直接接入
 * {@link RtsUiApi#ai()}（或 {@link #get()}）。</p>
 */
public final class AiUiApi {
    private static final AiUiApi INSTANCE = new AiUiApi();

    private static final List<String> QUICK_PROMPTS_ZH = Collections.unmodifiableList(Arrays.asList(
            "查询当前基地状态和自动任务进度",
            "帮我合成一个砖高炉",
            "扫描周围机器和箱子并索引存储",
            "查询铁板和青铜板的当前库存",
            "帮我把背包里多余的杂物存入箱子",
            "停止当前所有自动任务"
    ));

    private static final List<String> QUICK_PROMPTS_EN = Collections.unmodifiableList(Arrays.asList(
            "Check current base status and automation progress",
            "Craft a Bricked Blast Furnace for me",
            "Scan nearby machines and chests and index storage",
            "Check current stock of Iron Plates and Bronze Plates",
            "Deposit surplus inventory clutter into chests",
            "Stop all active automation tasks"
    ));

    /** 响应式 UI 监听器；所有回调均保证在 Minecraft 客户端线程上派发。 */
    public interface AiUiListener {
        default void onMessageAdded(AiChatLog.Message message) {}
        default void onBusyStateChanged(boolean busy, String activePhase) {}
        default void onToolCalled(String toolName, String argsJson, String resultJson) {}
        default void onTurnFinished(OpenAiCompatClient.ChatOutcome outcome) {}
        default void onHistoryCleared() {}
        default void onConfigChanged(AiConfigSnapshot config) {}
    }

    /** 供 UI 表单绑定的 AI 大模型与本地 HTTP 服务全量配置不可变快照。 */
    public static final class AiConfigSnapshot {
        public final boolean apiEnabled;
        public final String baseUrl;
        public final String apiKey;
        public final String maskedApiKey;
        public final boolean hasEffectiveApiKey;
        public final String model;
        public final int maxToolRounds;
        public final String systemPromptExtra;
        public final boolean localServerEnabled;
        public final int localServerPort;
        public final String localServerToken;
        public final boolean localServerRunning;
        public final int localServerBoundPort;
        public final String localServerBaseUrl;

        public AiConfigSnapshot(boolean apiEnabled,
                                String baseUrl,
                                String apiKey,
                                String maskedApiKey,
                                boolean hasEffectiveApiKey,
                                String model,
                                int maxToolRounds,
                                String systemPromptExtra,
                                boolean localServerEnabled,
                                int localServerPort,
                                String localServerToken,
                                boolean localServerRunning,
                                int localServerBoundPort) {
            this.apiEnabled = apiEnabled;
            this.baseUrl = baseUrl != null ? baseUrl : "";
            this.apiKey = apiKey != null ? apiKey : "";
            this.maskedApiKey = maskedApiKey != null ? maskedApiKey : "";
            this.hasEffectiveApiKey = hasEffectiveApiKey;
            this.model = model != null ? model : "";
            this.maxToolRounds = maxToolRounds;
            this.systemPromptExtra = systemPromptExtra != null ? systemPromptExtra : "";
            this.localServerEnabled = localServerEnabled;
            this.localServerPort = localServerPort;
            this.localServerToken = localServerToken != null ? localServerToken : "";
            this.localServerRunning = localServerRunning;
            this.localServerBoundPort = localServerBoundPort;
            this.localServerBaseUrl = localServerRunning && localServerBoundPort > 0
                    ? ("http://127.0.0.1:" + localServerBoundPort + "/api/v1")
                    : "";
        }
    }

    /** 供 HUD 徽章与状态栏展示的实时 AI 执行状态快照。 */
    public static final class AiStateSnapshot {
        public final boolean busy;
        public final String activePhase;
        public final int historyMessageCount;
        public final int uiMessageCount;
        public final int exposedToolCount;
        public final boolean localServerRunning;
        public final int localServerPort;

        public AiStateSnapshot(boolean busy,
                               String activePhase,
                               int historyMessageCount,
                               int uiMessageCount,
                               int exposedToolCount,
                               boolean localServerRunning,
                               int localServerPort) {
            this.busy = busy;
            this.activePhase = activePhase != null ? activePhase : "";
            this.historyMessageCount = historyMessageCount;
            this.uiMessageCount = uiMessageCount;
            this.exposedToolCount = exposedToolCount;
            this.localServerRunning = localServerRunning;
            this.localServerPort = localServerPort;
        }
    }

    /** 单个已暴露 AI 工具的元数据描述符，适用于 UI 工具列表与调试面板。 */
    public static final class ToolDescriptor {
        public final String name;
        public final String description;
        public final String parametersSchemaJson;

        public ToolDescriptor(String name, String description, String parametersSchemaJson) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.parametersSchemaJson = parametersSchemaJson != null ? parametersSchemaJson : "{}";
        }
    }

    private AiUiApi() {}

    public static AiUiApi get() {
        return INSTANCE;
    }

    // =========================================================================
    // 1. 聊天与会话控制
    // =========================================================================

    /**
     * 将自然语言提示词异步发送给已配置的 AI 模型。
     * 自动向 {@link #getMessages()} 追加 USER / TOOL_CALL / ASSISTANT / ERROR 消息条目，
     * 并在客户端线程上向所有已注册的 {@link AiUiListener} 实时派发回调。
     */
    public UiActionResult sendMessage(String prompt) {
        return sendMessage(prompt, null);
    }

    /** 异步发送提示词，并支持在客户端线程上触发可选的单次请求完成回调。 */
    public UiActionResult sendMessage(String prompt, Consumer<OpenAiCompatClient.ChatOutcome> onFinishedClientThread) {
        if (prompt == null || prompt.trim().isEmpty()) {
            return UiActionResult.fail("EMPTY_PROMPT", RtsI18n.zhEn("请输入指令内容。", "Please enter a prompt."));
        }
        if (!RtsConfig.aiApiEnabled) {
            return UiActionResult.fail("DISABLED", RtsI18n.zhEn("AI API 已在配置中禁用，请先开启。", "AI API is disabled in settings; please enable it first."));
        }
        if (AiAgentController.get().isBusy()) {
            return UiActionResult.fail("BUSY", RtsI18n.zhEn("AI 正在处理上一条指令，请稍候或点击取消。", "AI is busy processing the previous request; please wait or cancel."));
        }
        boolean accepted = AiAgentController.get().askAsync(prompt, onFinishedClientThread);
        return accepted
                ? UiActionResult.ok(RtsI18n.zhEn("已发送给 AI。", "Sent to AI."))
                : UiActionResult.fail("REJECTED", RtsI18n.zhEn("无法发送 AI 请求。", "Unable to send AI request."));
    }

    public boolean isBusy() {
        return AiAgentController.get().isBusy();
    }

    public String getActivePhase() {
        return AiAgentController.get().getActivePhase();
    }

    /** 取消正在进行的 AI 请求（停止后续工具调用轮次并中断工作线程）。 */
    public UiActionResult cancelCurrentRequest() {
        boolean ok = AiAgentController.get().cancelCurrentRequest();
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已请求取消当前 AI 任务。", "Requested cancellation of current AI task."))
                : UiActionResult.fail("NOT_BUSY", RtsI18n.zhEn("当前没有正在运行的 AI 请求。", "No AI request is currently running."));
    }

    /** 返回按时间顺序排列的 UI 聊天记录不可变快照（跨 GUI 重新打开持久保留）。 */
    public List<AiChatLog.Message> getMessages() {
        return AiAgentController.get().getUiChatLog().snapshot();
    }

    /** 同时清空大模型多轮上下文历史与 UI 聊天记录。 */
    public void clearConversation() {
        AiAgentController.get().clearHistory();
    }

    /** 向 UI 聊天记录追加一条本地系统通知气泡。 */
    public AiChatLog.Message appendSystemNotice(String text) {
        return AiAgentController.get().appendSystemNotice(text);
    }

    /** 精选快捷提示词建议列表，适用于 UI 一键提示词胶囊按钮。 */
    public List<String> getQuickPromptSuggestions() {
        return RtsI18n.isChinese() ? QUICK_PROMPTS_ZH : QUICK_PROMPTS_EN;
    }

    public AiStateSnapshot getState() {
        AiAgentController c = AiAgentController.get();
        return new AiStateSnapshot(
                c.isBusy(),
                c.getActivePhase(),
                c.getHistoryMessageCount(),
                c.getUiChatLog().size(),
                AiToolSchema.getExposedToolCount(),
                c.isLocalServerRunning(),
                c.getLocalServerPort());
    }

    // =========================================================================
    // 2. 响应式 UI 监听器（保证在客户端线程执行）
    // =========================================================================

    public void addListener(AiUiListener listener) {
        AiAgentController.get().addUiListener(listener);
    }

    public void removeListener(AiUiListener listener) {
        AiAgentController.get().removeUiListener(listener);
    }

    // =========================================================================
    // 3. 大模型服务商预设与配置（自动持久化）
    // =========================================================================

    public List<AiProviderPreset> getProviderPresets() {
        return Collections.unmodifiableList(Arrays.asList(AiProviderPreset.values()));
    }

    /** 应用内置服务商预设的基础 URL 与默认模型（保留现有 API Key）。 */
    public UiActionResult applyProviderPreset(AiProviderPreset preset) {
        if (preset == null) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("预设不能为空。", "Preset cannot be null."));
        }
        AiAgentController.get().setApiConfig(preset.defaultBaseUrl, null, preset.defaultModel);
        return UiActionResult.ok(RtsI18n.zhEn("已应用预设: ", "Applied preset: ") + preset.displayName() + " (" + preset.defaultModel + ")");
    }

    public AiConfigSnapshot getConfig() {
        AiAgentController c = AiAgentController.get();
        String effKey = OpenAiCompatClient.resolveEffectiveApiKey(RtsConfig.aiApiKey);
        boolean hasKey = !effKey.isEmpty() || OpenAiCompatClient.isLocalEndpoint(RtsConfig.aiApiBaseUrl);
        return new AiConfigSnapshot(
                RtsConfig.aiApiEnabled,
                RtsConfig.aiApiBaseUrl,
                RtsConfig.aiApiKey,
                c.getMaskedApiKey(),
                hasKey,
                RtsConfig.aiModel,
                RtsConfig.aiMaxToolRounds,
                RtsConfig.aiSystemPromptExtra,
                RtsConfig.aiLocalServerEnabled,
                RtsConfig.aiLocalServerPort,
                RtsConfig.aiLocalServerToken,
                c.isLocalServerRunning(),
                c.getLocalServerPort());
    }

    public void setApiEnabled(boolean enabled) {
        RtsConfig.aiApiEnabled = enabled;
        RtsConfig.save();
        AiAgentController.get().notifyConfigChanged();
    }

    public void setBaseUrl(String baseUrl) {
        AiAgentController.get().setApiConfig(baseUrl, null, null);
    }

    public void setApiKey(String apiKey) {
        AiAgentController.get().setApiConfig(null, apiKey != null ? apiKey : "", null);
    }

    public void setModel(String model) {
        AiAgentController.get().setApiConfig(null, null, model);
    }

    public void setMaxToolRounds(int rounds) {
        RtsConfig.aiMaxToolRounds = Math.max(1, Math.min(16, rounds));
        RtsConfig.save();
        AiAgentController.get().notifyConfigChanged();
    }

    public void setSystemPromptExtra(String extraPrompt) {
        RtsConfig.aiSystemPromptExtra = extraPrompt != null ? extraPrompt.trim() : "";
        RtsConfig.save();
        AiAgentController.get().notifyConfigChanged();
    }

    /** 一次性批量保存设置表单中的全部大模型配置项，并持久化至 config/gtnhrts.cfg。 */
    public UiActionResult updateLlmConfig(boolean apiEnabled,
                                          String baseUrl,
                                          String apiKey,
                                          String model,
                                          int maxToolRounds,
                                          String systemPromptExtra) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_URL", RtsI18n.zhEn("API URL 不能为空。", "API URL cannot be empty."));
        }
        if (model == null || model.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_MODEL", RtsI18n.zhEn("模型名称不能为空。", "Model name cannot be empty."));
        }
        AiAgentController.get().updateFullLlmConfig(
                apiEnabled, baseUrl, apiKey, model, maxToolRounds, systemPromptExtra);
        return UiActionResult.ok(RtsI18n.zhEn("AI 模型配置已保存并立即生效。", "AI model configuration saved and applied."));
    }

    /** 异步测试网络连通性与鉴权，并在客户端线程上执行结果回调。 */
    public void testConnectionAsync(Consumer<UiActionResult> onFinishedClientThread) {
        AiAgentController.get().testConnectionAsync(onFinishedClientThread);
    }

    // =========================================================================
    // 4. 本地回环 HTTP+JSON 服务控制（127.0.0.1）
    // =========================================================================

    public UiActionResult setLocalServerConfig(boolean enabled, int port, String bearerToken) {
        if (port < 1024 || port > 65535) {
            return UiActionResult.fail("INVALID_PORT", RtsI18n.zhEn("端口范围必须在 1024 ~ 65535 之间。", "Port must be between 1024 and 65535."));
        }
        boolean ok = AiAgentController.get().restartLocalServer(enabled, port, bearerToken);
        if (!enabled) {
            return UiActionResult.ok(RtsI18n.zhEn("本地 AI HTTP 接口服务已关闭。", "Local AI HTTP API server stopped."));
        }
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("本地 AI HTTP 服务已启动: ", "Local AI HTTP server started: ")
                        + "http://127.0.0.1:" + getLocalServerPort() + "/api/v1")
                : UiActionResult.fail("PORT_BIND_FAILED",
                        RtsI18n.zhEn("无法绑定本地端口 127.0.0.1:" + port + "，请更换端口重试。",
                                "Failed to bind local port 127.0.0.1:" + port + "; please try another port."));
    }

    public UiActionResult startLocalServer() {
        return setLocalServerConfig(true, RtsConfig.aiLocalServerPort, RtsConfig.aiLocalServerToken);
    }

    public UiActionResult stopLocalServer() {
        return setLocalServerConfig(false, RtsConfig.aiLocalServerPort, RtsConfig.aiLocalServerToken);
    }

    public boolean isLocalServerRunning() {
        return AiAgentController.get().isLocalServerRunning();
    }

    public int getLocalServerPort() {
        return AiAgentController.get().getLocalServerPort();
    }

    public String getLocalMcpUrl() {
        int port = getLocalServerPort();
        return isLocalServerRunning() && port > 0 ? "http://127.0.0.1:" + port + "/mcp" : "";
    }

    public String getLocalServerBaseUrl() {
        int port = getLocalServerPort();
        return (isLocalServerRunning() && port > 0) ? ("http://127.0.0.1:" + port + "/api/v1") : "";
    }

    // =========================================================================
    // 5. AI 工具直接发现与调用
    // =========================================================================

    private static volatile List<ToolDescriptor> cachedToolDescriptorsZh;
    private static volatile List<ToolDescriptor> cachedToolDescriptorsEn;

    /** 列出全部已暴露的 GTNH-RTS AI 工具（纯 Java 实现，未进入世界时亦可安全调用）。 */
    public List<ToolDescriptor> getAvailableTools() {
        return extractToolDescriptors();
    }

    /** 从 {@link AiToolSchema} 返回全部工具描述符的纯 Java 辅助方法（按语言缓存不可变列表）。 */
    public static List<ToolDescriptor> extractToolDescriptors() {
        boolean zh = RtsI18n.isChinese();
        List<ToolDescriptor> cached = zh ? cachedToolDescriptorsZh : cachedToolDescriptorsEn;
        if (cached != null) return cached;
        JsonArray arr = AiToolSchema.buildOpenAiToolsJson();
        List<ToolDescriptor> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (!el.isJsonObject()) continue;
            JsonObject fn = el.getAsJsonObject().getAsJsonObject("function");
            if (fn == null) continue;
            String name = fn.has("name") ? fn.get("name").getAsString() : "";
            String desc = fn.has("description") ? fn.get("description").getAsString() : "";
            String schema = fn.has("parameters") ? fn.get("parameters").toString() : "{}";
            list.add(new ToolDescriptor(name, desc, schema));
        }
        List<ToolDescriptor> unmod = Collections.unmodifiableList(list);
        if (zh) {
            cachedToolDescriptorsZh = unmod;
        } else {
            cachedToolDescriptorsEn = unmod;
        }
        return unmod;
    }

    /** 返回原始 OpenAI Function Calling {@code tools} JSON 数组字符串。 */
    public String getOpenAiToolsJsonString() {
        return AiToolSchema.buildOpenAiToolsJson().toString();
    }

    /** 在客户端线程上同步执行任意一个 AI 工具，并返回紧凑 JSON 字符串。 */
    public String executeToolSync(String toolName, JsonObject args) {
        return AiAgentController.get().executeToolOnClientThread(toolName, args);
    }

    /** 在客户端线程上执行任意一个 AI 工具，并通过回调返回其 JSON 结果。 */
    public void executeToolAsync(String toolName, JsonObject args, Consumer<String> onResultClientThread) {
        AiAgentController.get().executeToolAsync(toolName, args, onResultClientThread);
    }
}
