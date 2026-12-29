package com.rtsforeman.telemetry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.rtsforeman.RtsForeman;
import com.rtsforeman.Tags;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Read-only local HTTP server for RTS Foreman telemetry.
 *
 * <p>Bound to 127.0.0.1 only. All Minecraft / gtnhrts state is sampled on the client thread
 * by {@link TelemetrySampler}; this server only reads its volatile snapshot.</p>
 */
public final class TelemetryServer {

    private static HttpServer server;
    private static ExecutorService executor;
    private static volatile int boundPort = -1;
    private static volatile byte[] htmlBytes;

    private TelemetryServer() {}

    public static synchronized void start(int port) {
        if (server != null) return;
        try {
            htmlBytes = loadHtml();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            server.createContext("/", TelemetryServer::handle);
            executor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rtsforeman-http");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.start();
            boundPort = server.getAddress()
                .getPort();
            RtsForeman.LOG.info("Telemetry listening on http://127.0.0.1:{}/", boundPort);
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Telemetry HTTP server could not start on 127.0.0.1:" + port + " (" + t + ")");
            server = null;
        }
    }

    public static synchronized void stop() {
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

    public static int getBoundPort() {
        return boundPort;
    }

    private static void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) {
            Headers h = ex.getResponseHeaders();
            addCommonHeaders(h);
            h.set("Access-Control-Allow-Methods", "GET, OPTIONS");
            h.set("Access-Control-Allow-Headers", "*");
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!"GET".equalsIgnoreCase(method)) {
            sendJson(ex, 405, "{\"ok\":false,\"error\":\"GET only\"}");
            return;
        }

        String path = ex.getRequestURI()
            .getPath();
        if ("/".equals(path) || "/telemetry.html".equals(path) || "/index.html".equals(path)) {
            byte[] html = htmlBytes;
            if (html == null) {
                sendText(ex, 500, "text/plain", "telemetry UI is not available");
            } else {
                send(ex, 200, "text/html; charset=utf-8", html);
            }
            return;
        }
        if ("/favicon.ico".equals(path)) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if ("/rtsforeman/v1/health".equals(path)) {
            sendJson(ex, 200, healthJson());
            return;
        }
        if ("/rtsforeman/v1/snapshot".equals(path) || "/rtsforeman/v1/status".equals(path)) {
            String json = TelemetrySampler.latestJson();
            sendJson(ex, 200, json != null ? json : "{\"schema\":1,\"inWorld\":false,\"initializing\":true}");
            return;
        }
        if ("/rtsforeman/v1/map/tiles".equals(path)) {
            Map<String, String> q = query(ex.getRequestURI()
                .getRawQuery());
            sendJson(ex, 200, JourneyMapStore.tilesJson(q.get("layer")).toString());
            return;
        }
        if ("/rtsforeman/v1/map/tile".equals(path)) {
            Map<String, String> q = query(ex.getRequestURI()
                .getRawQuery());
            try {
                int dim = Integer.parseInt(q.getOrDefault("dim", String.valueOf(JourneyMapStore.currentDim())));
                int rx = Integer.parseInt(q.get("rx"));
                int rz = Integer.parseInt(q.get("rz"));
                byte[] png = JourneyMapStore.readTile(dim, q.get("layer"), rx, rz);
                if (png == null) {
                    ex.sendResponseHeaders(404, -1);
                    ex.close();
                } else {
                    send(ex, 200, "image/png", png);
                }
            } catch (RuntimeException bad) {
                ex.sendResponseHeaders(400, -1);
                ex.close();
            }
            return;
        }
        sendJson(ex, 404, "{\"ok\":false,\"error\":\"not found\"}");
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            try {
                String k = i < 0 ? kv : kv.substring(0, i);
                String v = i < 0 ? "" : kv.substring(i + 1);
                out.put(
                    URLDecoder.decode(k, "UTF-8"),
                    URLDecoder.decode(v, "UTF-8"));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static String healthJson() {
        return "{\"ok\":true,\"mod\":\"rtsforeman\",\"version\":\"" + Tags.VERSION + "\",\"port\":" + boundPort + "}";
    }

    private static void sendJson(HttpExchange ex, int code, String json) throws IOException {
        send(ex, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendText(HttpExchange ex, int code, String contentType, String text) throws IOException {
        send(ex, code, contentType + "; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int code, String contentType, byte[] body) throws IOException {
        Headers h = ex.getResponseHeaders();
        addCommonHeaders(h);
        h.set("Content-Type", contentType);
        ex.sendResponseHeaders(code, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        } finally {
            ex.close();
        }
    }

    private static void addCommonHeaders(Headers h) {
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Cache-Control", "no-store, no-cache, must-revalidate");
        h.set("Pragma", "no-cache");
        h.set("Connection", "close");
    }

    private static byte[] loadHtml() throws IOException {
        try (InputStream in = TelemetryServer.class.getResourceAsStream("/assets/rtsforeman/telemetry.html")) {
            if (in == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
