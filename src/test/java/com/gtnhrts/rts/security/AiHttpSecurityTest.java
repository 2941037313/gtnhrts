package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.ai.http.AiHttpServer;
import com.gtnhrts.rts.addons.ai.http.RateLimiter;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * P150 adversarial checks for the new P132 HTTP surface only (embedded loopback server with
 * fake secrets/backend; no real network target, no real token, no game process). Findings that
 * require code changes are kept in docs/r2/security/findings.md rather than as red tests.
 */
final class AiHttpSecurityTest {

    private static final String TOKEN = "AuditHttp-Token-8Kx2Mv7Qp4Rz9Tb6";
    private static final String WRONG = "AuditHttp-Wrong-3Nw5Hj1Ls7Yc2Vd8";

    private static final class Secrets implements SecretStore {
        String token = TOKEN;
        boolean fail;
        @Override public boolean isConfigured(String key) { return token != null && !token.isEmpty(); }
        @Override public String read(String key) throws java.io.IOException {
            if (fail) throw new java.io.IOException("secret backend unavailable");
            return "rts.ai.httpToken".equals(key) ? token : null;
        }
        @Override public void write(String key, String value) { token = value; }
        @Override public void delete(String key) { token = null; }
    }

    private static final class CountingBackend implements AiHttpServer.Backend {
        int calls;
        String lastBody;
        @Override public AiHttpServer.Response handle(String method, com.gtnhrts.rts.addons.ai.http.RouteTable.Match match,
                byte[] body, String requestId) {
            calls++;
            lastBody = new String(body, StandardCharsets.UTF_8);
            return new AiHttpServer.Response(200, "{\"ok\":true}");
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static HttpResponse<String> send(HttpClient client, int port, String method, String path,
            Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(4));
        headers.forEach(builder::header);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> call(HttpClient client, int port, String method, String path, String token)
            throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        if ("POST".equals(method)) headers.put("Content-Type", "application/json");
        return send(client, port, method, path, headers, "POST".equals(method) ? "{}" : null);
    }

    private record Raw(int status, Map<String, String> headers, String body) {
        boolean hasCorsHeader() {
            return headers.keySet().stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("access-control-"));
        }
    }

    private static Raw raw(int port, String request) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[2048];
            int n;
            while ((n = in.read(buffer)) >= 0) bytes.write(buffer, 0, n);
            String text = bytes.toString(StandardCharsets.UTF_8);
            int split = text.indexOf("\r\n\r\n");
            String head = split < 0 ? text : text.substring(0, split);
            String body = split < 0 ? "" : text.substring(split + 4);
            String[] lines = head.split("\r\n");
            String[] status = lines[0].split(" ");
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) headers.put(lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim());
            }
            return new Raw(Integer.parseInt(status[1]), headers, body);
        }
    }

    private static Raw rawGet(int port, String path, String host, String extraHeaders) throws Exception {
        return raw(port, "GET " + path + " HTTP/1.1\r\nHost: " + host
                + "\r\nConnection: close\r\n" + (extraHeaders == null ? "" : extraHeaders) + "\r\n");
    }

    private static long aiThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().startsWith("gtnhrts-ai-http-")).count();
    }

    @Test
    void defaultOffWeakOrUnavailableTokenNeverBindAndCreateNoAiThread() {
        List<DiagnosticEvent> events = new ArrayList<>();
        long threadsBefore = aiThreads();
        AiHttpServer off = new AiHttpServer(false, false, 0, new Secrets(), events::add);
        assertFalse(off.start());
        assertFalse(off.running());
        assertEquals(-1, off.port());
        assertFalse(off.stop());
        off.close();
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-006")));

        for (String weak : new String[] {null, "", "short", "aaaaaaaaaaaaaaaaaaaaaaaa", "Ab1!" + "a".repeat(40)}) {
            Secrets secrets = new Secrets();
            secrets.token = weak;
            List<DiagnosticEvent> diag = new ArrayList<>();
            AiHttpServer server = new AiHttpServer(true, true, 0, secrets, diag::add);
            assertFalse(server.start(), "weak token must not bind: " + String.valueOf(weak));
            assertFalse(server.running());
            assertEquals(-1, server.port());
            assertFalse(server.stop());
            assertTrue(diag.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-007")));
            assertFalse(diag.toString().contains("aaaa"));
        }
        Secrets failedSecret = new Secrets();
        failedSecret.fail = true;
        AiHttpServer unavailable = new AiHttpServer(true, true, 0, failedSecret, events::add);
        assertFalse(unavailable.start());
        assertFalse(unavailable.running());
        assertEquals(-1, unavailable.port());
        AiHttpServer apiOnly = new AiHttpServer(true, false, 0, new Secrets(), events::add);
        assertFalse(apiOnly.start());
        assertEquals(threadsBefore, aiThreads(), "failed/default-off starts must not create AI HTTP workers");
    }

    @Test
    void onlyStrongBearerOrXApiKeyGetsPast401AndAllFailuresAreUniformAndUncached() throws Exception {
        Secrets secrets = new Secrets();
        AiHttpServer server = new AiHttpServer(true, true, 0, secrets, e -> {});
        assertTrue(server.start());
        try (server) {
            HttpClient c = client();
            int port = server.port();
            for (String path : List.of("/api/v1/status", "/api/v1/tools", "/api/v1/requests/missing")) {
                HttpResponse<String> none = send(c, port, "GET", path, Map.of(), null);
                assertEquals(401, none.statusCode(), path);
                assertTrue(none.body().contains("RTS-AI-007"), none.body());
                assertFalse(none.body().contains(TOKEN));
                assertTrue(none.headers().firstValue("X-Request-Id").orElse("").startsWith("http-"));
            }
            for (String wrong : List.of(WRONG, TOKEN.toLowerCase(Locale.ROOT), TOKEN.substring(1),
                    TOKEN + "x", TOKEN.substring(0, 10) + " " + TOKEN.substring(10))) {
                HttpResponse<String> rejected = send(c, port, "GET", "/api/v1/status",
                        Map.of("Authorization", "Bearer " + wrong), null);
                assertEquals(401, rejected.statusCode());
                assertTrue(rejected.body().contains("RTS-AI-007"));
                assertFalse(rejected.body().contains(wrong));
            }
            assertEquals(401, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "bearer " + TOKEN), null).statusCode());
            assertEquals(401, send(c, port, "GET", "/api/v1/status",
                    Map.of("X-API-Key", WRONG), null).statusCode());
            assertEquals(401, send(c, port, "GET", "/api/v1/status?token=" + TOKEN,
                    Map.of("X-API-Key", WRONG), null).statusCode());
            // A malformed Bearer credential is not rescued by a second valid credential header.
            assertEquals(401, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + WRONG, "X-API-Key", TOKEN), null).statusCode());
            HttpResponse<String> bearer = send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + TOKEN), null);
            assertEquals(200, bearer.statusCode());
            assertFalse(bearer.body().contains(TOKEN));
            HttpResponse<String> key = send(c, port, "GET", "/api/v1/status",
                    Map.of("X-API-Key", TOKEN), null);
            assertEquals(200, key.statusCode());
            assertEquals("application/json; charset=utf-8", key.headers().firstValue("Content-Type").orElse(""));
            assertEquals("no-store", key.headers().firstValue("Cache-Control").orElse(""));

            // Rotation is read per request and invalidates the old token immediately.
            secrets.token = "RotatedAudit-Token-5Pm8Qw2Er7Ty4Ui9";
            assertEquals(401, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + TOKEN), null).statusCode());
            assertEquals(200, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + secrets.token), null).statusCode());
        }
    }

    @Test
    void browserOriginOptionsAndSpoofedHostAreRejectedBeforeBackendAndNoCorsIsEmitted() throws Exception {
        Secrets secrets = new Secrets();
        CountingBackend backend = new CountingBackend();
        AiHttpServer server = new AiHttpServer(true, true, 0, secrets, e -> {}, new RateLimiter(), backend);
        assertTrue(server.start());
        try (server) {
            int port = server.port();
            HttpClient c = client();
            assertEquals(403, send(c, port, "GET", "/api/v1/health",
                    Map.of("Origin", "http://127.0.0.1:" + port), null).statusCode());
            assertEquals(403, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + TOKEN, "Origin", "null"), null).statusCode());
            assertEquals(403, send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Origin", "http://localhost:" + port,
                            "Content-Type", "application/json"), "{}").statusCode());
            assertEquals(403, send(c, port, "OPTIONS", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + TOKEN, "Origin", "http://127.0.0.1:" + port), null).statusCode());
            assertEquals(403, send(c, port, "OPTIONS", "/api/v1/status",
                    Map.of("Origin", "http://127.0.0.1:" + port), null).statusCode());
            assertEquals(0, backend.calls, "rejected browser/options requests never reach the business backend");

            Raw good = rawGet(port, "/api/v1/health", "127.0.0.1:" + port, null);
            assertEquals(200, good.status());
            assertEquals("{\"ok\":true}", good.body());
            assertFalse(good.hasCorsHeader());
            assertEquals(200, rawGet(port, "/api/v1/health", "localhost:" + port, null).status());
            assertEquals(200, rawGet(port, "/api/v1/health", "[::1]:" + port, null).status());
            for (String badHost : List.of("evil.example", "127.0.0.1.evil.example:" + port,
                    "localhost.evil.example:" + port, "0.0.0.0:" + port)) {
                Raw bad = rawGet(port, "/api/v1/health", badHost, null);
                assertEquals(403, bad.status(), badHost);
                assertFalse(bad.hasCorsHeader(), badHost);
                assertFalse(bad.body().contains("evil"), badHost);
            }
            Raw crossOriginAuth = rawGet(port, "/api/v1/status", "127.0.0.1:" + port,
                    "Origin: http://evil.example\r\nAuthorization: Bearer " + TOKEN + "\r\n");
            assertEquals(403, crossOriginAuth.status());
            assertFalse(crossOriginAuth.hasCorsHeader());
            assertEquals(0, backend.calls);
        }
    }

    @Test
    void getWriteRoutesAndLegacyWritesAre405WithoutBackendAndReadOnlyGetReachesBackend() throws Exception {
        CountingBackend backend = new CountingBackend();
        AiHttpServer server = new AiHttpServer(true, true, 0, new Secrets(), e -> {}, new RateLimiter(), backend);
        assertTrue(server.start());
        try (server) {
            HttpClient c = client();
            int port = server.port();
            for (String writeRoute : List.of("/api/v1/tools/call", "/api/v1/chat", "/api/v1/approvals/ap-abc",
                    "/api/v1/cancel")) {
                HttpResponse<String> response = call(c, port, "GET", writeRoute, TOKEN);
                assertEquals(405, response.statusCode(), writeRoute);
                assertTrue(response.body().contains("RTS-AI-012"), writeRoute + " " + response.body());
            }
            for (String legacyWrite : List.of("/tool/stop_all", "/tool/crops_control", "/tool/resume_interrupted_job")) {
                HttpResponse<String> response = call(c, port, "GET", legacyWrite, TOKEN);
                assertEquals(405, response.statusCode(), legacyWrite);
            }
            assertEquals(0, backend.calls, "GET must not reach backend for write/control tools");
            HttpResponse<String> read = call(c, port, "GET", "/tool/get_status", TOKEN);
            assertEquals(200, read.statusCode());
            assertEquals(1, backend.calls, "READ_ONLY legacy GET is the sole allowed legacy GET path");
        }
    }

    @Test
    void postRequiresJsonAndBoundsBodyDepthStringBeforeBackend() throws Exception {
        CountingBackend backend = new CountingBackend();
        AiHttpServer server = new AiHttpServer(true, true, 0, new Secrets(), e -> {}, new RateLimiter(), backend);
        assertTrue(server.start());
        try (server) {
            HttpClient c = client();
            int port = server.port();
            Map<String, String> auth = Map.of("Authorization", "Bearer " + TOKEN);
            assertEquals(403, send(c, port, "POST", "/api/v1/tools/call", auth, "{}").statusCode());
            Map<String, String> plain = Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "text/plain");
            assertEquals(403, send(c, port, "POST", "/api/v1/tools/call", plain, "{}").statusCode());
            assertEquals(400, send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json"), "{bad")
                    .statusCode());
            String deep = "[".repeat(10) + "0" + "]".repeat(10);
            assertEquals(413, send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json"), deep).statusCode());
            String hugeString = "{\"x\":\"" + "a".repeat(8193) + "\"}";
            assertEquals(413, send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json"), hugeString)
                    .statusCode());
            String tooBig = "{\"x\":\"" + "a".repeat(65536) + "\"}";
            assertEquals(413, send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json"), tooBig)
                    .statusCode());
            assertEquals(0, backend.calls, "all malformed/oversized bodies fail before business dispatch");
            HttpResponse<String> accepted = send(c, port, "POST", "/api/v1/tools/call",
                    Map.of("Authorization", "Bearer " + TOKEN, "Content-Type", "application/json; charset=utf-8"),
                    "{\"ok\":true}");
            assertEquals(200, accepted.statusCode());
            assertEquals(1, backend.calls);
        }
    }

    @Test
    void rateLimitProtectsAuthenticatedBucketWhileHealthIsFreeAndHealthIsMinimal() throws Exception {
        RateLimiter limiter = new RateLimiter();
        for (int i = 0; i < 8; i++) {
            assertNotNull(limiter.tryAcquire("ai-http-token", Long.MAX_VALUE));
        }
        assertEquals(0.0D, limiter.tokens("ai-http-token"));
        AiHttpServer server = new AiHttpServer(true, true, 0, new Secrets(), e -> {}, limiter, null);
        assertTrue(server.start());
        try (server) {
            HttpClient c = client();
            int port = server.port();
            HttpResponse<String> health = send(c, port, "GET", "/api/v1/health", Map.of(), null);
            assertEquals(200, health.statusCode());
            assertEquals("{\"ok\":true}", health.body());
            assertTrue(health.headers().map().keySet().stream()
                    .noneMatch(k -> k.toLowerCase(Locale.ROOT).startsWith("access-control-")));
            assertEquals(429, call(c, port, "GET", "/api/v1/status", TOKEN).statusCode());
            assertEquals(200, send(c, port, "GET", "/api/v1/health", Map.of(), null).statusCode());
            // Failed auth is rejected before the limiter; documented as a residual finding (not a bypass of 401).
            assertEquals(401, send(c, port, "GET", "/api/v1/status",
                    Map.of("Authorization", "Bearer " + WRONG), null).statusCode());
        }
    }
}
