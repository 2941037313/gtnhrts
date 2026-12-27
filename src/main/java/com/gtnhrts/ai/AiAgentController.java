package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.Tags;
import com.gtnhrts.api.ui.AiChatLog;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 支撑 {@link AiUiApi} 与 {@link AiLocalApiServer} 的纯客户端核心 AI 协调器。
 *
 * <p>不注册任何聊天指令——所有玩家交互均通过 {@link com.gtnhrts.api.ui.RtsUiApi#ai()}
 * 或本地 localhost HTTP+JSON API 完成。</p>
 */
public final class AiAgentController {
    private static final AiAgentController INSTANCE = new AiAgentController();
    private static final int MAX_HISTORY_MESSAGES = 16;
    private static final int MAX_UI_CHAT_MESSAGES = 200;

    private final ConcurrentLinkedQueue<Runnable> clientThreadQueue = new ConcurrentLinkedQueue<>();
    private final Deque<JsonObject> chatHistory = new ArrayDeque<>();
    private final AiChatLog uiChatLog = new AiChatLog(MAX_UI_CHAT_MESSAGES);
    private final CopyOnWriteArrayList<AiUiApi.AiUiListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gtnhrts-ai-agent");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gtnhrts-ai-probe");
        t.setDaemon(true);
        return t;
    });

    private volatile Thread clientThreadRef;
    private volatile String activePhase = "";
    private volatile Future<?> activeFuture;
    private volatile AiLocalApiServer localServer;
    private boolean shutdownRegistered;

    private AiAgentController() {}

    public static AiAgentController get() {
        return INSTANCE;
    }

    public boolean isBusy() {
        return busy.get();
    }

    public String getActivePhase() {
        return activePhase;
    }

    public AiChatLog getUiChatLog() {
        return uiChatLog;
    }

    public void addUiListener(AiUiApi.AiUiListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeUiListener(AiUiApi.AiUiListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public synchronized void clearHistory() {
        chatHistory.clear();
        uiChatLog.clear();
        postToClientThread(() -> {
            for (AiUiApi.AiUiListener l : listeners) {
                try {
                    l.onHistoryCleared();
                } catch (Throwable ignored) {}
            }
        });
    }

    public synchronized int getHistoryMessageCount() {
        return chatHistory.size();
    }

    public synchronized List<JsonObject> getHistorySnapshot() {
        return new ArrayList<>(chatHistory);
    }

    public AiChatLog.Message appendSystemNotice(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        AiChatLog.Message msg = uiChatLog.append(AiChatLog.Role.SYSTEM, text.trim());
        notifyMessageAdded(msg);
        return msg;
    }

    public boolean isLocalServerRunning() {
        var current = localServer;
        return current != null && current.isRunning();
    }

    public int getLocalServerPort() {
        var current = localServer;
        return current != null ? current.getBoundPort() : -1;
    }

    public void startLocalServerIfEnabled() {
        if (!RtsConfig.aiLocalServerEnabled) {
            stopLocalServer();
            return;
        }
        restartLocalServer(true, RtsConfig.aiLocalServerPort, RtsConfig.aiLocalServerToken);
    }

    public synchronized boolean restartLocalServer(boolean enabled, int port, String token) {
        RtsConfig.aiLocalServerEnabled = enabled;
        RtsConfig.aiLocalServerPort = Math.max(1024, Math.min(65535, port));
        RtsConfig.aiLocalServerToken = token != null ? token.trim() : "";
        RtsConfig.save();

        stopLocalServer();
        boolean ok = true;
        if (!enabled) {
            GtnhRtsMod.LOG.info("[AI] Local AI HTTP server disabled.");
        } else {
            try {
                AiLocalApiServer srv = new AiLocalApiServer(new AiLocalApiServer.Backend() {
                    @Override
                    public boolean isInWorld() {
                        Minecraft mc = Minecraft.getMinecraft();
                        return mc != null && mc.thePlayer != null && mc.theWorld != null;
                    }

                    @Override
                    public String getModVersion() {
                        return Tags.VERSION;
                    }

                    @Override
                    public String executeTool(String toolName, JsonObject arguments) {
                        return executeToolOnClientThread(toolName, arguments);
                    }

                    @Override
                    public JsonObject handleChat(String message) {
                        OpenAiCompatClient.ChatOutcome outcome = askBlocking(message);
                        JsonObject out = new JsonObject();
                        out.addProperty("ok", outcome.success);
                        out.addProperty("reply", outcome.reply);
                        if (!outcome.error.isEmpty()) out.addProperty("error", outcome.error);
                        JsonArray arr = new JsonArray();
                        for (OpenAiCompatClient.ExecutedTool et : outcome.executedTools) {
                            JsonObject to = new JsonObject();
                            to.addProperty("name", et.name);
                            to.addProperty("arguments", et.argumentsJson);
                            to.addProperty("result", et.resultJson);
                            arr.add(to);
                        }
                        out.add("executedTools", arr);
                        return out;
                    }
                });
                srv.start(RtsConfig.aiLocalServerPort, RtsConfig.aiLocalServerToken);
                localServer = srv;
                if (!shutdownRegistered) {
                    Runtime.getRuntime().addShutdownHook(new Thread(this::stopLocalServer, "gtnhrts-ai-http-shutdown"));
                    shutdownRegistered = true;
                }
                GtnhRtsMod.LOG.info("[AI] Local AI HTTP+JSON API listening on http://127.0.0.1:{}/api/v1 (auth={})",
                        srv.getBoundPort(), !RtsConfig.aiLocalServerToken.isEmpty());
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[AI] Failed to start local AI HTTP server on 127.0.0.1:{}: {}",
                        RtsConfig.aiLocalServerPort, t.toString());
                ok = false;
            }
        }
        notifyConfigChanged();
        return ok;
    }

    public synchronized void stopLocalServer() {
        if (localServer != null) {
            localServer.stop();
            localServer = null;
        }
    }

    // -------------------------------------------------------------------------
    // 运行时配置 Setter（供 UI 调用并自动持久化至 config/gtnhrts.cfg）
    // -------------------------------------------------------------------------

    public void setApiConfig(String baseUrl, String apiKey, String model) {
        if (baseUrl != null && !baseUrl.trim().isEmpty()) {
            RtsConfig.aiApiBaseUrl = baseUrl.trim();
        }
        if (apiKey != null) {
            RtsConfig.aiApiKey = apiKey.trim();
        }
        if (model != null && !model.trim().isEmpty()) {
            RtsConfig.aiModel = model.trim();
        }
        RtsConfig.save();
        notifyConfigChanged();
    }

    public void updateFullLlmConfig(boolean apiEnabled,
                                    String baseUrl,
                                    String apiKey,
                                    String model,
                                    int maxToolRounds,
                                    String systemPromptExtra) {
        RtsConfig.aiApiEnabled = apiEnabled;
        if (baseUrl != null && !baseUrl.trim().isEmpty()) {
            RtsConfig.aiApiBaseUrl = baseUrl.trim();
        }
        if (apiKey != null) {
            RtsConfig.aiApiKey = apiKey.trim();
        }
        if (model != null && !model.trim().isEmpty()) {
            RtsConfig.aiModel = model.trim();
        }
        RtsConfig.aiMaxToolRounds = Math.max(1, Math.min(16, maxToolRounds));
        RtsConfig.aiSystemPromptExtra = systemPromptExtra != null ? systemPromptExtra.trim() : "";
        RtsConfig.save();
        notifyConfigChanged();
    }

    public void notifyConfigChanged() {
        postToClientThread(() -> {
            AiUiApi.AiConfigSnapshot snap = AiUiApi.get().getConfig();
            for (AiUiApi.AiUiListener l : listeners) {
                try {
                    l.onConfigChanged(snap);
                } catch (Throwable ignored) {}
            }
        });
    }

    public String getMaskedApiKey() {
        String key = OpenAiCompatClient.resolveEffectiveApiKey(RtsConfig.aiApiKey);
        if (key.isEmpty()) return RtsI18n.zhEn("(未配置)", "(Not set)");
        if (key.length() <= 8) return "****";
        return key.substring(0, 4) + "..." + key.substring(key.length() - 4);
    }

    public boolean cancelCurrentRequest() {
        if (!busy.get()) return false;
        cancelRequested.set(true);
        Future<?> fut = activeFuture;
        if (fut != null) {
            fut.cancel(true);
        }
        setBusyPhase(true, RtsI18n.zhEn("正在取消...", "Cancelling..."));
        return true;
    }

    public void testConnectionAsync(Consumer<UiActionResult> onFinishedClientThread) {
        final String url = RtsConfig.aiApiBaseUrl;
        final String key = RtsConfig.aiApiKey;
        final String model = RtsConfig.aiModel;
        probeExecutor.submit(() -> {
            OpenAiCompatClient.ConnectionTestResult res = OpenAiCompatClient.testConnection(url, key, model);
            UiActionResult uiRes = res.ok
                    ? UiActionResult.ok(res.message)
                    : UiActionResult.fail("CONNECTION_FAILED", res.message);
            if (onFinishedClientThread != null) {
                postToClientThread(() -> onFinishedClientThread.accept(uiRes));
            }
        });
    }

    // -------------------------------------------------------------------------
    // 异步与阻塞式 AI 对话入口
    // -------------------------------------------------------------------------

    /** 将 {@code userPrompt} 异步发送至已配置的 OpenAI 兼容 AI 模型。 */
    public boolean askAsync(String userPrompt, Consumer<OpenAiCompatClient.ChatOutcome> onFinishedClientThread) {
        if (userPrompt == null || userPrompt.trim().isEmpty()) return false;
        if (!RtsConfig.aiApiEnabled) {
            OpenAiCompatClient.ChatOutcome err = new OpenAiCompatClient.ChatOutcome(
                    false, "",
                    RtsI18n.zhEn("AI API 已在设置中禁用 (aiApiEnabled=false)", "AI API is disabled in settings (aiApiEnabled=false)"),
                    Collections.emptyList());
            if (onFinishedClientThread != null) {
                postToClientThread(() -> onFinishedClientThread.accept(err));
            }
            return false;
        }
        if (!busy.compareAndSet(false, true)) {
            OpenAiCompatClient.ChatOutcome err = new OpenAiCompatClient.ChatOutcome(
                    false, "",
                    RtsI18n.zhEn("AI 正在处理上一条指令，请稍候...", "AI is busy processing the previous request; please wait..."),
                    Collections.emptyList());
            if (onFinishedClientThread != null) {
                postToClientThread(() -> onFinishedClientThread.accept(err));
            }
            return false;
        }
        cancelRequested.set(false);
        final String prompt = userPrompt.trim();
        AiChatLog.Message userMsg = uiChatLog.append(AiChatLog.Role.USER, prompt);
        notifyMessageAdded(userMsg);
        setBusyPhase(true, RtsI18n.zhEn("思考中...", "Thinking..."));

        activeFuture = aiExecutor.submit(() -> {
            OpenAiCompatClient.ChatOutcome outcome;
            try {
                outcome = runTurnInternal(prompt);
            } catch (Throwable t) {
                outcome = new OpenAiCompatClient.ChatOutcome(
                        false, "", RtsI18n.zhEn("AI 调用异常: ", "AI invocation error: ") + t.getMessage(), Collections.emptyList());
            } finally {
                activeFuture = null;
                busy.set(false);
                cancelRequested.set(false);
                setBusyPhase(false, "");
            }
            final OpenAiCompatClient.ChatOutcome finalOutcome = outcome;
            recordOutcomeToUiLog(finalOutcome);
            postToClientThread(() -> {
                for (AiUiApi.AiUiListener l : listeners) {
                    try {
                        l.onTurnFinished(finalOutcome);
                    } catch (Throwable ignored) {}
                }
                if (onFinishedClientThread != null) {
                    onFinishedClientThread.accept(finalOutcome);
                }
            });
        });
        return true;
    }

    /** 阻塞式自然语言对话轮次（供本地 HTTP {@code POST /api/v1/chat} 使用）。 */
    public OpenAiCompatClient.ChatOutcome askBlocking(String userPrompt) {
        if (userPrompt == null || userPrompt.trim().isEmpty()) {
            return new OpenAiCompatClient.ChatOutcome(false, "", "Empty prompt", Collections.emptyList());
        }
        if (!RtsConfig.aiApiEnabled) {
            return new OpenAiCompatClient.ChatOutcome(false, "", "aiApiEnabled=false", Collections.emptyList());
        }
        if (!busy.compareAndSet(false, true)) {
            return new OpenAiCompatClient.ChatOutcome(false, "", "AI is busy processing another request", Collections.emptyList());
        }
        cancelRequested.set(false);
        String prompt = userPrompt.trim();
        AiChatLog.Message userMsg = uiChatLog.append(AiChatLog.Role.USER, prompt);
        notifyMessageAdded(userMsg);
        setBusyPhase(true, RtsI18n.zhEn("思考中...", "Thinking..."));
        try {
            OpenAiCompatClient.ChatOutcome outcome = runTurnInternal(prompt);
            recordOutcomeToUiLog(outcome);
            postToClientThread(() -> {
                for (AiUiApi.AiUiListener l : listeners) {
                    try {
                        l.onTurnFinished(outcome);
                    } catch (Throwable ignored) {}
                }
            });
            return outcome;
        } finally {
            busy.set(false);
            cancelRequested.set(false);
            setBusyPhase(false, "");
        }
    }

    private OpenAiCompatClient.ChatOutcome runTurnInternal(String prompt) {
        String liveCtx = runOnClientThreadBlocking(() ->
                AiToolExecutor.buildCompactContextSummary(Minecraft.getMinecraft()),
                RtsI18n.zhEn("未在世界中", "Not in world"));
        String systemPrompt = AiToolSchema.buildDefaultSystemPrompt(liveCtx, RtsConfig.aiSystemPromptExtra);
        List<JsonObject> history = getHistorySnapshot();

        OpenAiCompatClient.TurnListener progressListener = new OpenAiCompatClient.TurnListener() {
            @Override
            public void onPhaseChanged(String phaseText) {
                setBusyPhase(true, phaseText);
            }

            @Override
            public void onToolExecuted(OpenAiCompatClient.ExecutedTool et) {
                AiChatLog.Message toolMsg = uiChatLog.appendToolCall(et.name, et.argumentsJson, et.resultJson);
                notifyMessageAdded(toolMsg);
                postToClientThread(() -> {
                    for (AiUiApi.AiUiListener l : listeners) {
                        try {
                            l.onToolCalled(et.name, et.argumentsJson, et.resultJson);
                        } catch (Throwable ignored) {}
                    }
                });
            }
        };

        OpenAiCompatClient.ChatOutcome outcome = OpenAiCompatClient.runConversation(
                RtsConfig.aiApiBaseUrl,
                RtsConfig.aiApiKey,
                RtsConfig.aiModel,
                systemPrompt,
                history,
                prompt,
                RtsConfig.aiMaxToolRounds,
                this::executeToolOnClientThread,
                cancelRequested::get,
                progressListener);

        if (outcome.success && !outcome.reply.isEmpty()) {
            synchronized (this) {
                chatHistory.addLast(AiToolSchema.messageObj("user", prompt));
                chatHistory.addLast(AiToolSchema.messageObj("assistant", outcome.reply));
                while (chatHistory.size() > MAX_HISTORY_MESSAGES) {
                    chatHistory.removeFirst();
                }
            }
        }
        return outcome;
    }

    private void recordOutcomeToUiLog(OpenAiCompatClient.ChatOutcome outcome) {
        if (outcome == null) return;
        if (outcome.success) {
            AiChatLog.Message msg = uiChatLog.appendAssistant(outcome.reply, outcome.executedTools);
            notifyMessageAdded(msg);
        } else {
            AiChatLog.Message msg = uiChatLog.append(AiChatLog.Role.ERROR, outcome.error);
            notifyMessageAdded(msg);
        }
    }

    private void setBusyPhase(boolean isBusy, String phase) {
        String p = phase != null ? phase : "";
        this.activePhase = p;
        postToClientThread(() -> {
            for (AiUiApi.AiUiListener l : listeners) {
                try {
                    l.onBusyStateChanged(isBusy, p);
                } catch (Throwable ignored) {}
            }
        });
    }

    private void notifyMessageAdded(AiChatLog.Message msg) {
        if (msg == null) return;
        postToClientThread(() -> {
            for (AiUiApi.AiUiListener l : listeners) {
                try {
                    l.onMessageAdded(msg);
                } catch (Throwable ignored) {}
            }
        });
    }

    /** 若当前已在 Minecraft 客户端线程则立即执行 {@code task}，否则排入下一 tick 队列。 */
    public void postToClientThread(Runnable task) {
        if (task == null) return;
        if (Thread.currentThread() == clientThreadRef) {
            try {
                task.run();
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("[AI] Immediate client-thread task failed", t);
            }
        } else {
            clientThreadQueue.add(task);
        }
    }

    /** 线程安全的工具调用：切换至 Minecraft 客户端线程执行，最多等待 10 秒（已收到取消请求时立即拦截，杜绝 STOP 后残留工具重拉起矿工，FIX-062）。 */
    public String executeToolOnClientThread(String toolName, JsonObject args) {
        if (cancelRequested.get()) {
            return "{\"ok\":false,\"error\":\"Cancelled by STOP\"}";
        }
        if (Thread.currentThread() == clientThreadRef) {
            return AiToolExecutor.executeOnClientThread(toolName, args);
        }
        return runOnClientThreadBlocking(
                () -> cancelRequested.get()
                        ? "{\"ok\":false,\"error\":\"Cancelled by STOP\"}"
                        : AiToolExecutor.executeOnClientThread(toolName, args),
                "{\"ok\":false,\"error\":\"Client thread timed out executing tool " + toolName + "\"}");
    }

    public void executeToolAsync(String toolName, JsonObject args, Consumer<String> onResultClientThread) {
        postToClientThread(() -> {
            String res = AiToolExecutor.executeOnClientThread(toolName, args);
            if (onResultClientThread != null) {
                onResultClientThread.accept(res);
            }
        });
    }

    private String runOnClientThreadBlocking(java.util.concurrent.Callable<String> task, String fallbackOnTimeout) {
        CompletableFuture<String> fut = new CompletableFuture<>();
        Runnable pending = () -> {
            if (fut.isCancelled()) return;
            try {
                fut.complete(task.call());
            } catch (Throwable t) {
                fut.complete("{\"ok\":false,\"error\":\"" + t.getClass().getSimpleName() + ": " + t.getMessage() + "\"}");
            }
        };
        clientThreadQueue.add(pending);
        try {
            return fut.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException | java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException ex) {
            // 连接关闭或等待超时后，不能让尚未执行的旧命令在下一帧突然生效。
            fut.cancel(false);
            clientThreadQueue.remove(pending);
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return fallbackOnTimeout;
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        clientThreadRef = Thread.currentThread();
        int processed = 0;
        Runnable r;
        while (processed < 32 && (r = clientThreadQueue.poll()) != null) {
            processed++;
            try {
                r.run();
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("[AI] Client-thread task failed", t);
            }
        }
    }
}
