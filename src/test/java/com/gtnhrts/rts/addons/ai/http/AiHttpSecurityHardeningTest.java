package com.gtnhrts.rts.addons.ai.http;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Regression coverage for P150 findings F-05..F-08 and canonical token key alignment. */
final class AiHttpSecurityHardeningTest {
    private static final String STRONG_A = "gH7kL9mN2pQ4rS6tV8wX3yZ5aB7cD9eF";
    private static final String STRONG_B = "mK4pR8sT2vW6xY9zA3cE7gJ5nQ1uB8dF";
    private static final String STRONG_C = "qV9nX4cM7bK2sF6tH8wR3pZ5yL1uD0gJ";
    private static final class MapSecrets implements SecretStore {
        final Map<String, String> values = new HashMap<>();
        public boolean isConfigured(String key) { String v = values.get(key); return v != null && !v.isBlank(); }
        public String read(String key) { return values.get(key); }
        public void write(String key, String value) { values.put(key, value); }
        public void delete(String key) { values.remove(key); }
    }
    private static HttpClient client() { return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(); }
    private static HttpResponse<String> get(HttpClient c, int port, String path, Map<String,String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(3)).GET();
        headers.forEach(b::header); return c.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
    private static String raw(int port, String request) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1500); socket.setSoTimeout(2000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @Test void strongTokenRequiresRealLengthEntropyAndRejectsRepeatedOrLowEntropySamples() {
        assertTrue(AuthGuard.isStrongToken(STRONG_A)); assertTrue(AuthGuard.isStrongToken(STRONG_B)); assertTrue(AuthGuard.isStrongToken(STRONG_C));
        assertTrue(AuthGuard.isStrongToken("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"));
        for (String weak : List.of("", "short", "a".repeat(128), "abcdefgh".repeat(4), "0123456789abcdef".repeat(2), "Ab1!" + "a".repeat(40), "0123456789abcdef".repeat(1),
                "A1b2C3d4E5f6G7h8I9j0K1l2", " 9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08\n",
                "0123456789abcdefghijklmnopqrstuvwx\u0001", "Aa1!Aa1!Aa1!Aa1!Aa1!Aa1!Aa1!Aa1!")) assertFalse(AuthGuard.isStrongToken(weak), weak);
        assertFalse(AuthGuard.isStrongToken(null)); assertTrue(AuthGuard.estimatedEntropyBits("0123456789abcdef".repeat(2)) >= 128.0, "repeat is rejected separately from distribution entropy");
    }
    @Test void canonicalTokenKeyConfiguresServerAndLegacyAliasOnlyFallsBackWhenCanonicalAbsent() throws Exception {
        HttpClient c = client();
        MapSecrets canonical = new MapSecrets(); canonical.values.put("rts.ai.token", STRONG_A);
        AiHttpServer server = new AiHttpServer(true, true, 0, canonical, e -> {});
        try { assertTrue(server.start()); int p = server.port();
            assertEquals(200, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_A)).statusCode());
            assertEquals(401, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_B)).statusCode());
        } finally { server.close(); }
        MapSecrets legacy = new MapSecrets(); legacy.values.put("rts.ai.httpToken", STRONG_B);
        AiHttpServer legacyServer = new AiHttpServer(true, true, 0, legacy, e -> {});
        try { assertTrue(legacyServer.start()); assertEquals(200, get(c, legacyServer.port(), "/api/v1/status", Map.of("X-API-Key", STRONG_B)).statusCode()); }
        finally { legacyServer.close(); }
        MapSecrets both = new MapSecrets(); both.values.put("rts.ai.token", STRONG_A); both.values.put("rts.ai.httpToken", STRONG_B);
        AiHttpServer priority = new AiHttpServer(true, true, 0, both, e -> {});
        try { assertTrue(priority.start()); int p = priority.port();
            assertEquals(200, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_A)).statusCode());
            assertEquals(401, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_B)).statusCode());
            both.values.put("rts.ai.token", STRONG_C);
            assertEquals(401, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_A)).statusCode());
            assertEquals(200, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_C)).statusCode());
        } finally { priority.close(); }
        MapSecrets weakCanonical = new MapSecrets(); weakCanonical.values.put("rts.ai.token", "weak"); weakCanonical.values.put("rts.ai.httpToken", STRONG_B);
        AiHttpServer rejected = new AiHttpServer(true, true, 0, weakCanonical, e -> {});
        try { assertFalse(rejected.start(), "weak canonical must not be rescued by a legacy key"); assertEquals(-1, rejected.port()); } finally { rejected.close(); }
        MapSecrets blankCanonical = new MapSecrets(); blankCanonical.values.put("rts.ai.token", " "); blankCanonical.values.put("rts.ai.httpToken", STRONG_B);
        AiHttpServer fallback = new AiHttpServer(true, true, 0, blankCanonical, e -> {});
        try { assertTrue(fallback.start()); assertEquals(200, get(c, fallback.port(), "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_B)).statusCode()); }
        finally { fallback.close(); }
    }
    @Test void failedAuthenticationIsCappedPerWindowAndValidCredentialsStillSucceed() throws Exception {
        MapSecrets secrets = new MapSecrets(); secrets.values.put("rts.ai.token", STRONG_A); AiHttpServer server = new AiHttpServer(true, true, 0, secrets, e -> {});
        HttpClient c = client();
        try {
            assertTrue(server.start()); int p = server.port();
            for (int i = 0; i < AiHttpServer.AUTH_FAILURE_LIMIT; i++) assertEquals(401, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer wrong-" + i)).statusCode(), "within failure budget " + i);
            HttpResponse<String> limited = get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer wrong-after-budget"));
            assertEquals(429, limited.statusCode()); assertTrue(limited.body().contains("RTS-AI-010")); assertTrue(limited.body().contains("rts.ai.http.error.rateLimited"));
            assertEquals(200, get(c, p, "/api/v1/health", Map.of()).statusCode());
            assertEquals(200, get(c, p, "/api/v1/status", Map.of("Authorization", "Bearer " + STRONG_A)).statusCode(), "valid credential is not locked out by failed-attempt cap");
        } finally { server.close(); }
    }
    @Test void hostRequiresExactBoundPortAndBoundLoopbackSpellingAndRejectsOutOfRangePorts() throws Exception {
        MapSecrets secrets = new MapSecrets(); secrets.values.put("rts.ai.token", STRONG_A); AiHttpServer server = new AiHttpServer(true, true, 0, secrets, e -> {});
        try {
            assertTrue(server.start()); int p = server.port();
            assertEquals(200, raw(p, "GET /api/v1/health HTTP/1.1\r\nHost: 127.0.0.1:" + p + "\r\nConnection: close\r\n\r\n").split("\r\n")[0].trim().endsWith("200 OK") ? 200 : 500);
            assertEquals(200, raw(p, "GET /api/v1/health HTTP/1.1\r\nHost: localhost:" + p + "\r\nConnection: close\r\n\r\n").split("\r\n")[0].trim().endsWith("200 OK") ? 200 : 500);
            for (String bad : List.of("127.0.0.1:99999", "127.0.0.1:65536", "127.0.0.1:0", "127.0.0.1:00000", "127.0.0.1:" + (p + 1), "127.0.0.1", "localhost:99999", "[::1]:99999", "evil.example:" + p)) {
                String response = raw(p, "GET /api/v1/health HTTP/1.1\r\nHost: " + bad + "\r\nConnection: close\r\n\r\n");
                String statusLine = response.split("\r\n")[0]; assertTrue(statusLine.contains("403"), bad + " -> " + statusLine);
            }
        } finally { server.close(); }
    }
    @Test void failingStartHookShutsDownAlreadyCreatedWorkerPool() throws Exception {
        int port; try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { port = socket.getLocalPort(); }
        MapSecrets secrets = new MapSecrets(); secrets.values.put("rts.ai.token", STRONG_A);
        AiHttpServer.Backend failing = new AiHttpServer.Backend() {
            public AiHttpServer.Response handle(String method, RouteTable.Match match, byte[] body, String requestId) { return new AiHttpServer.Response(200, "{\"ok\":true}"); }
            public void onServerStarted() {
                try {
                    Thread worker = new Thread(() -> { try { raw(port, "GET /api/v1/health HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n"); } catch (Exception ignored) {} }, "p132-hook-probe");
                    worker.start(); worker.join(1800);
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                throw new IllegalStateException("injected lifecycle hook failure");
            }
        };
        AiHttpServer server = new AiHttpServer(true, true, port, secrets, e -> {}, new RateLimiter(), failing);
        try { assertFalse(server.start()); assertFalse(server.running()); assertEquals(-1, server.port());
            long deadline = System.nanoTime() + 1_500_000_000L; boolean leaked = true;
            while (System.nanoTime() < deadline) {
                leaked = Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().startsWith("gtnhrts-ai-http-"));
                if (!leaked) break; Thread.sleep(20);
            }
            assertFalse(leaked, "failed start must shutdown the created pool");
        } finally { server.close(); }
    }
}
