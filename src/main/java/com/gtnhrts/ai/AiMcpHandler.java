package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 内置 MCP（Streamable HTTP / JSON-RPC 2.0）处理器，挂载在 {@link AiLocalApiServer}
 * 的 {@code /mcp} 路径上，与 REST API 共用端口、鉴权与线程池。
 *
 * <p>工具定义来自 {@link AiToolSchema#buildOpenAiToolsJson()}（OpenAI function 格式），
 * 在此转换为 MCP 的 {@code {name, description, inputSchema}} 格式；工具调用委托给
 * {@link AiLocalApiServer.Backend#executeTool(String, JsonObject)}，该接口的实现已通过
 * {@code AiAgentController.executeToolOnClientThread} 保证在 Minecraft 客户端线程执行，
 * 因此本处理器可在 HTTP 线程池中安全调用。</p>
 *
 * <p>WorkBuddy 配置：streamableHttp → {@code http://127.0.0.1:25575/mcp}。</p>
 */
public final class AiMcpHandler implements HttpHandler {
    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final String SERVER_NAME = "gtnhrts-mcp";
    private static final String SERVER_VERSION = "1.0.0";
    private static final int MAX_BODY = 8 * 1024 * 1024;
    private static final JsonParser PARSER = new JsonParser();

    private final AiLocalApiServer.Backend backend;
    private final String authToken;
    private final Map<String, Long> sessions = new ConcurrentHashMap<String, Long>();
    private final List<OutputStream> sseStreams = Collections.synchronizedList(new ArrayList<OutputStream>());

    public AiMcpHandler(AiLocalApiServer.Backend backend, String authToken) {
        this.backend = backend;
        this.authToken = authToken == null ? "" : authToken.trim();
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        applyCors(ex);
        String method = ex.getRequestMethod();
        try {
            if ("OPTIONS".equals(method)) {
                replyEmpty(ex, 204);
                return;
            }
            if (!authorized(ex)) {
                replyJson(ex, 401, error(null, -32001, "Unauthorized: Bearer/API key mismatch"));
                return;
            }
            if ("GET".equals(method)) {
                handleSse(ex);
                return;
            }
            if ("DELETE".equals(method)) {
                String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
                if (sid != null) sessions.remove(sid);
                replyEmpty(ex, 204);
                return;
            }
            if (!"POST".equals(method)) {
                replyJson(ex, 405, error(null, -32600, "Method not allowed"));
                return;
            }

            byte[] body = readBody(ex);
            if (body.length == 0) {
                replyJson(ex, 400, error(null, -32700, "Empty request body"));
                return;
            }
            JsonElement parsed;
            try {
                parsed = PARSER.parse(new String(body, StandardCharsets.UTF_8));
            } catch (Throwable t) {
                replyJson(ex, 400, error(null, -32700, "Parse error: " + t.getMessage()));
                return;
            }

            JsonElement response = dispatch(parsed, ex);
            if (response == null) {
                replyEmpty(ex, 202); // 通知类，无响应体
            } else {
                replyJson(ex, 200, response);
            }
        } catch (Throwable t) {
            try {
                replyJson(ex, 500, error(null, -32603, "Internal error: " + t.getMessage()));
            } catch (IOException ignored) {}
        }
    }

    /** 关闭时释放 SSE 长连接。 */
    public void close() {
        synchronized (sseStreams) {
            for (OutputStream os : sseStreams) {
                try { os.close(); } catch (IOException ignored) {}
            }
            sseStreams.clear();
        }
    }

    // ---------------- 协议分发 ----------------

    private JsonElement dispatch(JsonElement parsed, HttpExchange ex) {
        if (parsed.isJsonArray()) {
            JsonArray responses = new JsonArray();
            for (JsonElement item : parsed.getAsJsonArray()) {
                JsonElement r = dispatchOne(item, ex);
                if (r != null) responses.add(r);
            }
            return responses.size() == 0 ? null : responses;
        }
        return dispatchOne(parsed, ex);
    }

    /** 返回 null 表示通知（无需响应）。 */
    private JsonElement dispatchOne(JsonElement parsed, HttpExchange ex) {
        if (!parsed.isJsonObject()) return error(null, -32600, "Invalid Request");
        JsonObject req = parsed.getAsJsonObject();

        JsonElement idEl = req.get("id");
        boolean notification = idEl == null || idEl.isJsonNull();
        JsonElement id = notification ? JsonNull.INSTANCE : idEl;

        String method = req.has("method") && !req.get("method").isJsonNull()
                ? req.get("method").getAsString() : "";
        JsonObject params = req.has("params") && req.get("params").isJsonObject()
                ? req.getAsJsonObject("params") : new JsonObject();

        if ("initialize".equals(method)) {
            String sid = Long.toHexString(ThreadLocalRandom.current().nextLong());
            sessions.put(sid, System.currentTimeMillis());
            ex.getResponseHeaders().set("Mcp-Session-Id", sid);

            JsonObject result = new JsonObject();
            result.addProperty("protocolVersion", PROTOCOL_VERSION);
            JsonObject caps = new JsonObject();
            caps.add("tools", new JsonObject());
            caps.add("resources", new JsonObject());
            caps.add("logging", new JsonObject());
            result.add("capabilities", caps);
            JsonObject info = new JsonObject();
            info.addProperty("name", SERVER_NAME);
            info.addProperty("version", SERVER_VERSION);
            result.add("serverInfo", info);
            return success(id, result);
        }

        if ("notifications/initialized".equals(method) || "notifications/cancelled".equals(method)) {
            return null;
        }

        if ("ping".equals(method)) {
            return notification ? null : success(id, new JsonObject());
        }

        if ("tools/list".equals(method)) {
            JsonObject result = new JsonObject();
            result.add("tools", buildMcpTools());
            return success(id, result);
        }

        if ("tools/call".equals(method)) {
            String name = params.has("name") && !params.get("name").isJsonNull()
                    ? params.get("name").getAsString() : "";
            JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject()
                    ? params.getAsJsonObject("arguments") : new JsonObject();
            return success(id, callTool(name, args));
        }

        if ("resources/list".equals(method)) {
            JsonArray resources = new JsonArray();
            JsonObject r = new JsonObject();
            r.addProperty("uri", "gtnhrts://status");
            r.addProperty("name", "GTNH-RTS 状态");
            r.addProperty("description", "模组与本地服务状态");
            r.addProperty("mimeType", "text/plain");
            resources.add(r);
            JsonObject result = new JsonObject();
            result.add("resources", resources);
            return success(id, result);
        }

        if ("resources/read".equals(method)) {
            JsonObject content = new JsonObject();
            content.addProperty("uri", "gtnhrts://status");
            content.addProperty("mimeType", "text/plain");
            boolean inWorld = backend != null && backend.isInWorld();
            content.addProperty("text", "mod=gtnhrts\nversion=" + (backend != null ? backend.getModVersion() : "?")
                    + "\ninWorld=" + inWorld + "\nmcpEndpoint=/mcp");
            JsonArray contents = new JsonArray();
            contents.add(content);
            JsonObject result = new JsonObject();
            result.add("contents", contents);
            return success(id, result);
        }

        if ("logging/setLevel".equals(method)) {
            return notification ? null : success(id, new JsonObject());
        }

        if (notification) return null;
        return error(id, -32601, "Method not found: " + method);
    }

    /** OpenAI function 定义 → MCP 工具定义。 */
    private JsonArray buildMcpTools() {
        JsonArray tools = new JsonArray();
        JsonArray openai = AiToolSchema.buildOpenAiToolsJson();
        for (JsonElement el : openai) {
            if (!el.isJsonObject()) continue;
            JsonObject fn = el.getAsJsonObject().getAsJsonObject("function");
            if (fn == null) continue;
            JsonObject tool = new JsonObject();
            tool.add("name", fn.get("name"));
            tool.add("description", fn.get("description"));
            JsonElement params = fn.get("parameters");
            tool.add("inputSchema", params != null ? params : new JsonObject());
            tools.add(tool);
        }
        return tools;
    }

    /** 调用工具：Backend.executeTool 已在客户端主线程执行，这里只做结果包装。 */
    private JsonObject callTool(String name, JsonObject args) {
        JsonObject result = new JsonObject();
        JsonArray content = new JsonArray();
        try {
            String raw = backend != null ? backend.executeTool(name, args)
                    : "{\"ok\":false,\"error\":\"Backend unavailable\"}";
            boolean isError = false;
            JsonObject parsedObj = null;
            try {
                JsonElement parsed = PARSER.parse(raw);
                if (parsed.isJsonObject()) {
                    parsedObj = parsed.getAsJsonObject();
                    JsonElement ok = parsedObj.get("ok");
                    isError = ok != null && ok.isJsonPrimitive() && !ok.getAsBoolean();
                }
            } catch (Throwable ignored) {}

            if (parsedObj != null && parsedObj.has("imageBase64")
                    && parsedObj.get("imageBase64").isJsonPrimitive()) {
                JsonObject imgPart = new JsonObject();
                imgPart.addProperty("type", "image");
                imgPart.addProperty("data", parsedObj.get("imageBase64").getAsString());
                imgPart.addProperty("mimeType", parsedObj.has("mimeType")
                        ? parsedObj.get("mimeType").getAsString() : "image/png");
                content.add(imgPart);
                JsonObject meta = new JsonObject();
                for (Map.Entry<String, JsonElement> e : parsedObj.entrySet()) {
                    if (!"imageBase64".equals(e.getKey())) meta.add(e.getKey(), e.getValue());
                }
                JsonObject textPart = new JsonObject();
                textPart.addProperty("type", "text");
                textPart.addProperty("text", meta.toString());
                content.add(textPart);
            } else {
                JsonObject textPart = new JsonObject();
                textPart.addProperty("type", "text");
                textPart.addProperty("text", raw != null ? raw : "{}");
                content.add(textPart);
            }
            result.add("content", content);
            result.addProperty("isError", isError);
        } catch (Throwable t) {
            JsonObject textPart = new JsonObject();
            textPart.addProperty("type", "text");
            textPart.addProperty("text", "Tool call failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            content.add(textPart);
            result.add("content", content);
            result.addProperty("isError", true);
        }
        return result;
    }

    // ---------------- HTTP 辅助 ----------------

    private void applyCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers",
                "Content-Type, Authorization, X-API-Key, Mcp-Session-Id, MCP-Protocol-Version");
        ex.getResponseHeaders().set("Access-Control-Expose-Headers", "Mcp-Session-Id");
    }

    private boolean authorized(HttpExchange ex) {
        if (authToken.isEmpty()) return true;
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String xKey = ex.getRequestHeaders().getFirst("X-API-Key");
        if (auth != null && auth.trim().equals("Bearer " + authToken)) return true;
        return xKey != null && xKey.trim().equals(authToken);
    }

    private byte[] readBody(HttpExchange ex) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = ex.getRequestBody().read(buf)) != -1) {
            total += n;
            if (total > MAX_BODY) throw new IOException("request body too large");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private void replyJson(HttpExchange ex, int status, JsonElement body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
        ex.close();
    }

    private void replyEmpty(HttpExchange ex, int status) throws IOException {
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private JsonObject success(JsonElement id, JsonObject result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id == null ? JsonNull.INSTANCE : id);
        resp.add("result", result);
        return resp;
    }

    private JsonObject error(JsonElement id, int code, String message) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id == null ? JsonNull.INSTANCE : id);
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message);
        resp.add("error", err);
        return resp;
    }

    /** GET /mcp：SSE 长连接，仅发送心跳占位。 */
    private void handleSse(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.sendResponseHeaders(200, 0);
        final OutputStream os = ex.getResponseBody();
        sseStreams.add(os);
        Thread keeper = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    os.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    while (!Thread.currentThread().isInterrupted()) {
                        Thread.sleep(15000);
                        os.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    }
                } catch (Exception e) {
                    // 客户端断开
                }
            }
        }, "gtnhrts-mcp-sse");
        keeper.setDaemon(true);
        keeper.start();
    }
}
