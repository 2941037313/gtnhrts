package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.ai.core.ApprovalService;
import com.gtnhrts.rts.addons.ai.core.ToolGateway;
import com.gtnhrts.rts.addons.ai.core.ToolRegistry;
import com.gtnhrts.rts.addons.ai.core.ToolRequestMachine;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.ai.AiToolSpec;
import com.gtnhrts.rts.api.ext.ai.ApprovalBinding;
import com.gtnhrts.rts.api.ext.ai.ApprovalDecision;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * P150 adversarial approval-binding checks with real P130 objects and a fake command executor.
 * The executor is the only side effect; no world/task/command bus or network is touched.
 */
final class AiApprovalSecurityTest {

    private static final class Harness {
        final ApprovalService approvals = new ApprovalService();
        final ToolRegistry registry;
        final ToolRequestMachine machine;
        final int[] writes = {0};
        final ToolGateway gateway;

        Harness() {
            var assembly = new PermissionPolicyAssembler().assemble(
                    UUID.fromString("00000000-0000-0000-0000-000000000150"), ScopeId.solo("audit-save"),
                    Set.of(new ModuleId("core"), new ModuleId("ai")), List.of(), true);
            registry = new ToolRegistry(new DefaultPermissionService(assembly.policy()));
            for (String name : List.of("ai.read", "ai.control", "ai.write", "ai.destroy")) {
                ToolRisk risk = name.equals("ai.write") ? ToolRisk.MUTATING
                        : name.equals("ai.destroy") ? ToolRisk.DESTRUCTIVE
                        : name.equals("ai.control") ? ToolRisk.CONTROL : ToolRisk.READ_ONLY;
                assertTrue(registry.register(AiToolSpec.of(name, "ai", risk, Map.of("type", "object"))));
            }
            machine = new ToolRequestMachine(registry, approvals);
            gateway = new ToolGateway(machine, approvals, (req, requestId) -> {
                if (req.tool().equals("ai.write") || req.tool().equals("ai.destroy")) writes[0]++;
                return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "fake-receipt");
            });
        }
    }

    private static ToolCallRequest request(String id, String tool) {
        return new ToolCallRequest(id, "call-" + id, tool, "target:block-1", 2L, "scope:world",
                Map.of("mode", "place", "count", "2"), Map.of("cmd", "build", "x", "1"),
                "player:alice", "session-1");
    }

    private static ToolCallRequest mutated(ToolCallRequest base, UnaryOperator<String> field) {
        return new ToolCallRequest(field.apply("requestId") == null ? base.requestId() : field.apply(base.requestId()),
                base.toolCallId(), field.apply("tool") == null ? base.tool() : field.apply(base.tool()),
                field.apply("target") == null ? base.target() : field.apply(base.target()),
                "quantity".equals(field.apply("quantity")) ? base.quantity() + 1 : base.quantity(),
                field.apply("scope") == null ? base.scope() : field.apply(base.scope()),
                applyMap(base.args(), "args", field), applyMap(base.plan(), "plan", field),
                field.apply("playerId") == null ? base.playerId() : field.apply(base.playerId()),
                field.apply("sessionId") == null ? base.sessionId() : field.apply(base.sessionId()));
    }

    private static Map<String, String> applyMap(Map<String, String> base, String name, UnaryOperator<String> field) {
        if (field.apply(name) == null) return base;
        Map<String, String> changed = new LinkedHashMap<>(base);
        changed.put("mutated" + name, "1");
        return changed;
    }

    @Test
    void writeAndDestroyNeedFreshBoundApprovalAndAnUnauthorizedDecideCannotGrantIt() {
        Harness h = new Harness();
        ToolCallRequest write = request("approval-write-1", "ai.write");
        assertThrows(IllegalArgumentException.class, () -> h.machine.request(write));
        assertTrue(h.machine.state(write.requestId()).isEmpty());
        String approvalId = "ap-approval-write-1";
        assertEquals(ToolRequestState.PENDING,
                h.machine.requestWithApproval(write, approvalId, 10_000L));
        assertEquals(0, h.writes[0]);
        assertEquals("APPROVAL_UNAUTHORIZED",
                h.approvals.decide(approvalId, ApprovalDecision.APPROVED, false, 1_000L).code());
        assertEquals(ToolRequestState.PENDING, h.machine.state(write.requestId()).orElseThrow());
        assertFalse(h.gateway.execute(write.requestId(), approvalId, 1_000L).accepted());
        assertEquals(0, h.writes[0]);
        ToolRequestMachine.Transition approved = h.machine.decide(write.requestId(),
                ApprovalDecision.APPROVED, true, 2_000L);
        assertTrue(approved.accepted());
        assertEquals(ToolRequestState.APPROVED, approved.state());
        assertEquals(0, h.writes[0], "approval alone must not execute");
        ToolRequestMachine.Transition done = h.gateway.execute(write.requestId(), approvalId, 2_000L);
        assertTrue(done.accepted());
        assertEquals(ToolRequestState.SUCCEEDED, done.state());
        assertEquals(1, h.writes[0]);
        // Replaying the same approval/request does not execute a second time.
        ToolRequestMachine.Transition replay = h.gateway.execute(write.requestId(), approvalId, 2_000L);
        assertFalse(replay.accepted());
        assertEquals(1, h.writes[0]);

        // A DENIED decision is terminal and never executes.
        ToolCallRequest destroy = request("approval-destroy-1", "ai.destroy");
        String deniedId = "ap-approval-destroy-1";
        assertEquals(ToolRequestState.PENDING,
                h.machine.requestWithApproval(destroy, deniedId, 10_000L));
        ToolRequestMachine.Transition denied = h.machine.decide(destroy.requestId(),
                ApprovalDecision.DENIED, true, 2_000L);
        assertFalse(denied.accepted());
        assertEquals("APPROVAL_DENIED", denied.code());
        assertEquals(ToolRequestState.DENIED, denied.state());
        assertFalse(h.gateway.execute(destroy.requestId(), deniedId, 2_000L).accepted());
        assertEquals(1, h.writes[0]);
    }

    @Test
    void everyBoundFieldMutationIsRejectedWithoutConsumingTheOriginalApproval() {
        Harness h = new Harness();
        ToolCallRequest original = request("approval-mutate-1", "ai.write");
        String approvalId = "ap-approval-mutate-1";
        h.machine.requestWithApproval(original, approvalId, 10_000L);
        assertTrue(h.machine.decide(original.requestId(), ApprovalDecision.APPROVED, true, 1_000L).accepted());
        ApprovalBinding binding = h.approvals.binding(approvalId);
        assertEquals(original.tool(), binding.tool());
        assertEquals(original.target(), binding.target());
        assertEquals(original.quantity(), binding.quantity());
        assertEquals(original.scope(), binding.scope());
        assertEquals(original.playerId(), binding.playerId());
        assertEquals(original.sessionId(), binding.sessionId());
        assertEquals(64, binding.argsHash().length());
        assertEquals(64, binding.planHash().length());

        Map<String, ToolCallRequest> mutations = new LinkedHashMap<>();
        for (String field : List.of("tool", "target", "quantity", "scope", "args", "plan", "playerId", "sessionId")) {
            mutations.put(field, mutatedIn(original, field));
        }
        mutations.put("tool-readonly", new ToolCallRequest(original.requestId(), original.toolCallId(), "ai.read",
                original.target(), original.quantity(), original.scope(), original.args(), original.plan(),
                original.playerId(), original.sessionId()));
        mutations.put("args-value-change", new ToolCallRequest(original.requestId(), original.toolCallId(), original.tool(),
                original.target(), original.quantity(), original.scope(),
                Map.of("mode", "place", "count", "3"), original.plan(), original.playerId(), original.sessionId()));
        mutations.put("plan-value-change", new ToolCallRequest(original.requestId(), original.toolCallId(), original.tool(),
                original.target(), original.quantity(), original.scope(), original.args(),
                Map.of("cmd", "build", "x", "2"), original.playerId(), original.sessionId()));
        for (Map.Entry<String, ToolCallRequest> entry : mutations.entrySet()) {
            ApprovalService.Outcome outcome = h.approvals.consume(approvalId, entry.getValue(), 1_500L);
            assertFalse(outcome.allowed(), entry.getKey());
            assertEquals("APPROVAL_MISMATCH", outcome.code(), entry.getKey());
            assertEquals(0, h.writes[0], entry.getKey());
        }
        assertEquals(ToolRequestState.APPROVED, h.machine.state(original.requestId()).orElseThrow());
        // Mismatched gateway attempt also does not consume; original still works once.
        assertFalse(h.gateway.execute(original.requestId(), "wrong-approval-id", 1_500L).accepted());
        assertEquals(ToolRequestState.APPROVED, h.machine.state(original.requestId()).orElseThrow());
        ToolRequestMachine.Transition done = h.gateway.execute(original.requestId(), approvalId, 1_500L);
        assertTrue(done.accepted());
        assertEquals(1, h.writes[0]);
        assertEquals(ToolRequestState.SUCCEEDED, h.machine.state(original.requestId()).orElseThrow());
    }

    private static ToolCallRequest mutatedIn(ToolCallRequest base, String field) {
        return switch (field) {
            case "tool" -> new ToolCallRequest(base.requestId(), base.toolCallId(), "ai.destroy", base.target(),
                    base.quantity(), base.scope(), base.args(), base.plan(), base.playerId(), base.sessionId());
            case "target" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), "target:block-2",
                    base.quantity(), base.scope(), base.args(), base.plan(), base.playerId(), base.sessionId());
            case "quantity" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity() + 1, base.scope(), base.args(), base.plan(), base.playerId(), base.sessionId());
            case "scope" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity(), "scope:other", base.args(), base.plan(), base.playerId(), base.sessionId());
            case "args" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity(), base.scope(), Map.of("mode", "break", "count", "2"), base.plan(),
                    base.playerId(), base.sessionId());
            case "plan" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity(), base.scope(), base.args(), Map.of("cmd", "remove"), base.playerId(),
                    base.sessionId());
            case "playerId" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity(), base.scope(), base.args(), base.plan(), "player:bob", base.sessionId());
            case "sessionId" -> new ToolCallRequest(base.requestId(), base.toolCallId(), base.tool(), base.target(),
                    base.quantity(), base.scope(), base.args(), base.plan(), base.playerId(), "session-2");
            default -> throw new IllegalArgumentException(field);
        };
    }

    @Test
    void expiredOrUnissuedApprovalCannotExecuteAndApprovalIdsAreNotReusable() {
        Harness h = new Harness();
        ToolCallRequest req = request("approval-expired-1", "ai.write");
        String approvalId = "ap-approval-expired-1";
        h.machine.requestWithApproval(req, approvalId, 1_000L);
        assertTrue(h.machine.decide(req.requestId(), ApprovalDecision.APPROVED, true, 900L).accepted());
        ToolRequestMachine.Transition late = h.gateway.execute(req.requestId(), approvalId, 1_001L);
        assertFalse(late.accepted());
        assertEquals("APPROVAL_EXPIRED", late.code());
        assertEquals(0, h.writes[0]);
        assertFalse(h.gateway.execute(req.requestId(), approvalId, 1_001L).accepted());

        ToolCallRequest second = request("approval-expired-2", "ai.destroy");
        String sameId = "ap-approval-expired-1";
        assertThrows(IllegalArgumentException.class, () -> h.machine.requestWithApproval(second, sameId, 2_000L));
        assertTrue(h.machine.state(second.requestId()).isEmpty());
        assertFalse(h.gateway.execute("never-requested", "ap-never", 1L).accepted());
        assertFalse(h.machine.decide("never-requested", ApprovalDecision.APPROVED, true, 1L).accepted());
        assertEquals(0, h.writes[0]);
    }

    @Test
    void identicalRequestFieldsHashDeterministicallyAndEveryHashRelevantFieldChangesIt() {
        Map<String, String> a = new LinkedHashMap<>();
        a.put("z", "1");
        a.put("a", "2");
        Map<String, String> b = new LinkedHashMap<>();
        b.put("a", "2");
        b.put("z", "1");
        assertEquals(ApprovalService.hashCanonical(a), ApprovalService.hashCanonical(b));
        String baseline = ApprovalService.hashCanonical(a);
        for (Map<String, String> changed : List.of(Map.of("a", "3", "z", "1"), Map.of("a", "2"),
                Map.of("a", "2", "z", "1", "extra", ""))) {
            assertFalse(baseline.equals(ApprovalService.hashCanonical(changed)), changed.toString());
        }
        assertNotEquals(baseline, ApprovalService.hashCanonical(Map.of("a", "2", "z", "10")));
    }

    private static void assertNotEquals(String first, String second) {
        assertFalse(first.equals(second), first + " == " + second);
    }
}
