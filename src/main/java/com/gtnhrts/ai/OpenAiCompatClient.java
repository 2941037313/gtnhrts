package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.client.RtsI18n;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Pure-Java OpenAI-compatible {@code /chat/completions} client with multi-round Function Calling loop.
 *
 * <p>Works with OpenAI, DeepSeek, Gemini OpenAI-compat, Qwen/DashScope, GLM, OneAPI/NewAPI,
 * Ollama, LM Studio, vLLM, or any endpoint implementing standard OpenAI chat completions + tools.</p>
 */
public final class OpenAiCompatClient {

    @FunctionalInterface
    public interface ToolHandler {
        String execute(String toolName, JsonObject arguments);
    }

    /** Optional progress listener for UI status indicators &amp; live tool-call badges during a multi-round turn. */
    public interface TurnListener {
        default void onPhaseChanged(String phaseText) {}
        default void onToolExecuted(ExecutedTool executedTool) {}
    }

    public static final class ConnectionTestResult {
        public final boolean ok;
        public final long latencyMs;
        public final String message;
        public final String endpoint;

        public ConnectionTestResult(boolean ok, long latencyMs, String message, String endpoint) {
            this.ok = ok;
            this.latencyMs = latencyMs;
            this.message = message != null ? message : "";
            this.endpoint = endpoint != null ? endpoint : "";
        }
    }

    public static final class ExecutedTool {
        public final String name;
        public final String argumentsJson;
        public final String resultJson;

        public ExecutedTool(String name, String argumentsJson, String resultJson) {
            this.name = name != null ? name : "";
            this.argumentsJson = argumentsJson != null ? argumentsJson : "{}";
            this.resultJson = resultJson != null ? resultJson : "{}";
        }
    }

    public static final class ChatOutcome {
        public final boolean success;
        public final String reply;
        public final String error;
        public final List<ExecutedTool> executedTools;

        public ChatOutcome(boolean success, String reply, String error, List<ExecutedTool> executedTools) {
            this.success = success;
            this.reply = reply != null ? reply : "";
            this.error = error != null ? error : "";
            this.executedTools = executedTools != null ? executedTools : Collections.emptyList();
        }
    }

    private OpenAiCompatClient() {}

    /** Normalizes base URLs such as {@code https://api.openai.com/v1} or {@code http://localhost:11434/v1}. */
    public static String resolveCompletionsUrl(String baseUrl) {
        String u = (baseUrl == null || baseUrl.trim().isEmpty())
                ? "https://api.openai.com/v1" : baseUrl.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/chat/completions")) {
            return u;
        }
        return u + "/chat/completions";
    }

    /** Resolves API key from explicit config or {@code GTNHRTS_AI_API_KEY} / {@code OPENAI_API_KEY} env vars. */
    public static String resolveEffectiveApiKey(String configuredKey) {
        if (configuredKey != null && !configuredKey.trim().isEmpty()) {
            return configuredKey.trim();
        }
        String env1 = System.getenv("GTNHRTS_AI_API_KEY");
        if (env1 != null && !env1.trim().isEmpty()) return env1.trim();
        String env2 = System.getenv("OPENAI_API_KEY");
        if (env2 != null && !env2.trim().isEmpty()) return env2.trim();
        return "";
    }

    public static boolean isLocalEndpoint(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        return lower.startsWith("http://127.0.0.1")
                || lower.startsWith("http://localhost")
                || lower.startsWith("http://[::1]");
    }

    /** Sends a lightweight connectivity &amp; auth probe (without tools) for UI "Test Connection" buttons. */
    public static ConnectionTestResult testConnection(String baseUrl, String apiKey, String model) {
        String endpoint = resolveCompletionsUrl(baseUrl);
        String effKey = resolveEffectiveApiKey(apiKey);
        if (effKey.isEmpty() && !isLocalEndpoint(endpoint)) {
            return new ConnectionTestResult(false, 0L,
                    RtsI18n.zhEn("未配置 AI API Key（本地 Ollama / LM Studio 除外）。",
                            "AI API Key is not configured (except for local Ollama / LM Studio)."),
                    endpoint);
        }
        List<JsonObject> msgs = new ArrayList<>();
        msgs.add(AiToolSchema.messageObj("user", "Reply with OK"));
        JsonObject req = AiToolSchema.buildChatCompletionsRequest(model, msgs, false);
        req.addProperty("max_tokens", 16);
        long t0 = System.currentTimeMillis();
        HttpResult http = postJson(endpoint, effKey, req.toString());
        long elapsed = Math.max(0L, System.currentTimeMillis() - t0);
        if (!http.ok) {
            return new ConnectionTestResult(false, elapsed, http.errorMessage, endpoint);
        }
        try {
            AiToolSchema.ParsedAssistantMessage parsed = AiToolSchema.parseAssistantResponse(http.body);
            String reply = parsed.content.trim().isEmpty() ? "OK" : parsed.content.trim();
            return new ConnectionTestResult(true, elapsed,
                    RtsI18n.zhEn("连接成功 (" + elapsed + "ms): " + reply, "Connected (" + elapsed + "ms): " + reply),
                    endpoint);
        } catch (Throwable t) {
            return new ConnectionTestResult(false, elapsed,
                    RtsI18n.zhEn("响应解析失败: ", "Failed to parse response: ") + t.getMessage(), endpoint);
        }
    }

    /** Executes a complete natural-language turn with automatic multi-round tool calling. */
    public static ChatOutcome runConversation(String baseUrl,
                                              String apiKey,
                                              String model,
                                              String systemPrompt,
                                              List<JsonObject> priorHistory,
                                              String userMessage,
                                              int maxToolRounds,
                                              ToolHandler toolHandler) {
        return runConversation(baseUrl, apiKey, model, systemPrompt, priorHistory,
                userMessage, maxToolRounds, toolHandler, null, null);
    }

    /**
     * Executes a complete natural-language turn with optional cancellation flag and live UI progress listener.
     */
    public static ChatOutcome runConversation(String baseUrl,
                                              String apiKey,
                                              String model,
                                              String systemPrompt,
                                              List<JsonObject> priorHistory,
                                              String userMessage,
                                              int maxToolRounds,
                                              ToolHandler toolHandler,
                                              BooleanSupplier isCancelled,
                                              TurnListener listener) {
        String endpoint = resolveCompletionsUrl(baseUrl);
        String effKey = resolveEffectiveApiKey(apiKey);
        if (effKey.isEmpty() && !isLocalEndpoint(endpoint)) {
            return new ChatOutcome(false, "",
                    RtsI18n.zhEn("未配置 AI API Key！请在 UI 的 AI 设置面板（或 config/gtnhrts.cfg）中填写 API Key（本地 Ollama/LM Studio 除外）。",
                            "AI API Key is not configured! Please set your API Key in the AI settings panel (or config/gtnhrts.cfg), unless using local Ollama/LM Studio."),
                    Collections.emptyList());
        }

        List<JsonObject> messages = new ArrayList<>();
        messages.add(AiToolSchema.messageObj("system", systemPrompt));
        if (priorHistory != null) {
            for (JsonObject h : priorHistory) {
                if (h != null) messages.add(h);
            }
        }
        messages.add(AiToolSchema.messageObj("user", userMessage));

        List<ExecutedTool> executed = new ArrayList<>();
        int rounds = Math.max(1, Math.min(16, maxToolRounds));
        String cancelMsg = RtsI18n.zhEn("已取消当前 AI 请求。", "Cancelled current AI request.");

        for (int round = 0; round < rounds; round++) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                return new ChatOutcome(false, "", cancelMsg, executed);
            }
            if (listener != null) {
                listener.onPhaseChanged(round == 0
                        ? RtsI18n.zhEn("思考中...", "Thinking...")
                        : RtsI18n.zhEn("分析工具结果 (第 " + (round + 1) + " 轮)...",
                                "Analyzing tool results (round " + (round + 1) + ")..."));
            }
            JsonObject reqBody = AiToolSchema.buildChatCompletionsRequest(model, messages, true);
            HttpResult http = postJson(endpoint, effKey, reqBody.toString());
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                return new ChatOutcome(false, "", cancelMsg, executed);
            }
            if (!http.ok) {
                return new ChatOutcome(false, "", http.errorMessage, executed);
            }

            AiToolSchema.ParsedAssistantMessage parsed;
            try {
                parsed = AiToolSchema.parseAssistantResponse(http.body);
            } catch (Throwable t) {
                return new ChatOutcome(false, "",
                        RtsI18n.zhEn("解析 AI 响应 JSON 失败: ", "Failed to parse AI response JSON: ") + t.getMessage(),
                        executed);
            }

            if (!parsed.hasToolCalls()) {
                String finalText = parsed.content.trim();
                if (finalText.isEmpty() && !executed.isEmpty()) {
                    finalText = RtsI18n.zhEn("已执行 " + executed.size() + " 项模组操作。",
                            "Executed " + executed.size() + " mod actions.");
                }
                return new ChatOutcome(true, finalText, "", executed);
            }

            // Append assistant message with tool_calls (preserving original OpenAI structure!)
            JsonObject assistantMsg = parsed.rawAssistantMessage != null
                    ? parsed.rawAssistantMessage
                    : buildSyntheticAssistantToolMessage(parsed);
            if (!assistantMsg.has("role")) {
                assistantMsg.addProperty("role", "assistant");
            }
            messages.add(assistantMsg);

            for (AiToolSchema.ParsedToolCall call : parsed.toolCalls) {
                if (isCancelled != null && isCancelled.getAsBoolean()) {
                    return new ChatOutcome(false, "", cancelMsg, executed);
                }
                if (listener != null) {
                    listener.onPhaseChanged(RtsI18n.zhEn("调用工具: ", "Calling tool: ") + call.name);
                }
                String toolResultJson;
                try {
                    toolResultJson = toolHandler != null
                            ? toolHandler.execute(call.name, call.arguments)
                            : "{\"ok\":false,\"error\":\"No tool handler attached\"}";
                } catch (Throwable t) {
                    JsonObject err = new JsonObject();
                    err.addProperty("ok", false);
                    err.addProperty("error", "Tool execution error: " + t.getMessage());
                    toolResultJson = err.toString();
                }
                if (toolResultJson == null || toolResultJson.trim().isEmpty()) {
                    toolResultJson = "{\"ok\":true}";
                }
                ExecutedTool et = new ExecutedTool(call.name, call.rawArguments, toolResultJson);
                executed.add(et);
                if (listener != null) {
                    listener.onToolExecuted(et);
                }
                messages.add(AiToolSchema.toolResultMessageObj(call.id, call.name, toolResultJson));
            }
        }

        if (isCancelled != null && isCancelled.getAsBoolean()) {
            return new ChatOutcome(false, "", cancelMsg, executed);
        }
        if (listener != null) {
            listener.onPhaseChanged(RtsI18n.zhEn("整理最终回复...", "Composing final reply..."));
        }
        // Hit maxToolRounds — request one final text summary without tools
        JsonObject finalReq = AiToolSchema.buildChatCompletionsRequest(model, messages, false);
        HttpResult finalHttp = postJson(endpoint, effKey, finalReq.toString());
        if (finalHttp.ok) {
            try {
                AiToolSchema.ParsedAssistantMessage p = AiToolSchema.parseAssistantResponse(finalHttp.body);
                if (!p.content.trim().isEmpty()) {
                    return new ChatOutcome(true, p.content.trim(), "", executed);
                }
            } catch (Throwable ignored) {}
        }
        return new ChatOutcome(true,
                RtsI18n.zhEn("已完成 " + executed.size() + " 项工具调用。", "Completed " + executed.size() + " tool calls."),
                "", executed);
    }

    private static JsonObject buildSyntheticAssistantToolMessage(AiToolSchema.ParsedAssistantMessage parsed) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", parsed.content);
        JsonArray arr = new JsonArray();
        for (AiToolSchema.ParsedToolCall c : parsed.toolCalls) {
            JsonObject tc = new JsonObject();
            tc.addProperty("id", c.id);
            tc.addProperty("type", "function");
            JsonObject fn = new JsonObject();
            fn.addProperty("name", c.name);
            fn.addProperty("arguments", c.rawArguments);
            tc.add("function", fn);
            arr.add(tc);
        }
        msg.add("tool_calls", arr);
        return msg;
    }

    private static final class HttpResult {
        final boolean ok;
        final String body;
        final String errorMessage;

        HttpResult(boolean ok, String body, String errorMessage) {
            this.ok = ok;
            this.body = body;
            this.errorMessage = errorMessage;
        }
    }

    private static HttpResult postJson(String endpoint, String apiKey, String jsonBody) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(90000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            if (apiKey != null && !apiKey.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            }

            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = readAllUtf8(is);
            if (code >= 200 && code < 300) {
                return new HttpResult(true, body, "");
            }
            String errDetail = extractApiErrorMessage(body);
            if (code == 401) {
                return new HttpResult(false, body,
                        RtsI18n.zhEn("AI API 鉴权失败 (HTTP 401)，请检查 API Key: ",
                                "AI API authentication failed (HTTP 401), please check API Key: ") + errDetail);
            } else if (code == 429) {
                return new HttpResult(false, body,
                        RtsI18n.zhEn("AI API 触发频率/额度限制 (HTTP 429): ",
                                "AI API rate/quota limit exceeded (HTTP 429): ") + errDetail);
            } else if (code == 404) {
                return new HttpResult(false, body,
                        RtsI18n.zhEn("AI API 地址或模型不存在 (HTTP 404): ",
                                "AI API endpoint or model not found (HTTP 404): ") + endpoint + " | " + errDetail);
            }
            return new HttpResult(false, body,
                    RtsI18n.zhEn("AI API 请求失败 (HTTP " + code + "): ",
                            "AI API request failed (HTTP " + code + "): ") + errDetail);
        } catch (Throwable t) {
            return new HttpResult(false, "",
                    RtsI18n.zhEn("无法连接 AI API (" + endpoint + "): ",
                            "Unable to connect to AI API (" + endpoint + "): ")
                            + t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractApiErrorMessage(String body) {
        if (body == null || body.trim().isEmpty()) return "(empty body)";
        try {
            JsonElement el = new JsonParser().parse(body);
            if (el.isJsonObject()) {
                JsonObject obj = el.getAsJsonObject();
                if (obj.has("error")) {
                    JsonElement ee = obj.get("error");
                    if (ee.isJsonObject() && ee.getAsJsonObject().has("message")) {
                        return ee.getAsJsonObject().get("message").getAsString();
                    }
                    return ee.toString();
                }
            }
        } catch (Throwable ignored) {}
        return body.length() > 240 ? body.substring(0, 240) + "..." : body;
    }

    private static String readAllUtf8(InputStream is) {
        if (is == null) return "";
        try (InputStream in = is; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
