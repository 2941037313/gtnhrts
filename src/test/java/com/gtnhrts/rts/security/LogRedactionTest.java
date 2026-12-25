package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.ai.core.AiStore;
import com.gtnhrts.rts.addons.ai.core.ApprovalService;
import com.gtnhrts.rts.addons.ai.http.HttpAudit;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import com.gtnhrts.rts.core.diag.Redactor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * P150 privacy checks for the redaction/storage/audit boundaries that can be exercised without
 * game files, real servers, real secrets, or network. Exact-key redaction is verified; composite
 * key gaps found during adversarial review are recorded in docs/r2/security/findings.md.
 */
final class LogRedactionTest {

    @Test
    void exactSensitiveKeysAreMaskedOrRemovedAndSafeMetadataSurvives() {
        Redactor redactor = new Redactor();
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("token", "Bearer fake-token-DO-NOT-ECHO");
        raw.put("rts.ai.httptoken", "fake-http-token-DO-NOT-ECHO");
        raw.put("password", "fake-password-DO-NOT-ECHO");
        raw.put("apikey", "sk-fake-DO-NOT-ECHO");
        raw.put("authorization", "Bearer fake-auth-DO-NOT-ECHO");
        raw.put("player", "FakePlayerName");
        raw.put("playername", "FakePlayerName2");
        raw.put("chat", "private chat content");
        raw.put("message", "private message content");
        raw.put("seed", "123456789012345");
        raw.put("coords", "123,64,-456");
        raw.put("x", "123");
        raw.put("y", "64");
        raw.put("z", "-456");
        raw.put("pos", "123 64 -456");
        raw.put("position", "123 64 -456");
        raw.put("server", "mc.example.invalid");
        raw.put("host", "mc.example.invalid:25565");
        raw.put("address", "192.0.2.44");
        raw.put("endpoint", "https://provider.invalid/v1");
        raw.put("location", "C:\\Users\\private-user\\game\\save");
        raw.put("safe.titlekey", "rts.ai.http.error.auth");
        raw.put("safe.durationms", "12");
        Map<String, String> clean = redactor.redactFields(raw);
        assertEquals("***", clean.get("token"));
        assertEquals("***", clean.get("rts.ai.httptoken"));
        assertEquals("***", clean.get("password"));
        assertEquals("***", clean.get("apikey"));
        assertEquals("***", clean.get("authorization"));
        assertEquals("***", clean.get("endpoint"));
        assertEquals("***", clean.get("location"));
        for (String removed : List.of("player", "playername", "chat", "message", "seed", "coords", "x", "y", "z",
                "pos", "position", "server", "host", "address")) {
            assertFalse(clean.containsKey(removed), removed);
        }
        assertEquals("rts.ai.http.error.auth", clean.get("safe.titlekey"));
        assertEquals("12", clean.get("safe.durationms"));
        String rendered = clean.toString();
        for (String fakeSecret : List.of("fake-token-DO-NOT-ECHO", "fake-password-DO-NOT-ECHO", "sk-fake-DO-NOT-ECHO",
                "FakePlayerName", "private chat", "private message", "123456789012345", "123,64,-456",
                "192.0.2.44", "mc.example.invalid", "provider.invalid", "private-user")) {
            assertFalse(rendered.contains(fakeSecret), fakeSecret);
        }
        assertTrue(redactor.redactFields(null).isEmpty());
        Map<String, String> bounded = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) bounded.put("field" + i, "value" + i);
        bounded.put("oversize", "x".repeat(600));
        Map<String, String> cleanedBounded = redactor.redactFields(bounded);
        assertEquals(32, cleanedBounded.size());
        assertFalse(cleanedBounded.containsKey("oversize"));
        assertThrows(UnsupportedOperationException.class, () -> cleanedBounded.put("new", "value"));
    }

    @Test
    void aiStoreProjectionKeepsHashesAndOpaqueRefsNotRawArgsPlanOrTarget() {
        AiStore store = new AiStore();
        Map<String, String> args = new LinkedHashMap<>();
        args.put("secretArgument", "RAW_ARG_SECRET_150");
        args.put("mode", "place");
        Map<String, String> plan = new LinkedHashMap<>();
        plan.put("script", "RAW_PLAN_SECRET_150");
        ToolCallRequest request = new ToolCallRequest("store-req-1", "call-1", "ai.write", "SENSITIVE_TARGET_150",
                3L, "scope:world", args, plan, "player:alice", "session-1");
        assertTrue(store.save(request, ToolRequestState.PENDING));
        AiStore.StoredRequest stored = store.find("store-req-1");
        assertEquals("ai.write", stored.tool());
        assertEquals(ToolRequestState.PENDING, stored.state());
        assertEquals(3L, stored.quantity());
        assertEquals(ApprovalService.hashCanonical(args), stored.argsHash());
        assertEquals(ApprovalService.hashCanonical(plan), stored.planHash());
        assertTrue(stored.targetRef().startsWith("ref-"));
        assertEquals(28, stored.targetRef().length());
        String rendered = stored.toString();
        for (String secret : List.of("RAW_ARG_SECRET_150", "RAW_PLAN_SECRET_150", "SENSITIVE_TARGET_150")) {
            assertFalse(rendered.contains(secret), secret);
            assertFalse(store.all().toString().contains(secret), secret);
        }
        assertFalse(rendered.contains("secretArgument"));
        assertFalse(rendered.contains("script"));
        AiStore.StoredRequest again = new AiStore.StoredRequest("store-req-2", "ai.read", "ref-other", 1L, "scope:world",
                stored.argsHash(), stored.planHash(), ToolRequestState.APPROVED);
        assertNotEquals(stored.targetRef(), again.targetRef());
    }

    @Test
    void httpAuditAcceptsOnlyBoundedMetadataAndNeverStoresBodyOrTokenFields() {
        HttpAudit audit = new HttpAudit(2);
        String hash = "a".repeat(64);
        HttpAudit.Entry first = new HttpAudit.Entry("http-1", "/api/v1/status", null, ToolRisk.CONTROL, 200,
                "RTS-AI-002", 3L, null);
        HttpAudit.Entry second = new HttpAudit.Entry("http-2", "/api/v1/tools/call", "crops_control", ToolRisk.READ_ONLY,
                200, "RTS-AI-002", 4L, hash);
        HttpAudit.Entry third = new HttpAudit.Entry("http-3", "/api/v1/approvals/ap-1", null, ToolRisk.MUTATING, 202,
                "RTS-AI-002", 5L, null);
        audit.record(first);
        audit.record(second);
        audit.record(third);
        assertEquals(2, audit.records().size());
        assertEquals("http-2", audit.records().get(0).requestId(), "bounded ring evicts oldest");
        assertEquals("http-3", audit.records().get(1).requestId());
        assertThrows(UnsupportedOperationException.class, () -> audit.records().add(first));
        String report = audit.report();
        assertTrue(report.contains("http-2"));
        assertFalse(report.contains(hash), "report never includes args hash or raw args");
        assertFalse(report.contains("Bearer"));
        String token = "AuditHttp-Token-DO-NOT-ECHO-4Kx2";
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("http-4", "/x", token,
                ToolRisk.CONTROL, 200, "RTS-AI-007", 0L, null));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("http-4", "/x", null,
                ToolRisk.CONTROL, 200, "RTS-AI-007", 0L, "A".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("http-4", "/x", null,
                ToolRisk.CONTROL, 200, "RTS-AI-007", 0L, "a".repeat(63)));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("http-4", "/x", null,
                ToolRisk.CONTROL, 200, "RTS-AI-007", -1L, null));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit(0));
        audit.clear();
        assertTrue(audit.records().isEmpty());
    }

    @Test
    void redactConfigMasksSecretsAndUrlsWhileKeepingSafeScalars() {
        Redactor redactor = new Redactor();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("rts.ai.apiKey", "sk-fake-150");
        config.put("rts.ai.httpToken", "fake-http-150");
        config.put("rts.ai.providerUrl", "https://provider.invalid/v1");
        config.put("rts.core.log.level", "INFO");
        config.put("rts.ai.retries", 2);
        Map<String, Object> clean = redactor.redactConfig(config);
        assertEquals("***", clean.get("rts.ai.apiKey"));
        assertEquals("***", clean.get("rts.ai.httpToken"));
        assertEquals("***", clean.get("rts.ai.providerUrl"));
        assertEquals("INFO", clean.get("rts.core.log.level"));
        assertEquals(2, clean.get("rts.ai.retries"));
        assertFalse(clean.toString().contains("sk-fake-150"));
        assertFalse(clean.toString().contains("fake-http-150"));
    }
}
