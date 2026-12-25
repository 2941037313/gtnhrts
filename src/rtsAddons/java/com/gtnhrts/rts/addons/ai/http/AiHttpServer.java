package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Default-off loopback-only HTTP lifecycle. This stage exposes health/status/tools and strict security gates;
 * authenticated write routes are safely refused until the business bridge is attached.
 */
public final class AiHttpServer implements AutoCloseable {
    /** Canonical secret key also recognized by P130 AiCoreConfig. */
    public static final String CANONICAL_TOKEN_KEY = "rts.ai.token";
    /** Earlier P132 key retained as a compatibility fallback only when the canonical secret is absent/blank. */
    public static final String TOKEN_KEY = "rts.ai.httpToken";
    public static final int AUTH_FAILURE_LIMIT = 32;
    private static final long AUTH_FAILURE_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(60L);
    public interface Backend {
        Response handle(String method, RouteTable.Match match, byte[] body, String requestId) throws Exception;
        default void onServerStarted() {}
        default void onServerStopped() {}
    }
    public record Response(int status, String json) {
        public Response { if (status < 200 || status > 599 || json == null) throw new IllegalArgumentException("invalid backend response"); }
    }
    private final boolean apiEnabled, httpEnabled; private final int requestedPort;
    private final SecretStore secrets; private final DiagnosticSink diagnostics; private final RateLimiter limiter;
    private final AuthGuard auth; private final Backend backend; private final AtomicLong requestCounter = new AtomicLong(1);
    private final AuthFailureLimiter authFailures = new AuthFailureLimiter(AUTH_FAILURE_LIMIT, AUTH_FAILURE_WINDOW_NANOS);
    private HttpServer server; private ExecutorService executor; private volatile int boundPort = -1;
    public AiHttpServer(boolean apiEnabled, boolean httpEnabled, int port, SecretStore secrets, DiagnosticSink diagnostics) {
        this(apiEnabled, httpEnabled, port, secrets, diagnostics, new RateLimiter(), null);
    }
    public AiHttpServer(boolean apiEnabled, boolean httpEnabled, int port, SecretStore secrets, DiagnosticSink diagnostics,
            RateLimiter limiter, Backend backend) {
        this.apiEnabled = apiEnabled; this.httpEnabled = httpEnabled; this.requestedPort = port;
        this.secrets = Objects.requireNonNull(secrets, "secrets"); this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.limiter = Objects.requireNonNull(limiter, "limiter"); this.backend = backend;
        this.auth = new AuthGuard(this::readToken);
    }
    private String readToken() {
        String canonical = null; try { canonical = secrets.read(CANONICAL_TOKEN_KEY); } catch (IOException | RuntimeException unavailable) { canonical = null; }
        if (canonical != null && !canonical.isBlank()) return canonical;
        try { return secrets.read(TOKEN_KEY); } catch (IOException | RuntimeException unavailable) { return null; }
    }
    public synchronized boolean start() {
        if (server != null) return false;
        if (!apiEnabled || !httpEnabled) { diagnostic("RTS-AI-006", "rts.ai.http.error.disabled"); return false; }
        if (requestedPort != 0 && (requestedPort < 1024 || requestedPort > 65535)) { diagnostic("RTS-AI-009", "rts.ai.http.error.badPort"); return false; }
        if (!AuthGuard.isStrongToken(readToken())) { diagnostic("RTS-AI-007", "rts.ai.http.error.weakToken"); return false; }
        HttpServer candidate = null; ExecutorService pool = null; boolean hookCalled = false;
        try {
            candidate = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), requestedPort), 0);
            pool = Executors.newFixedThreadPool(RateLimiter.MAX_ACTIVE + RateLimiter.MAX_QUEUED + 4, new ThreadFactory() {
                private final AtomicInteger n = new AtomicInteger(1);
                public Thread newThread(Runnable r) { Thread t = new Thread(r, "gtnhrts-ai-http-" + n.getAndIncrement()); t.setDaemon(true); return t; }
            });
            candidate.createContext("/", this::handle); candidate.setExecutor(pool); candidate.start();
            if (backend != null) { hookCalled = true; backend.onServerStarted(); }
            server = candidate; executor = pool; boundPort = candidate.getAddress().getPort(); diagnostic("RTS-AI-002", "rts.ai.http.started");
            return true;
        } catch (IOException | RuntimeException failure) {
            if (candidate != null) { try { candidate.stop(0); } catch (RuntimeException ignored) {} }
            if (pool != null) { try { pool.shutdownNow(); } catch (RuntimeException ignored) {} }
            if (hookCalled && backend != null) { try { backend.onServerStopped(); } catch (RuntimeException ignored) {} }
            boundPort = -1; diagnostic("RTS-AI-006", "rts.ai.http.error.bindFailed"); return false;
        }
    }
    public synchronized boolean stop() {
        if (server == null) return false;
        HttpServer old = server; ExecutorService pool = executor; server = null; executor = null; boundPort = -1;
        try { old.stop(0); } finally {
            try { if (pool != null) pool.shutdownNow(); }
            finally { if (backend != null) { try { backend.onServerStopped(); } catch (RuntimeException ignored) {} } }
        }
        return true;
    }
    public synchronized void close() { stop(); }
    public synchronized boolean running() { return server != null; }
    public synchronized int port() { return boundPort; }
    private void diagnostic(String code, String messageKey) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ai", code, Severity.WARN, "http-lifecycle", "ai-http", Map.of("messageKey", messageKey), null, null)); }
        catch (RuntimeException ignored) {}
    }
    private void handle(HttpExchange exchange) throws IOException {
        String requestId = "http-" + requestCounter.getAndIncrement();
        int status = 500; String code = HttpApiError.BAD_REQUEST; boolean ratePermit = false;
        try {
            String method = exchange.getRequestMethod(); String path = exchange.getRequestURI().getRawPath();
            if (method.equals("OPTIONS")) throw HttpApiError.forbidden();
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null) throw HttpApiError.forbidden();
            if (!validHost(exchange.getRequestHeaders().getFirst("Host"), boundPort)) throw HttpApiError.forbidden();
            if ("GET".equals(method) && "/api/v1/health".equals(path)) { status = 200; respond(exchange, 200, "{\"ok\":true}", requestId); return; }
            if (!auth.authorize(exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestHeaders().getFirst("X-API-Key"))) {
                if (!authFailures.allowAttempt(System.nanoTime())) throw HttpApiError.rate();
                throw HttpApiError.auth();
            }
            RateLimiter.Admission admission = limiter.tryAcquire("ai-http-token", System.nanoTime() / 1_000_000L);
            if (admission == RateLimiter.Admission.RATE_LIMITED || admission == RateLimiter.Admission.OVERLOADED) throw HttpApiError.rate();
            if (admission == RateLimiter.Admission.QUEUED) {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(2_000L);
                boolean promoted = false;
                try {
                    synchronized (limiter) {
                        while (!(promoted = limiter.takePromoted("ai-http-token"))) {
                            long remainingNanos = deadline - System.nanoTime();
                            if (remainingNanos <= 0) { limiter.abandonQueued("ai-http-token"); break; }
                            limiter.awaitPromotion(Math.max(1L, Math.min(25L, remainingNanos / 1_000_000L)));
                        }
                    }
                } catch (InterruptedException interrupted) { limiter.abandonQueued("ai-http-token"); Thread.currentThread().interrupt(); throw HttpApiError.rate(); }
                if (!promoted) throw HttpApiError.rate();
            }
            ratePermit = true;
            RouteTable.Match match = RouteTable.resolve(method, path);
            if (match.route() == RouteTable.Route.LEGACY_TOOL) {
                LegacyToolRoutes.Mapping legacy = LegacyToolRoutes.find(match.parameter()).orElseThrow(() ->
                        new HttpApiError(404, HttpApiError.TOOL_UNKNOWN, "rts.ai.http.error.toolUnknown"));
                if ("GET".equals(method) && !LegacyToolRoutes.getAllowed(legacy)) throw HttpApiError.route(405);
            }
            byte[] body = new byte[0];
            if ("POST".equals(method)) {
                String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                try { BodyReader.requireJsonContentType(contentType); } catch (IllegalArgumentException bad) { throw HttpApiError.forbidden(); }
                try { body = BodyReader.readLimited(exchange.getRequestBody(), BodyReader.SOFT_LIMIT); }
                catch (IOException tooLarge) { throw HttpApiError.tooLarge(); }
                try { BodyReader.parseJson(body); } catch (IllegalArgumentException bad) {
                    if ("json-depth".equals(bad.getMessage()) || "string-too-long".equals(bad.getMessage()) || "array-too-large".equals(bad.getMessage()) || "object-too-large".equals(bad.getMessage())) throw HttpApiError.tooLarge();
                    throw HttpApiError.badRequest();
                }
            }
            Response response;
            if (backend != null) response = backend.handle(method, match, body, requestId);
            else if (match.route() == RouteTable.Route.STATUS) response = new Response(200, "{\"status\":\"ready\",\"http\":true}");
            else if (match.route() == RouteTable.Route.TOOLS) response = new Response(200, "{\"tools\":[]}");
            else throw new HttpApiError(501, HttpApiError.BAD_REQUEST, "rts.ai.http.error.notImplemented");
            status = response.status(); respond(exchange, response.status(), response.json(), requestId);
        } catch (HttpApiError error) {
            status = error.status(); code = error.code(); respond(exchange, error.status(), error.responseJson(requestId), requestId);
        } catch (Throwable unexpected) {
            status = 500; code = HttpApiError.BAD_REQUEST; respond(exchange, 500, "{\"code\":\"RTS-AI-009\",\"messageKey\":\"rts.ai.http.error.internal\",\"requestId\":\"" + requestId + "\"}", requestId);
        } finally { if (ratePermit) limiter.release("ai-http-token"); exchange.close(); }
    }
    /** Host must be an exact loopback spelling with an explicit port equal to this server's bound port. */
    private static boolean validHost(String host, int port) {
        if (host == null || port <= 0) return false;
        String h = host.trim().toLowerCase(Locale.ROOT); String hostPart, portText;
        if (h.startsWith("[")) {
            int close = h.indexOf(']'); if (close < 0 || close + 1 >= h.length() || h.charAt(close + 1) != ':') return false;
            hostPart = h.substring(0, close + 1); portText = h.substring(close + 2);
        } else {
            int colon = h.lastIndexOf(':'); if (colon <= 0 || h.indexOf(':') != colon) return false;
            hostPart = h.substring(0, colon); portText = h.substring(colon + 1);
        }
        if (!Set.of("127.0.0.1", "localhost", "[::1]").contains(hostPart)) return false;
        if (portText.isEmpty() || portText.length() > 5 || !portText.chars().allMatch(Character::isDigit)) return false;
        try { return Integer.parseInt(portText) == port; } catch (NumberFormatException invalid) { return false; }
    }
    private static final class AuthFailureLimiter {
        private final int limit; private final long windowNanos; private long windowStart; private int failures;
        AuthFailureLimiter(int limit, long windowNanos) { this.limit = limit; this.windowNanos = windowNanos; }
        synchronized boolean allowAttempt(long nowNanos) {
            if (nowNanos - windowStart >= windowNanos) { windowStart = nowNanos; failures = 0; }
            if (failures >= limit) return false;
            failures++; return true;
        }
    }
    private static void respond(HttpExchange exchange, int status, String json, String requestId) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Headers out = exchange.getResponseHeaders();
        out.set("Content-Type", "application/json; charset=utf-8"); out.set("Cache-Control", "no-store");
        out.set("X-Request-Id", requestId);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream body = exchange.getResponseBody()) { body.write(bytes); }
    }
}
