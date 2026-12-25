package com.gtnhrts.rts.addons.ai.http;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.addons.ai.provider.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.perm.*;
import java.io.ByteArrayInputStream;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class AiHttpChatTest {
    private static final String TOKEN = "ChatHttp-Token-1a2B3c4D5e6F7g8H";
    private static final class Secrets implements SecretStore {
        public boolean isConfigured(String k) { return true; }
        public String read(String k) { return k.equals("rts.ai.httpToken") ? TOKEN : k.equals("rts.ai.apiKey") ? "fake-provider-key" : null; }
        public void write(String k, String v) {} public void delete(String k) {}
    }
    private static final class FakeTransport implements ProviderTransport {
        final Deque<Response> replies = new ArrayDeque<>(); final List<Request> requests = new ArrayList<>();
        FakeTransport reply(int status, String body) { replies.add(new Response(status, Map.of(), new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))); return this; }
        public Response send(Request req, CancelToken token) { requests.add(req); return replies.removeFirst(); }
    }
    private static final class Case implements AutoCloseable {
        final int[] writes = {0}; final FakeTransport transport = new FakeTransport(); final AiHttpServer server; final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        Case(int maxRounds, String... replies) throws Exception {
            var policy = new PermissionPolicyAssembler().assemble(UUID.fromString("00000000-0000-0000-0000-000000000133"), ScopeId.solo("save-a"), Set.of(new ModuleId("core"), new ModuleId("ai")), List.of(), true);
            ToolRegistry registry = new ToolRegistry(new DefaultPermissionService(policy.policy()));
            registry.register(AiToolSpec.of("ai.read", "ai", ToolRisk.READ_ONLY, Map.of())); registry.register(AiToolSpec.of("ai.write", "ai", ToolRisk.MUTATING, Map.of()));
            ApprovalService approvals = new ApprovalService(); ToolRequestMachine machine = new ToolRequestMachine(registry, approvals);
            ToolGateway gateway = new ToolGateway(machine, approvals, (req, id) -> { writes[0]++; return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "should-not-run"); });
            ProviderConfig config = new ProviderConfig(true, "http://127.0.0.1:18080/v1", "gpt-test", "rts.ai.apiKey", 1000, 2000, 5000, 65536, 128, null);
            ProviderClient provider = new OpenAiCompatibleClient(config, new Secrets(), transport, (ms, tok) -> {}, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
            for (String r : replies) transport.reply(200, r);
            AiHttpChatBridge chat = new AiHttpChatBridge(provider, maxRounds, 65536);
            AiHttpBackend backend = new AiHttpBackend(registry, machine, approvals, gateway, () -> 1000L, 5000L, new HttpAudit(), chat);
            server = new AiHttpServer(true, true, 0, new Secrets(), e -> {}, new RateLimiter(), backend); assertTrue(server.start());
        }
        HttpResponse<String> chat(String body) throws Exception {
            HttpRequest req = HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + server.port() + "/api/v1/chat")).timeout(Duration.ofSeconds(4))
                    .header("Authorization", "Bearer " + TOKEN).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            return client.send(req, HttpResponse.BodyHandlers.ofString());
        }
        public void close() { server.close(); }
    }
    @Test void realP131ClientNonstreamCompletedReturnsMessageAndOnlyListsToolCandidates() throws Exception {
        String reply = "{\"choices\":[{\"message\":{\"content\":\"Hello from model\",\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"ai.read\",\"arguments\":\"{\\\"target\\\":\\\"secret-target\\\"}\"}}]}}]}";
        try (Case c = new Case(3, reply)) {
            var r = c.chat("{\"message\":\"Hi model\",\"tools\":[\"ai.read\",\"ai.write\"]}"); assertEquals(200, r.statusCode(), r.body());
            assertTrue(r.body().contains("\"state\":\"COMPLETED\"")); assertTrue(r.body().contains("\"content\":\"Hello from model\"")); assertTrue(r.body().contains("\"name\":\"ai.read\"")); assertTrue(r.body().contains("\"status\":\"CANDIDATE\""));
            assertFalse(r.body().contains("secret-target")); assertFalse(r.body().contains("fake-provider-key")); assertEquals(0, c.writes[0], "chat must never execute or approve tool candidates");
            assertEquals(1, c.transport.requests.size()); assertTrue(c.transport.requests.get(0).body().contains("\"stream\":false")); assertTrue(c.transport.requests.get(0).body().contains("\"tools\":["));
            assertEquals("Bearer fake-provider-key", c.transport.requests.get(0).headers().get("Authorization")); assertFalse(c.transport.requests.get(0).body().contains("fake-provider-key"));
        }
    }
    @Test void streamCompletedAndTruncatedPartialNeverPretendCompletion() throws Exception {
        String d1 = "{\"choices\":[{\"delta\":{\"content\":\"Hello \"}}]}", d2 = "{\"choices\":[{\"delta\":{\"content\":\"stream\"}}]}";
        String done = "data: " + d1 + "\n\ndata: " + d2 + "\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
        try (Case c = new Case(2, done)) {
            var r = c.chat("{\"message\":\"stream\",\"stream\":true}"); assertEquals(200, r.statusCode(), r.body()); assertTrue(r.body().contains("\"state\":\"COMPLETED\"")); assertTrue(r.body().contains("\"content\":\"Hello stream\""));
            assertTrue(c.transport.requests.get(0).body().contains("\"stream\":true")); assertEquals(0, c.writes[0]);
        }
        String cut = "data: " + d1 + "\n\n";
        try (Case c = new Case(2, cut)) {
            var r = c.chat("{\"message\":\"stream cut\",\"stream\":true}"); assertEquals(200, r.statusCode(), r.body()); assertTrue(r.body().contains("\"state\":\"PARTIAL\"")); assertFalse(r.body().contains("\"state\":\"COMPLETED\"")); assertTrue(r.body().contains("\"content\":\"Hello \"")); assertTrue(r.body().contains("\"toolCalls\":[]")); assertEquals(0, c.writes[0]);
        }
    }
    @Test void providerErrorMappingIsSanitizedAndRoundLimitRejectsInvalidConfig() throws Exception {
        try (Case c = new Case(1)) {
            c.transport.reply(401, "UPSTREAM_SECRET_BODY_132"); var r = c.chat("{\"message\":\"hello\"}");
            assertEquals(502, r.statusCode()); assertTrue(r.body().contains("\"code\":\"RTS-AI-003\"")); assertTrue(r.body().contains("rts.ai.http.error.providerAuth")); assertFalse(r.body().contains("UPSTREAM_SECRET_BODY")); assertFalse(r.body().contains("fake-provider-key"));
        }
        assertThrows(IllegalArgumentException.class, () -> new AiHttpChatBridge((req, tok, sink) -> null, 0, 4096));
        assertThrows(IllegalArgumentException.class, () -> new AiHttpChatBridge((req, tok, sink) -> null, 17, 4096));
        try (Case c = new Case(1)) { assertEquals(400, c.chat("{\"message\":\"\"}").statusCode()); assertEquals(0, c.transport.requests.size()); }
    }
}
