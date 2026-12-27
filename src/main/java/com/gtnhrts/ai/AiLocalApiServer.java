package com.gtnhrts.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 仅限本地回环（{@code 127.0.0.1}）的 HTTP + JSON AI 控制与工具 API 服务端。
 *
 * <p>允许外部 AI 智能体（OpenClaw、Claude/MCP 桥接、Python/Node 脚本、本地 Web UI）
 * 发现 GTNH-RTS 工具（{@code GET /api/v1/tools}）、查询实时状态（{@code GET /api/v1/status}）、
 * 调用模组合法工具（{@code POST /api/v1/tools/call} 或 {@code POST /api/v1/tool/<name>}），
 * 或发送自然语言指令（{@code POST /api/v1/chat}）。</p>
 *
 * <p>安全性：严格仅绑定回环地址 {@code 127.0.0.1}，并支持可选的 Bearer/X-API-Key 鉴权。</p>
 */
public final class AiLocalApiServer {

    public interface Backend {
        boolean isInWorld();
        String getModVersion();
        String executeTool(String toolName, JsonObject arguments);
        JsonObject handleChat(String message);
    }

    private final Backend backend;
    private volatile HttpServer server;
    private ExecutorService executor;
    private volatile int boundPort = -1;
    private volatile String authToken = "";

    public AiLocalApiServer(Backend backend) {
        this.backend = backend;
    }

    public synchronized boolean start(int port, String token) throws IOException {
        stop();
        this.authToken = token != null ? token.trim() : "";
        HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        hs.createContext("/api/v1/health", this::handleHealth);
        hs.createContext("/api/v1/tools/call", this::handleToolCallBody);
        hs.createContext("/api/v1/tools", this::handleListTools);
        hs.createContext("/api/v1/tool/", this::handleToolByPath);
        hs.createContext("/api/v1/status", this::handleStatus);
        hs.createContext("/api/v1/chat", this::handleChat);

        // 外部客户端和原有接口共享同一开关、端口、鉴权及游戏线程调度。
        var mcp = new AiMcpHandler(backend);
        hs.createContext("/mcp", ex -> {
            if (!"/mcp".equals(ex.getRequestURI().getRawPath())) {
                sendError(ex, 404, "Not found");
                return;
            }
            if (handleCorsPreflight(ex) || !checkAuth(ex)) return;
            mcp.handle(ex);
        });

        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "gtnhrts-ai-http");
            t.setDaemon(true);
            return t;
        });
        hs.setExecutor(pool);
        hs.start();

        this.server = hs;
        this.executor = pool;
        this.boundPort = hs.getAddress().getPort();
        return true;
    }

    public synchronized void stop() {
        if (server != null) {
            try {
                server.stop(0);
            } catch (Throwable ignored) {}
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        boundPort = -1;
    }

    public boolean isRunning() {
        return server != null && boundPort > 0;
    }

    public int getBoundPort() {
        return boundPort;
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("mod", "gtnhrts");
        out.addProperty("version", backend != null ? backend.getModVersion() : "unknown");
        out.addProperty("inWorld", backend != null && backend.isInWorld());
        out.addProperty("port", boundPort);
        out.addProperty("authRequired", !authToken.isEmpty());
        out.addProperty("mcpEndpoint", "/mcp");
        sendJson(ex, 200, out.toString());
    }

    private void handleListTools(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!checkAuth(ex)) return;
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("tools", AiToolSchema.buildOpenAiToolsJson());
        sendJson(ex, 200, out.toString());
    }

    private void handleStatus(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!checkAuth(ex)) return;
        String res = backend != null
                ? backend.executeTool("get_status", new JsonObject())
                : "{\"ok\":false,\"error\":\"Backend unavailable\"}";
        sendJson(ex, 200, res);
    }

    private void handleToolCallBody(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!checkAuth(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method Not Allowed (use POST)");
            return;
        }
        JsonObject body = parseBodyObject(ex);
        if (body == null || !body.has("name") || body.get("name").isJsonNull()) {
            sendError(ex, 400, "Missing 'name' field in JSON body");
            return;
        }
        String toolName = body.get("name").getAsString().trim();
        JsonObject args = body.has("arguments") && body.get("arguments").isJsonObject()
                ? body.getAsJsonObject("arguments") : new JsonObject();
        String res = backend != null
                ? backend.executeTool(toolName, args)
                : "{\"ok\":false,\"error\":\"Backend unavailable\"}";
        sendJson(ex, 200, res);
    }

    private void handleToolByPath(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!checkAuth(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod()) && !"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method Not Allowed");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String prefix = "/api/v1/tool/";
        String toolName = path.startsWith(prefix) ? path.substring(prefix.length()).trim() : "";
        if (toolName.endsWith("/")) toolName = toolName.substring(0, toolName.length() - 1);
        if (toolName.isEmpty()) {
            sendError(ex, 400, "Missing tool name in URL path");
            return;
        }
        JsonObject args = "POST".equalsIgnoreCase(ex.getRequestMethod()) ? parseBodyObject(ex) : new JsonObject();
        if (args == null) args = new JsonObject();
        String res = backend != null
                ? backend.executeTool(toolName, args)
                : "{\"ok\":false,\"error\":\"Backend unavailable\"}";
        sendJson(ex, 200, res);
    }

    private void handleChat(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!checkAuth(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method Not Allowed (use POST)");
            return;
        }
        JsonObject body = parseBodyObject(ex);
        String msg = "";
        if (body != null) {
            if (body.has("message") && !body.get("message").isJsonNull()) {
                msg = body.get("message").getAsString().trim();
            } else if (body.has("prompt") && !body.get("prompt").isJsonNull()) {
                msg = body.get("prompt").getAsString().trim();
            }
        }
        if (msg.isEmpty()) {
            sendError(ex, 400, "Missing 'message' or 'prompt' field in JSON body");
            return;
        }
        JsonObject out = backend != null ? backend.handleChat(msg) : errorObj("Backend unavailable");
        sendJson(ex, 200, out.toString());
    }

    private boolean checkAuth(HttpExchange ex) throws IOException {
        if (authToken == null || authToken.isEmpty()) return true;
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String xKey = ex.getRequestHeaders().getFirst("X-API-Key");
        if (auth != null && auth.trim().equals("Bearer " + authToken)) return true;
        if (xKey != null && xKey.trim().equals(authToken)) return true;
        sendError(ex, 401, "Unauthorized: provide Authorization: Bearer <token> or X-API-Key header");
        return false;
    }

    private static boolean handleCorsPreflight(HttpExchange ex) throws IOException {
        var headers = ex.getRequestHeaders();
        String host = headers.getFirst("Host");
        if (host == null || !host.matches("(?i)(?:127\\.0\\.0\\.1|localhost)(?::[0-9]{1,5})?")) {
            sendError(ex, 403, "Local host required");
            return true;
        }
        var origins = headers.get("Origin");
        if (origins != null) {
            // 原生本机客户端通常没有 Origin。只有回环来源的浏览器界面可以跨端口访问。
            if (origins.size() != 1 || !origins.get(0).matches("(?i)https?://(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]{1,5})?")) {
                sendError(ex, 403, "Local origin required");
                return true;
            }
            ex.getResponseHeaders().set("Vary", "Origin");
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", origins.get(0));
        }
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-API-Key, MCP-Protocol-Version");
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private static JsonObject parseBodyObject(HttpExchange ex) {
        try (InputStream is = ex.getRequestBody(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > 1024 * 1024) break;
                out.write(buf, 0, n);
            }
            String raw = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) return new JsonObject();
            JsonElement el = new JsonParser().parse(raw);
            return el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void sendError(HttpExchange ex, int status, String msg) throws IOException {
        sendJson(ex, status, errorObj(msg).toString());
    }

    private static JsonObject errorObj(String msg) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", msg != null ? msg : "error");
        return o;
    }

    static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = (json != null ? json : "{}").getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
        ex.close();
    }
}
