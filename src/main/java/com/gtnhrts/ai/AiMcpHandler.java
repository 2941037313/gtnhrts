package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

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
final class AiMcpHandler implements HttpHandler {
    private static final String LATEST = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of("2025-03-26", "2025-06-18", LATEST);
    private static final String STATUS = "gtnhrts://status";
    private static final int MAX_BODY = 1024 * 1024;
    private final AiLocalApiServer.Backend backend;

    AiMcpHandler(AiLocalApiServer.Backend backend) {
        this.backend = backend;
    }

    /** 无状态的 Streamable HTTP。没有服务端主动推送，GET 不占用游戏与 REST 共用的工作线程。 */
    @Override
    public void handle(HttpExchange ex) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            ex.getResponseHeaders().set("Allow", "POST, OPTIONS");
            replyEmpty(ex, 405);
            return;
        }
        String version = ex.getRequestHeaders().getFirst("MCP-Protocol-Version");
        if (version != null && !VERSIONS.contains(version)) {
            replyJson(ex, 400, error(null, -32600, "Unsupported MCP protocol version"));
            return;
        }
        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !"application/json".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
            replyJson(ex, 415, error(null, -32600, "Expected application/json"));
            return;
        }
        byte[] body;
        try (var input = ex.getRequestBody()) {
            body = input.readNBytes(MAX_BODY + 1);
        }
        if (body.length > MAX_BODY) {
            replyJson(ex, 413, error(null, -32600, "Request too large"));
            return;
        }
        JsonElement parsed;
        try {
            parsed = new JsonParser().parse(new String(body, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            replyJson(ex, 400, error(null, -32700, "Parse error"));
            return;
        }
        JsonElement response;
        if (parsed.isJsonArray()) {
            // 只有 2025-03-26 协议支持批请求。限制数量，避免一批调用长时间占用客户端。
            var batch = parsed.getAsJsonArray();
            if (batch.size() == 0 || batch.size() > 16 || version != null && !"2025-03-26".equals(version)) {
                replyJson(ex, 400, error(null, -32600, "Invalid batch"));
                return;
            }
            var replies = new JsonArray();
            for (var item : batch) {
                var result = dispatchOne(item);
                if (result != null) replies.add(result);
            }
            response = replies.size() == 0 ? null : replies;
        } else {
            response = dispatchOne(parsed);
        }
        if (response == null) replyEmpty(ex, 202);
        else replyJson(ex, 200, response);
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private JsonElement dispatchOne(JsonElement parsed) {
        if (!parsed.isJsonObject()) return error(null, -32600, "Invalid Request");
        JsonObject req = parsed.getAsJsonObject();
        if (!"2.0".equals(string(req, "jsonrpc"))) return error(null, -32600, "Invalid JSON-RPC version");
        JsonElement id = req.get("id");
        if (id != null && (!id.isJsonPrimitive() || id.getAsJsonPrimitive().isBoolean()))
            return error(null, -32600, "Invalid request ID");
        String method = string(req, "method");
        if (method.isEmpty()) {
            if (id != null && (req.has("result") || req.has("error"))) return null;
            return error(id, -32600, "Missing method");
        }
        // 通知可以不带 id，但不能触发有副作用的游戏操作。
        if (id == null) return null;
        if (req.has("params") && !req.get("params").isJsonObject()) return error(id, -32602, "Invalid params");
        JsonObject params = req.has("params") ? req.getAsJsonObject("params") : new JsonObject();

        if ("initialize".equals(method)) {
            String requested = string(params, "protocolVersion");
            JsonObject result = new JsonObject();
            result.addProperty("protocolVersion", VERSIONS.contains(requested) ? requested : LATEST);
            JsonObject caps = new JsonObject();
            caps.add("tools", new JsonObject());
            caps.add("resources", new JsonObject());
            result.add("capabilities", caps);
            JsonObject info = new JsonObject();
            info.addProperty("name", "gtnhrts-mcp");
            info.addProperty("version", backend == null ? "unknown" : backend.getModVersion());
            result.add("serverInfo", info);
            return success(id, result);
        }
        if ("ping".equals(method)) return success(id, new JsonObject());
        if ("tools/list".equals(method)) {
            JsonObject result = new JsonObject();
            result.add("tools", buildMcpTools());
            return success(id, result);
        }
        if ("tools/call".equals(method)) {
            String name = string(params, "name");
            if (name.isBlank() || !ToolNames.ALL.contains(name)) return error(id, -32602, "Unknown tool");
            if (params.has("arguments") && !params.get("arguments").isJsonObject())
                return error(id, -32602, "Invalid tool arguments");
            var args = params.has("arguments") ? params.getAsJsonObject("arguments") : new JsonObject();
            return success(id, callTool(name, args));
        }

        if ("resources/list".equals(method)) {
            JsonArray resources = new JsonArray();
            JsonObject r = new JsonObject();
            r.addProperty("uri", STATUS);
            r.addProperty("name", "GTNH-RTS 状态");
            r.addProperty("description", "模组与本地服务状态");
            r.addProperty("mimeType", "text/plain");
            resources.add(r);
            JsonObject result = new JsonObject();
            result.add("resources", resources);
            return success(id, result);
        }

        if ("resources/read".equals(method)) {
            if (!STATUS.equals(string(params, "uri"))) return error(id, -32002, "Resource not found");
            JsonObject content = new JsonObject();
            content.addProperty("uri", STATUS);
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

        return error(id, -32601, "Method not found: " + method);
    }

    // 工具名称固定，说明随游戏语言切换。
    private static final class ToolNames {
        static final Set<String> ALL = names();
        private static Set<String> names() {
            var names = new java.util.HashSet<String>();
            for (var item : AiToolSchema.buildOpenAiToolsJson())
                names.add(item.getAsJsonObject().getAsJsonObject("function").get("name").getAsString());
            return Set.copyOf(names);
        }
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
            boolean isError = raw == null || raw.isBlank();
            JsonObject parsedObj = null;
            try {
                JsonElement parsed = new JsonParser().parse(raw);
                if (parsed.isJsonObject()) {
                    parsedObj = parsed.getAsJsonObject();
                    JsonElement ok = parsedObj.get("ok");
                    isError = ok != null && ok.isJsonPrimitive() ? !ok.getAsBoolean() : parsedObj.has("error");
                }
            } catch (RuntimeException ignored) {}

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
        } catch (RuntimeException t) {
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

    private void replyJson(HttpExchange ex, int status, JsonElement body) throws IOException {
        AiLocalApiServer.sendJson(ex, status, body.toString());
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
}
