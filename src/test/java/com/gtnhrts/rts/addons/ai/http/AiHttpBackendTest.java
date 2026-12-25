package com.gtnhrts.rts.addons.ai.http;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.perm.*;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
final class AiHttpBackendTest {
    private static final String TOKEN = "BackendTest-Token-9a8B7c6D5e4F3g2H";
    private static final class Secrets implements SecretStore {
        public boolean isConfigured(String k) { return true; } public String read(String k) { return TOKEN; }
        public void write(String k, String v) {} public void delete(String k) {}
    }
    private static final class Case implements AutoCloseable {
        final long[] now = {1000L}; final int[] reads = {0}, writes = {0}; final ApprovalService approvals = new ApprovalService();
        final HttpAudit audit = new HttpAudit(128);
        final ToolRegistry registry; final ToolRequestMachine machine; final AiHttpServer server; final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        Case() throws Exception {
            var assembly = new PermissionPolicyAssembler().assemble(UUID.fromString("00000000-0000-0000-0000-000000000132"), ScopeId.solo("save-a"),
                    Set.of(new ModuleId("core"), new ModuleId("ai")), List.of(), true);
            registry = new ToolRegistry(new DefaultPermissionService(assembly.policy()));
            for (var r : List.of(new Object[]{"ai.read", ToolRisk.READ_ONLY}, new Object[]{"ai.control", ToolRisk.CONTROL}, new Object[]{"ai.write", ToolRisk.MUTATING}, new Object[]{"ai.destroy", ToolRisk.DESTRUCTIVE}))
                assertTrue(registry.register(AiToolSpec.of((String)r[0], "ai", (ToolRisk)r[1], Map.of())));
            machine = new ToolRequestMachine(registry, approvals);
            ToolGateway gateway = new ToolGateway(machine, approvals, (req, id) -> {
                if (req.tool().equals("ai.read")) { reads[0]++; return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "read-ok"); }
                if (req.tool().equals("ai.write") || req.tool().equals("ai.destroy")) { writes[0]++; return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "receipt-ok"); }
                return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "control-ok");
            });
            AiHttpBackend backend = new AiHttpBackend(registry, machine, approvals, gateway, () -> now[0], 5000L, audit);
            server = new AiHttpServer(true, true, 0, new Secrets(), e -> {}, new RateLimiter(), backend); assertTrue(server.start());
        }
        HttpResponse<String> get(String path) throws Exception { return call("GET", path, null); }
        HttpResponse<String> post(String path, String body) throws Exception { return call("POST", path, body); }
        HttpResponse<String> call(String method, String path, String body) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + server.port() + path)).timeout(Duration.ofSeconds(3)).header("Authorization", "Bearer " + TOKEN);
            if (body != null) b.header("Content-Type", "application/json");
            b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
        @Override public void close() { server.close(); }
    }
    @Test void readonlyUsesRealGatewayAndReadViewsAreSanitized() throws Exception {
        try (Case c = new Case()) {
            var tools = c.get("/api/v1/tools"); assertEquals(200, tools.statusCode()); assertTrue(tools.body().contains("\"name\":\"ai.read\"")); assertTrue(tools.body().contains("\"requiresApproval\":true")); assertFalse(tools.body().contains(TOKEN));
            var status = c.get("/api/v1/status"); assertEquals(200, status.statusCode()); assertTrue(status.body().contains("\"tools\":4"));
            var read = c.post("/api/v1/tools/call", "{\"requestId\":\"read1\",\"tool\":\"ai.read\",\"target\":\"document\",\"args\":{\"query\":\"SENSITIVE_ARG_VALUE\"}}");
            assertEquals(200, read.statusCode()); assertTrue(read.body().contains("\"state\":\"SUCCEEDED\"")); assertEquals(1, c.reads[0]); assertEquals(0, c.writes[0]); assertFalse(read.body().contains("SENSITIVE_ARG_VALUE"));
            var view = c.get("/api/v1/requests/read1"); assertEquals(200, view.statusCode()); assertTrue(view.body().contains("\"state\":\"SUCCEEDED\"")); assertFalse(view.body().contains("SENSITIVE_ARG_VALUE")); assertFalse(view.body().contains(TOKEN));
            assertEquals(404, c.get("/api/v1/requests/missing").statusCode());
            var unknown = c.post("/api/v1/tools/call", "{\"tool\":\"ai.teleport\",\"target\":\"x\"}"); assertEquals(404, unknown.statusCode()); assertTrue(unknown.body().contains("\"code\":\"RTS-AI-013\"")); assertEquals(1, c.reads[0]);
        }
    }
    @Test void writeToolTripApprovalMismatchReplayAndRealReceipt() throws Exception {
        try (Case c = new Case()) {
            var call = c.post("/api/v1/tools/call", "{\"requestId\":\"w1\",\"tool\":\"ai.write\",\"target\":\"block:1\",\"quantity\":2,\"scope\":\"world\",\"args\":{\"mode\":\"place\"},\"plan\":{\"cmd\":\"build\"}}");
            assertEquals(202, call.statusCode()); assertTrue(call.body().contains("\"state\":\"PENDING\"")); assertEquals(0, c.writes[0]); assertEquals(0, c.reads[0]);
            String approvalId = "ap-" + ImportCodec.sha256("w1".getBytes()).substring(0, 24); assertTrue(call.body().contains(approvalId));
            ApprovalBinding b = c.approvals.binding(approvalId); assertNotNull(b); assertEquals("w1", b.requestId()); assertEquals(ToolRequestState.PENDING, c.machine.state("w1").orElseThrow());
            String correct = "{\"decision\":\"APPROVED\",\"target\":\"block:1\",\"quantity\":2,\"scope\":\"world\",\"planHash\":\"" + b.planHash() + "\",\"argsHash\":\"" + b.argsHash() + "\"}";
            var changed = c.post("/api/v1/approvals/" + approvalId, correct.replace("block:1", "block:2"));
            assertEquals(409, changed.statusCode()); assertTrue(changed.body().contains("RTS-AI-016")); assertEquals(0, c.writes[0]); assertEquals(ToolRequestState.PENDING, c.machine.state("w1").orElseThrow());
            var extra = c.post("/api/v1/approvals/" + approvalId, correct.replace("}", ",\"execute\":true}")); assertEquals(409, extra.statusCode()); assertEquals(0, c.writes[0]);
            var ok = c.post("/api/v1/approvals/" + approvalId, correct); assertEquals(200, ok.statusCode()); assertTrue(ok.body().contains("\"state\":\"SUCCEEDED\"")); assertEquals(1, c.writes[0]);
            assertEquals(ToolRequestState.SUCCEEDED, c.machine.state("w1").orElseThrow()); assertFalse(ok.body().contains("mode") || ok.body().contains("build") || ok.body().contains(TOKEN));
            var replay = c.post("/api/v1/approvals/" + approvalId, correct); assertEquals(409, replay.statusCode()); assertTrue(replay.body().contains("RTS-AI-017")); assertEquals(1, c.writes[0]);
            var view = c.get("/api/v1/requests/w1"); assertEquals(200, view.statusCode()); assertTrue(view.body().contains("SUCCEEDED")); assertFalse(view.body().contains("block:1"));
        }
    }
    @Test void denyExpiryCancelAndPendingApprovedCancelNeverExecute() throws Exception {
        try (Case c = new Case()) {
            c.post("/api/v1/tools/call", "{\"requestId\":\"deny1\",\"tool\":\"ai.destroy\",\"target\":\"x\"}");
            String denyAp = "ap-" + ImportCodec.sha256("deny1".getBytes()).substring(0, 24); ApprovalBinding db = c.approvals.binding(denyAp);
            String denyBody = "{\"decision\":\"DENIED\",\"target\":\"x\",\"quantity\":1,\"scope\":\"global\",\"planHash\":\"" + db.planHash() + "\",\"argsHash\":\"" + db.argsHash() + "\"}";
            var denied = c.post("/api/v1/approvals/" + denyAp, denyBody); assertEquals(403, denied.statusCode()); assertTrue(denied.body().contains("RTS-AI-018")); assertEquals(ToolRequestState.DENIED, c.machine.state("deny1").orElseThrow()); assertEquals(0, c.writes[0]);
            c.post("/api/v1/tools/call", "{\"requestId\":\"exp1\",\"tool\":\"ai.write\",\"target\":\"x\"}");
            String expAp = "ap-" + ImportCodec.sha256("exp1".getBytes()).substring(0, 24); ApprovalBinding eb = c.approvals.binding(expAp); c.now[0] = 9000L;
            String approveBody = "{\"decision\":\"APPROVED\",\"target\":\"x\",\"quantity\":1,\"scope\":\"global\",\"planHash\":\"" + eb.planHash() + "\",\"argsHash\":\"" + eb.argsHash() + "\"}";
            var expired = c.post("/api/v1/approvals/" + expAp, approveBody); assertEquals(409, expired.statusCode()); assertTrue(expired.body().contains("RTS-AI-017")); assertEquals(0, c.writes[0]);
            c.now[0] = 10000L; c.post("/api/v1/tools/call", "{\"requestId\":\"cancel1\",\"tool\":\"ai.write\",\"target\":\"x\"}");
            var cancelled = c.post("/api/v1/cancel", "{\"requestId\":\"cancel1\"}"); assertEquals(200, cancelled.statusCode()); assertTrue(cancelled.body().contains("\"state\":\"CANCELLED\"")); assertTrue(cancelled.body().contains("cancelRequested\":true"));
            var again = c.post("/api/v1/cancel", "{\"requestId\":\"cancel1\"}"); assertEquals(200, again.statusCode()); assertTrue(again.body().contains("\"state\":\"CANCELLED\""));
            String cancelAp = "ap-" + ImportCodec.sha256("cancel1".getBytes()).substring(0, 24); ApprovalBinding cb = c.approvals.binding(cancelAp);
            String cbApproved = "{\"decision\":\"APPROVED\",\"target\":\"x\",\"quantity\":1,\"scope\":\"global\",\"planHash\":\"" + cb.planHash() + "\",\"argsHash\":\"" + cb.argsHash() + "\"}";
            assertEquals(409, c.post("/api/v1/approvals/" + cancelAp, cbApproved).statusCode()); assertEquals(0, c.writes[0]); assertEquals(ToolRequestState.CANCELLED, c.machine.state("cancel1").orElseThrow());
        }
    }
    @Test void legacyReadonlyGetUsesRegisteredGatewayAndWritesRequireApproval() throws Exception {
        try (Case c = new Case()) {
            var status = c.get("/tool/get_status"); assertEquals(200, status.statusCode(), status.body());
            assertTrue(status.body().contains("\"state\":\"SUCCEEDED\"")); assertEquals(1, c.reads[0]); assertEquals(0, c.writes[0]);
            var forbidden = c.get("/tool/start_craft"); assertEquals(405, forbidden.statusCode()); assertEquals(1, c.reads[0]); assertEquals(0, c.writes[0]);
            var unknown = c.get("/tool/teleport_player"); assertEquals(404, unknown.statusCode()); assertTrue(unknown.body().contains("RTS-AI-013"));
            var pending = c.post("/tool/start_craft", "{\"requestId\":\"legacy-write\",\"target\":\"assembler-1\",\"args\":{\"recipe\":\"gears\",\"quantity\":3}}");
            assertEquals(202, pending.statusCode(), pending.body()); assertTrue(pending.body().contains("\"state\":\"PENDING\"")); assertEquals(0, c.writes[0]); assertEquals(1, c.reads[0]);
            ToolCallRequest normalized = c.machine.requestOf("legacy-write").orElseThrow();
            assertEquals("ai.write", normalized.tool()); assertEquals("3", normalized.args().get("quantity")); assertTrue(normalized.plan().containsValue("start_craft"));
            ApprovalBinding b = c.approvals.binding("ap-" + ImportCodec.sha256("legacy-write".getBytes()).substring(0, 24)); assertNotNull(b);
            String approval = "{\"decision\":\"APPROVED\",\"target\":\"assembler-1\",\"quantity\":1,\"scope\":\"global\",\"planHash\":\"" + b.planHash() + "\",\"argsHash\":\"" + b.argsHash() + "\"}";
            var done = c.post("/api/v1/approvals/" + b.approvalId(), approval); assertEquals(200, done.statusCode(), done.body()); assertTrue(done.body().contains("SUCCEEDED")); assertEquals(1, c.writes[0]);
        }
    }
    @Test void legacyToolCallDispatchesByNameAndRejectsInvalidArgumentsBeforeGateway() throws Exception {
        try (Case c = new Case()) {
            var read = c.post("/api/v1/tools/call", "{\"requestId\":\"legacy-read\",\"tool\":\"get_status\"}"); assertEquals(200, read.statusCode(), read.body()); assertEquals(1, c.reads[0]);
            var missing = c.post("/api/v1/tools/call", "{\"tool\":\"search_items\",\"args\":{\"limit\":5}}"); assertEquals(400, missing.statusCode()); assertTrue(missing.body().contains("RTS-AI-014"));
            var unknownField = c.post("/api/v1/tools/call", "{\"tool\":\"search_items\",\"args\":{\"query\":\"gear\",\"execute\":true}}"); assertEquals(400, unknownField.statusCode());
            var wrongType = c.post("/api/v1/tools/call", "{\"tool\":\"plan_craft\",\"args\":{\"recipe\":\"gear\",\"quantity\":\"many\"}}"); assertEquals(400, wrongType.statusCode());
            var badEnum = c.post("/api/v1/tools/call", "{\"tool\":\"crops_control\",\"args\":{\"action\":\"destroy_all\"}}"); assertEquals(400, badEnum.statusCode());
            var badRange = c.post("/api/v1/tools/call", "{\"tool\":\"walk_to\",\"args\":{\"x\":1,\"y\":9999,\"z\":0}}"); assertEquals(400, badRange.statusCode());
            assertEquals(0, c.writes[0]); assertEquals(1, c.reads[0]);
            var write = c.post("/api/v1/tools/call", "{\"requestId\":\"legacy-walk\",\"tool\":\"walk_to\",\"target\":\"player\",\"args\":{\"x\":1,\"y\":64,\"z\":-3,\"range\":16}}");
            assertEquals(202, write.statusCode(), write.body()); assertEquals(0, c.writes[0]);
            assertEquals("64", c.machine.requestOf("legacy-walk").orElseThrow().args().get("y")); assertTrue(write.body().contains("\"state\":\"PENDING\""));
        }
    }
    @Test void serverStopCancelsUnsubmittedAndMakesSubmittedReconciliationOnly() throws Exception {
        Case c = new Case();
        var pending = c.post("/api/v1/tools/call", "{\"requestId\":\"stop-pending\",\"tool\":\"ai.write\",\"target\":\"x\"}");
        assertEquals(202, pending.statusCode()); assertEquals(ToolRequestState.PENDING, c.machine.state("stop-pending").orElseThrow());
        ToolCallRequest read = new ToolCallRequest("stop-running", "call-stop-running", "ai.read", "doc", 1, "global", Map.of(), Map.of(), "local-player", "http-session");
        assertEquals(ToolRequestState.APPROVED, c.machine.request(read)); assertTrue(c.machine.beginExecute("stop-running", null, c.now[0]).accepted());
        assertEquals(ToolRequestState.EXECUTING, c.machine.state("stop-running").orElseThrow());
        c.close();
        assertFalse(c.machine.moduleEnabled()); assertEquals(0, c.writes[0]); assertEquals(0, c.reads[0]);
        assertEquals(ToolRequestState.CANCELLED, c.machine.state("stop-pending").orElseThrow()); assertEquals(ToolRequestState.UNCERTAIN, c.machine.state("stop-running").orElseThrow());
        var late = c.machine.decide("stop-pending", ApprovalDecision.APPROVED, true, c.now[0]); assertFalse(late.accepted()); assertEquals(ToolRequestState.CANCELLED, late.state());
    }
    @Test void backendAuditRecordsConcreteRouteToolRiskArgsHashAndDuration() throws Exception {
        try (Case c = new Case()) {
            String readBody = "{\"requestId\":\"audit-read\",\"tool\":\"ai.read\",\"target\":\"SENSITIVE_TARGET_AUDIT\",\"args\":{\"query\":\"SENSITIVE_ARG_AUDIT\"}}";
            assertEquals(200, c.post("/api/v1/tools/call", readBody).statusCode());
            HttpAudit.Entry read = c.audit.records().stream().filter(e -> e.tool() != null && e.tool().equals("ai.read")).findFirst().orElseThrow();
            assertEquals("/api/v1/tools/call", read.route()); assertEquals(ToolRisk.READ_ONLY, read.risk()); assertEquals(200, read.status()); assertEquals("RTS-AI-002", read.code());
            assertEquals(ImportCodec.sha256(readBody.getBytes(java.nio.charset.StandardCharsets.UTF_8)), read.argsHash()); assertTrue(read.durationMs() >= 0);
            String writeBody = "{\"requestId\":\"audit-write\",\"tool\":\"ai.write\",\"target\":\"SENSITIVE_TARGET_AUDIT\",\"args\":{\"secret\":\"SENSITIVE_ARG_AUDIT\"}}";
            assertEquals(202, c.post("/api/v1/tools/call", writeBody).statusCode());
            HttpAudit.Entry pending = c.audit.records().stream().filter(e -> e.tool() != null && e.tool().equals("ai.write")).findFirst().orElseThrow();
            assertEquals("/api/v1/tools/call", pending.route()); assertEquals(ToolRisk.MUTATING, pending.risk()); assertEquals(202, pending.status());
            assertEquals(ImportCodec.sha256(writeBody.getBytes(java.nio.charset.StandardCharsets.UTF_8)), pending.argsHash());
            String approveBody = "{}"; var approval = c.post("/api/v1/approvals/ap-invalid-audit", approveBody); assertEquals(409, approval.statusCode());
            HttpAudit.Entry approvalAudit = c.audit.records().stream().filter(e -> e.route().equals("/api/v1/approvals/ap-invalid-audit")).findFirst().orElseThrow();
            assertEquals(409, approvalAudit.status()); assertEquals("RTS-AI-017", approvalAudit.code()); assertEquals(ImportCodec.sha256(approveBody.getBytes(java.nio.charset.StandardCharsets.UTF_8)), approvalAudit.argsHash());
            assertEquals(200, c.get("/api/v1/status").statusCode());
            HttpAudit.Entry status = c.audit.records().stream().filter(e -> e.route().equals("/api/v1/status")).findFirst().orElseThrow();
            assertNull(status.tool()); assertEquals(ToolRisk.CONTROL, status.risk()); assertNull(status.argsHash());
            assertEquals(200, c.get("/tool/get_status").statusCode());
            HttpAudit.Entry legacy = c.audit.records().stream().filter(e -> e.route().equals("/tool/get_status")).findFirst().orElseThrow();
            assertEquals("get_status", legacy.tool()); assertEquals(ToolRisk.READ_ONLY, legacy.risk()); assertNull(legacy.argsHash());
            String report = c.audit.report(); assertFalse(report.contains("SENSITIVE")); assertTrue(report.contains("ai.read")); assertTrue(report.contains("READ_ONLY")); assertTrue(report.contains("/api/v1/tools/call"));
        }
    }
}
