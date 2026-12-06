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
 * Complete UI API for the GTNH-RTS Pure-Client AI Assistant &amp; Local HTTP+JSON Tool Server.
 *
 * <p>No chat commands are bound — wire your custom Minecraft GUI / ModularUI / overlay directly
 * to {@link RtsUiApi#ai()} (or {@link #get()}).</p>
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

    /** Reactive UI listener; ALL callbacks are dispatched on the Minecraft Client Thread. */
    public interface AiUiListener {
        default void onMessageAdded(AiChatLog.Message message) {}
        default void onBusyStateChanged(boolean busy, String activePhase) {}
        default void onToolCalled(String toolName, String argsJson, String resultJson) {}
        default void onTurnFinished(OpenAiCompatClient.ChatOutcome outcome) {}
        default void onHistoryCleared() {}
        default void onConfigChanged(AiConfigSnapshot config) {}
    }

    /** Immutable snapshot of all AI LLM + local HTTP server configuration fields for UI form binding. */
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

    /** Live AI execution status snapshot for HUD badges / status strips. */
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

    /** Metadata descriptor for one exposed AI tool (26 tools total), useful for UI tool lists/debuggers. */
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
    //  1. Chat & Conversation Control
    // =========================================================================

    /**
     * Sends a natural-language prompt to the configured AI model asynchronously.
     * Automatically appends USER / TOOL_CALL / ASSISTANT / ERROR entries to {@link #getMessages()}
     * and dispatches live callbacks to all registered {@link AiUiListener}s on the Client Thread.
     */
    public UiActionResult sendMessage(String prompt) {
        return sendMessage(prompt, null);
    }

    /** Sends a prompt asynchronously with an optional per-request completion callback on the Client Thread. */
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

    /** Cancels an in-flight AI request (stops further tool-calling rounds and interrupts worker thread). */
    public UiActionResult cancelCurrentRequest() {
        boolean ok = AiAgentController.get().cancelCurrentRequest();
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已请求取消当前 AI 任务。", "Requested cancellation of current AI task."))
                : UiActionResult.fail("NOT_BUSY", RtsI18n.zhEn("当前没有正在运行的 AI 请求。", "No AI request is currently running."));
    }

    /** Returns an immutable chronological snapshot of the UI chat log (persists across GUI reopen). */
    public List<AiChatLog.Message> getMessages() {
        return AiAgentController.get().getUiChatLog().snapshot();
    }

    /** Clears both the LLM multi-turn context history and the UI chat log. */
    public void clearConversation() {
        AiAgentController.get().clearHistory();
    }

    /** Appends a local system notice bubble into the UI chat log. */
    public AiChatLog.Message appendSystemNotice(String text) {
        return AiAgentController.get().appendSystemNotice(text);
    }

    /** Curated quick-prompt suggestions suitable for 1-click UI prompt chips. */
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
    //  2. Reactive UI Listeners (Client Thread Guaranteed)
    // =========================================================================

    public void addListener(AiUiListener listener) {
        AiAgentController.get().addUiListener(listener);
    }

    public void removeListener(AiUiListener listener) {
        AiAgentController.get().removeUiListener(listener);
    }

    // =========================================================================
    //  3. LLM Provider Presets & Configuration (Auto-Persisted)
    // =========================================================================

    public List<AiProviderPreset> getProviderPresets() {
        return Collections.unmodifiableList(Arrays.asList(AiProviderPreset.values()));
    }

    /** Applies a built-in provider preset's base URL &amp; default model (preserves existing API key). */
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

    /** Batch-saves all LLM settings from a Settings form in one call and persists to config/gtnhrts.cfg. */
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

    /** Tests connectivity &amp; authentication asynchronously and invokes callback on the Client Thread. */
    public void testConnectionAsync(Consumer<UiActionResult> onFinishedClientThread) {
        AiAgentController.get().testConnectionAsync(onFinishedClientThread);
    }

    // =========================================================================
    //  4. Localhost HTTP+JSON Server Control (127.0.0.1)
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

    public String getLocalServerBaseUrl() {
        int port = getLocalServerPort();
        return (isLocalServerRunning() && port > 0) ? ("http://127.0.0.1:" + port + "/api/v1") : "";
    }

    // =========================================================================
    //  5. Direct AI Tool Discovery & Execution (All 26 Tools)
    // =========================================================================

    private static volatile List<ToolDescriptor> cachedToolDescriptorsZh;
    private static volatile List<ToolDescriptor> cachedToolDescriptorsEn;

    /** Lists all 26 exposed GTNH-RTS AI tools (pure-Java, safe outside a world too). */
    public List<ToolDescriptor> getAvailableTools() {
        return extractToolDescriptors();
    }

    /** Pure-Java helper returning all 26 tool descriptors from {@link AiToolSchema} (cached immutable list per language). */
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

    /** Returns the raw OpenAI Function Calling {@code tools} JSON array string. */
    public String getOpenAiToolsJsonString() {
        return AiToolSchema.buildOpenAiToolsJson().toString();
    }

    /** Executes any of the 26 AI tools synchronously on the Client Thread and returns compact JSON. */
    public String executeToolSync(String toolName, JsonObject args) {
        return AiAgentController.get().executeToolOnClientThread(toolName, args);
    }

    /** Executes any of the 26 AI tools on the Client Thread and returns its JSON result via callback. */
    public void executeToolAsync(String toolName, JsonObject args, Consumer<String> onResultClientThread) {
        AiAgentController.get().executeToolAsync(toolName, args, onResultClientThread);
    }
}
