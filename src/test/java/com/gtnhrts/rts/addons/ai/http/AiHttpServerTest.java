package com.gtnhrts.rts.addons.ai.http;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
final class AiHttpServerTest {
    private static final String TOKEN = "AiHttpTest-Token-4f8C9e2A7b6D5c1E";
    private static final String NEW_TOKEN = "RotatedHttp-Token-9z8Y7x6W5v4U3t2S";
    private static final class Secrets implements SecretStore {
        String token = TOKEN; boolean fail;
        public boolean isConfigured(String key) { return token != null && !token.isEmpty(); }
        public String read(String key) throws java.io.IOException { if (fail) throw new java.io.IOException("secret backend failure"); return "rts.ai.httpToken".equals(key) ? token : null; }
        public void write(String key, String value) { token = value; }
        public void delete(String key) { token = null; }
    }
    private static HttpClient client() { return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build(); }
    private static HttpResponse<String> call(HttpClient c, int port, String method, String path, Map<String,String> headers, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(3));
        headers.forEach(b::header);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return c.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
    @Test void defaultOffAndWeakOrMissingTokenNeverBind() throws Exception {
        List<DiagnosticEvent> events = new ArrayList<>(); Secrets secrets = new Secrets(); HttpAudit audit = new HttpAudit();
        AiHttpServer off = new AiHttpServer(false, false, 0, secrets, events::add, new RateLimiter(), null);
        assertFalse(off.start()); assertFalse(off.running()); assertEquals(-1, off.port()); assertFalse(off.stop()); off.close();
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-006")));
        for (String weak : new String[]{null, "", "short", "aaaaaaaaaaaaaaaaaaaaaaaa"}) {
            secrets.token = weak; events.clear(); AiHttpServer server = new AiHttpServer(true, true, 0, secrets, events::add);
            assertFalse(server.start(), String.valueOf(weak)); assertFalse(server.running()); assertEquals(-1, server.port());
            assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-007"))); assertFalse(events.stream().anyMatch(e -> e.fields().toString().contains("aaaa")));
        }
        secrets.token = TOKEN; AiHttpServer apiOnly = new AiHttpServer(true, false, 0, secrets, events::add);
        assertFalse(apiOnly.start()); assertEquals(-1, apiOnly.port());
        secrets.fail = true; AiHttpServer failedSecret = new AiHttpServer(true, true, 0, secrets, events::add);
        assertFalse(failedSecret.start()); assertFalse(failedSecret.running());
    }
    @Test void loopbackHealthAndAuthenticationRotationAndNoCors() throws Exception {
        Secrets secrets = new Secrets(); List<DiagnosticEvent> events = new ArrayList<>();
        AiHttpServer server = new AiHttpServer(true, true, 0, secrets, events::add); HttpClient c = client();
        try {
            assertTrue(server.start()); assertTrue(server.running()); assertTrue(server.port() > 0); assertFalse(server.start(), "second start idempotent refusal");
            HttpResponse<String> health = call(c, server.port(), "GET", "/api/v1/health", Map.of("Origin", "http://same-origin-is-still-rejected"), null);
            // Origin is checked before health: anonymous health with Origin is refused without CORS headers.
            assertEquals(403, health.statusCode()); assertTrue(health.headers().firstValue("Access-Control-Allow-Origin").isEmpty()); assertFalse(health.headers().map().keySet().stream().anyMatch(k -> k.toLowerCase(Locale.ROOT).startsWith("access-control-allow")));
            HttpResponse<String> healthy = call(c, server.port(), "GET", "/api/v1/health", Map.of(), null);
            assertEquals(200, healthy.statusCode()); assertEquals("{\"ok\":true}", healthy.body()); assertFalse(healthy.headers().firstValue("Set-Cookie").isPresent());
            for (Map<String,String> auth : List.of(Map.<String,String>of(), Map.of("Authorization", "Bearer wrong"), Map.of("X-API-Key", TOKEN + "x"))) {
                HttpResponse<String> denied = call(c, server.port(), "GET", "/api/v1/status", auth, null);
                assertEquals(401, denied.statusCode()); assertTrue(denied.body().contains("\"code\":\"RTS-AI-007\"")); assertFalse(denied.body().contains(TOKEN)); assertFalse(denied.body().contains("wrong"));
            }
            HttpResponse<String> bearer = call(c, server.port(), "GET", "/api/v1/status", Map.of("Authorization", "Bearer " + TOKEN), null);
            assertEquals(200, bearer.statusCode()); assertTrue(bearer.body().contains("ready")); assertTrue(bearer.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(200, call(c, server.port(), "GET", "/api/v1/tools", Map.of("X-API-Key", TOKEN), null).statusCode());
            secrets.token = NEW_TOKEN;
            assertEquals(401, call(c, server.port(), "GET", "/api/v1/status", Map.of("Authorization", "Bearer " + TOKEN), null).statusCode());
            assertEquals(200, call(c, server.port(), "GET", "/api/v1/status", Map.of("Authorization", "Bearer " + NEW_TOKEN), null).statusCode());
            assertEquals(403, call(c, server.port(), "GET", "/api/v1/status", Map.of("Authorization", "Bearer " + NEW_TOKEN, "Origin", "https://evil.invalid"), null).statusCode());
        } finally { server.close(); assertFalse(server.running()); assertEquals(-1, server.port()); server.close(); }
        assertThrows(java.io.IOException.class, () -> call(c, 1, "GET", "/api/v1/health", Map.of(), null));
        assertFalse(events.stream().anyMatch(e -> e.fields().toString().contains(TOKEN) || e.fields().toString().contains(NEW_TOKEN)));
    }
    @Test void writeMethodTraversalBodyContentTypeAndRateLimitsStayBound() throws Exception {
        Secrets secrets = new Secrets(); List<DiagnosticEvent> events = new ArrayList<>();
        AiHttpServer server = new AiHttpServer(true, true, 0, secrets, events::add); HttpClient c = client();
        try {
            assertTrue(server.start()); int p = server.port(); Map<String,String> auth = Map.of("Authorization", "Bearer " + TOKEN);
            assertEquals(403, call(c, p, "OPTIONS", "/api/v1/tools", auth, null).statusCode(), "preflight never succeeds");
            Map<String,String> json = Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json");
            assertEquals(405, call(c, p, "GET", "/api/v1/tools/call", auth, null).statusCode());
            assertEquals(405, call(c, p, "GET", "/tool/start_craft", auth, null).statusCode());
            assertEquals(404, call(c, p, "GET", "/api/v1/nope", auth, null).statusCode());
            assertEquals(400, call(c, p, "GET", "/api/v1/../status", auth, null).statusCode());
            assertEquals(405, call(c, p, "POST", "/api/v1/status", json, "{}").statusCode());
            assertEquals(403, call(c, p, "POST", "/api/v1/chat", auth, "{\"message\":\"hi\"}").statusCode(), "non-JSON content type forbidden");
            HttpResponse<String> tooLarge = call(c, p, "POST", "/api/v1/chat", json, "{\"message\":\"" + "x".repeat(70_000) + "\"}");
            assertTrue(tooLarge.statusCode() == 413 || tooLarge.statusCode() == 403, "oversize rejected, got " + tooLarge.statusCode());
            HttpResponse<String> validButUnwired = call(c, p, "POST", "/api/v1/chat", json, "{\"message\":\"hello\"}");
            assertEquals(501, validButUnwired.statusCode()); assertTrue(validButUnwired.body().contains("\"code\":\"RTS-AI-009\""));
            assertTrue(validButUnwired.body().contains("\"requestId\":\"http-"), "error only includes code/messageKey/requestId");
        } finally { server.close(); }
        AiHttpServer fresh = new AiHttpServer(true, true, 0, secrets, events::add);
        try {
            assertTrue(fresh.start()); int p = fresh.port(); Map<String,String> auth = Map.of("Authorization", "Bearer " + TOKEN);
            for (int i = 0; i < 8; i++) assertEquals(200, call(c, p, "GET", "/api/v1/status", auth, null).statusCode(), "burst " + i);
            HttpResponse<String> limited = call(c, p, "GET", "/api/v1/status", auth, null);
            assertEquals(429, limited.statusCode()); assertTrue(limited.body().contains("\"code\":\"RTS-AI-010\""));
            assertEquals(200, call(c, p, "GET", "/api/v1/health", Map.of(), null).statusCode(), "health remains available");
        } finally { fresh.close(); }
    }
    @Test void queuedRequestWaitsForConcurrencySlotThenSucceeds() throws Exception {
        Secrets secrets = new Secrets(); CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1); List<String> lifecycle = Collections.synchronizedList(new ArrayList<>());
        AiHttpServer.Backend blocking = new AiHttpServer.Backend() {
            public AiHttpServer.Response handle(String method, RouteTable.Match match, byte[] body, String requestId) throws Exception {
                entered.countDown(); release.await(3, TimeUnit.SECONDS); return new AiHttpServer.Response(200, "{\"ok\":true}");
            }
            public void onServerStarted() { lifecycle.add("started"); }
            public void onServerStopped() { lifecycle.add("stopped"); }
        };
        AiHttpServer server = new AiHttpServer(true, true, 0, secrets, e -> {}, new RateLimiter(), blocking); HttpClient c = client();
        try {
            assertTrue(server.start()); int p = server.port(); Map<String,String> json = Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json");
            CompletableFuture<HttpResponse<String>> first = c.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + p + "/api/v1/tools/call")).timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + TOKEN).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            CompletableFuture<HttpResponse<String>> second = c.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + p + "/api/v1/tools/call")).timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + TOKEN).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(entered.await(2, TimeUnit.SECONDS), "two concurrency slots active");
            CompletableFuture<HttpResponse<String>> queued = c.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + p + "/api/v1/tools/call")).timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + TOKEN).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            Thread.sleep(180); assertFalse(queued.isDone(), "third request waits instead of receiving 429"); assertFalse(server.start(), "server is already running and refuses duplicate start");
            release.countDown();
            assertEquals(200, first.get(3, TimeUnit.SECONDS).statusCode()); assertEquals(200, second.get(3, TimeUnit.SECONDS).statusCode()); assertEquals(200, queued.get(3, TimeUnit.SECONDS).statusCode());
            server.close(); assertEquals(List.of("started", "stopped"), lifecycle);
        } finally { release.countDown(); server.close(); }
    }
}
