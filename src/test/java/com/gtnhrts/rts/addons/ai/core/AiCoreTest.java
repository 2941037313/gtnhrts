package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import java.util.*;
import org.junit.jupiter.api.Test;

final class AiCoreTest {
    private static AiToolSpec spec(String name, ToolRisk risk) {
        return AiToolSpec.of(name, "ai", risk, Map.of("type", "object"));
    }
    private static ToolCallRequest request(String id, String tool, String target) {
        return new ToolCallRequest(id, "call-" + id, tool, target, 2, "world", Map.of("secretArg", "NEVER_PERSIST_ARG"),
                Map.of("command", "doThing", "count", "2"), "player:alice", "session-1");
    }
    private static ToolRegistry registry() {
        var policy = new PermissionPolicyAssembler().assemble(UUID.fromString("00000000-0000-0000-0000-000000000130"),
                ScopeId.solo("save-a"), Set.of(new ModuleId("core"), new ModuleId("ai"), new ModuleId("exploration")), List.of(), true);
        assertTrue(policy.issues().isEmpty());
        ToolRegistry r = new ToolRegistry(new DefaultPermissionService(policy.policy()));
        assertTrue(r.register(spec("ai.read", ToolRisk.READ_ONLY)));
        assertTrue(r.register(spec("ai.control", ToolRisk.CONTROL)));
        assertTrue(r.register(spec("ai.write", ToolRisk.MUTATING)));
        assertTrue(r.register(spec("ai.destroy", ToolRisk.DESTRUCTIVE)));
        return r;
    }
    @Test void riskRegistryAndReadToolLifecycle() {
        assertFalse(ToolRisk.READ_ONLY.requiresApproval()); assertFalse(ToolRisk.CONTROL.requiresApproval());
        assertTrue(ToolRisk.MUTATING.requiresApproval()); assertTrue(ToolRisk.DESTRUCTIVE.requiresApproval());
        assertThrows(IllegalArgumentException.class, () -> new AiToolSpec("ai.bad", "ai", ToolRisk.READ_ONLY, true, Map.of()));
        ToolRegistry r = registry();
        assertFalse(r.register(null)); assertFalse(r.register(AiToolSpec.of("other.read", "other", ToolRisk.READ_ONLY, Map.of())));
        assertFalse(r.register(AiToolSpec.of("exploration.read", "exploration", ToolRisk.READ_ONLY, Map.of())));
        assertTrue(r.denialCodes().contains("RTS-PERM-002"));
        assertTrue(r.denialCodes().contains("RTS-PERM-001"), "known module without AI_TOOL grant denied");
        assertFalse(r.register(AiToolSpec.of("ai.read", "exploration", ToolRisk.READ_ONLY, Map.of())), "owner namespace mismatch denied");
        assertFalse(r.register(spec("ai.read", ToolRisk.READ_ONLY)));
        assertEquals(4, r.all().size());
        assertTrue(new ToolRegistry().register(spec("ai.read", ToolRisk.READ_ONLY)) == false);
        ToolRegistry denyAll = new ToolRegistry();
        assertFalse(denyAll.register(spec("ai.read", ToolRisk.READ_ONLY)));
        assertTrue(denyAll.denialCodes().contains("RTS-PERM-002"));
        ApprovalService approvals = new ApprovalService(); ToolRequestMachine m = new ToolRequestMachine(r, approvals);
        ToolCallRequest read = request("r1", "ai.read", "world/spawn");
        assertEquals(ToolRequestState.APPROVED, m.request(read)); assertEquals(ToolRequestState.APPROVED, m.request(read));
        assertTrue(m.beginExecute("r1", null, 1).accepted());
        assertEquals(ToolRequestState.EXECUTING, m.state("r1").orElseThrow());
        assertFalse(m.beginExecute("r1", null, 2).accepted());
        ToolRequestMachine.Transition done = m.complete("r1", ToolRequestState.SUCCEEDED, 3);
        assertTrue(done.accepted()); assertEquals(ToolRequestState.SUCCEEDED, done.state());
        assertFalse(m.complete("r1", ToolRequestState.FAILED, 4).accepted(), "late/duplicate receipts dropped");
        assertThrows(IllegalArgumentException.class, () -> m.request(request("bad", "ai.nope", "x")));
    }
    @Test void writeToolsRequireHumanApprovalBoundToEveryFieldAndConsumeOnce() {
        ToolRegistry r = registry(); ApprovalService approvals = new ApprovalService();
        ToolRequestMachine m = new ToolRequestMachine(r, approvals);
        ToolCallRequest w = request("w1", "ai.write", "block:1,2,3");
        assertEquals(ToolRequestState.PENDING, m.requestWithApproval(w, "a1", 1000));
        assertFalse(m.beginExecute("w1", "a1", 10).accepted());
        assertFalse(m.decide("w1", ApprovalDecision.APPROVED, false, 10).accepted(), "model/tool cannot self-approve");
        assertEquals(ToolRequestState.PENDING, m.state("w1").orElseThrow());
        assertFalse(ApprovalService.bind("a1", w, 1000).equals(ApprovalService.bind("a1", request("w1", "ai.write", "block:9,9,9"), 1000)));
        assertTrue(m.decide("w1", ApprovalDecision.APPROVED, true, 20).accepted());
        assertEquals(ToolRequestState.APPROVED, m.state("w1").orElseThrow());
        ToolCallRequest changedQty = new ToolCallRequest(w.requestId(), w.toolCallId(), w.tool(), w.target(), 3, w.scope(), w.args(), w.plan(), w.playerId(), w.sessionId());
        assertEquals("APPROVAL_MISMATCH", approvals.consume("a1", changedQty, 21).code());
        assertEquals("APPROVAL_MISMATCH", approvals.consume("a1", new ToolCallRequest(w.requestId(), w.toolCallId(), w.tool(), "other", 2, w.scope(), w.args(), w.plan(), w.playerId(), w.sessionId()), 21).code());
        assertEquals("APPROVAL_MISMATCH", approvals.consume("a1", new ToolCallRequest(w.requestId(), w.toolCallId(), w.tool(), w.target(), 2, w.scope(), Map.of("secretArg","changed"), w.plan(), w.playerId(), w.sessionId()), 21).code());
        assertTrue(m.beginExecute("w1", "a1", 22).accepted());
        assertEquals(ToolRequestState.EXECUTING, m.state("w1").orElseThrow());
        assertEquals("APPROVAL_REPLAY", approvals.consume("a1", w, 23).code());
        ToolRequestMachine m2 = new ToolRequestMachine(r, new ApprovalService());
        assertThrows(IllegalArgumentException.class, () -> m2.requestWithApproval(request("w2", "ai.write", "x"), null, 100));
        ApprovalService approvals3 = new ApprovalService(); ToolRequestMachine m3 = new ToolRequestMachine(r, approvals3);
        m3.requestWithApproval(request("w3", "ai.write", "x"), "a3", 100);
        assertTrue(m3.decide("w3", ApprovalDecision.APPROVED, true, 50).accepted());
        assertFalse(m3.beginExecute("w3", "a3", 101).accepted()); assertEquals(ToolRequestState.APPROVED, m3.state("w3").orElseThrow());
        m3.requestWithApproval(request("w4", "ai.write", "y"), "a4", 1000);
        assertTrue(m3.decide("w4", ApprovalDecision.DENIED, true, 50).accepted() == false);
        assertEquals(ToolRequestState.DENIED, m3.state("w4").orElseThrow());
        assertFalse(m3.decide("w4", ApprovalDecision.APPROVED, true, 51).accepted());
    }
    @Test void gatewayIsFailClosedAndReceiptsAloneDetermineOutcome() {
        ToolRegistry r = registry(); ApprovalService approvals = new ApprovalService(); ToolRequestMachine m = new ToolRequestMachine(r, approvals);
        ToolGateway missing = new ToolGateway(m, approvals, null);
        m.request(request("r1", "ai.read", "x"));
        assertEquals("GATEWAY_UNAVAILABLE", missing.execute("r1", null, 1).code());
        assertEquals(ToolRequestState.FAILED, m.state("r1").orElseThrow());
        ToolGateway.Receipt[] next = { new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "done") };
        ToolGateway present = new ToolGateway(m, approvals, (req, id) -> next[0]);
        m.request(request("r2", "ai.read", "a")); next[0] = new ToolGateway.Receipt(true, ToolRequestState.EXECUTING, "accepted-202");
        assertEquals(ToolRequestState.UNCERTAIN, present.execute("r2", null, 2).state());
        m.request(request("r3", "ai.control", "b")); next[0] = new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "receipt-1");
        assertEquals(ToolRequestState.SUCCEEDED, present.execute("r3", null, 3).state());
        m.request(request("r4", "ai.read", "c")); next[0] = new ToolGateway.Receipt(false, ToolRequestState.FAILED, "DENIED");
        assertEquals(ToolRequestState.FAILED, present.execute("r4", null, 4).state());
        ToolGateway throwing = new ToolGateway(m, approvals, (req, id) -> { throw new IllegalStateException("timeout"); });
        m.request(request("r5", "ai.read", "d")); assertEquals(ToolRequestState.UNCERTAIN, throwing.execute("r5", null, 5).state());
    }
    @Test void cancellationStopsOnlyUnsubmittedAndNeverHidesSubmittedWork() {
        ToolRequestMachine m = new ToolRequestMachine(registry(), new ApprovalService()); CancelService cancel = new CancelService(m);
        assertTrue(cancel.cancel("missing").isEmpty());
        m.request(request("p1", "ai.read", "a")); CancelReceipt before = cancel.cancel("p1").orElseThrow();
        assertEquals(ToolRequestState.CANCELLED, before.state()); assertTrue(before.cancelRequested()); assertEquals("CANCELLED_UNSUBMITTED", before.code());
        assertEquals("ALREADY_CANCELLED", cancel.cancel("p1").orElseThrow().code());
        assertFalse(m.beginExecute("p1", null, 2).accepted()); assertEquals(ToolRequestState.CANCELLED, m.state("p1").orElseThrow());
        m.request(request("p2", "ai.read", "b")); assertTrue(m.beginExecute("p2", null, 1).accepted());
        CancelReceipt during = cancel.cancel("p2").orElseThrow();
        assertEquals(ToolRequestState.EXECUTING, during.state()); assertTrue(during.cancelRequested()); assertEquals("CANCEL_REQUESTED_EXECUTING", during.code());
        assertEquals(ToolRequestState.EXECUTING, m.state("p2").orElseThrow());
        assertTrue(m.complete("p2", ToolRequestState.SUCCEEDED, 3).accepted());
        assertEquals(ToolRequestState.SUCCEEDED, m.state("p2").orElseThrow()); assertTrue(cancel.cancel("p2").orElseThrow().code().equals("ALREADY_TERMINAL"));
        m.request(request("p3", "ai.read", "c")); assertTrue(m.beginExecute("p3", null, 1).accepted()); assertTrue(m.complete("p3", ToolRequestState.UNCERTAIN, 2).accepted());
        assertFalse(m.beginExecute("p3", null, 3).accepted()); assertFalse(cancel.cancel("p3").orElseThrow().cancelRequested());
    }
    @Test void conversationIsOrderedBoundedAndPartialIsNeverCompleted() {
        ConversationController c = new ConversationController(2);
        assertEquals(ConversationState.IDLE, c.state()); assertTrue(c.beginProvider()); assertTrue(c.startStreaming());
        assertTrue(c.appendPartial("half ")); assertTrue(c.providerInterrupted()); assertTrue(c.partialReply()); assertEquals("half ", c.partialText());
        assertEquals(ConversationState.FAILED, c.state());
        ConversationController ok = new ConversationController(2);
        assertTrue(ok.beginProvider()); assertTrue(ok.startStreaming()); assertTrue(ok.beginToolRound(true));
        assertEquals(ConversationState.WAITING_APPROVAL, ok.state()); assertFalse(ok.toolFinished(true)); assertTrue(ok.toolApproved());
        assertTrue(ok.toolFinished(true)); assertEquals(ConversationState.CALLING_PROVIDER, ok.state()); assertEquals(1, ok.rounds());
        assertTrue(ok.beginProvider()); assertTrue(ok.startStreaming()); assertTrue(ok.beginToolRound(false));
        assertTrue(ok.toolFinished(true)); assertEquals(ConversationState.COMPLETED, ok.state()); assertEquals(2, ok.rounds());
        assertFalse(ok.toolFinished(true)); assertFalse(ok.cancel());
        ConversationController limit = new ConversationController(1); assertTrue(limit.beginProvider()); assertTrue(limit.startStreaming());
        assertTrue(limit.beginToolRound(false)); assertTrue(limit.toolFinished(true)); assertEquals(ConversationState.COMPLETED, limit.state());
        ConversationController cancel = new ConversationController(1); assertTrue(cancel.beginProvider()); assertTrue(cancel.startStreaming()); assertTrue(cancel.appendPartial("saved partial"));
        assertTrue(cancel.cancel()); assertTrue(cancel.cancel()); assertEquals(ConversationState.CANCELLED, cancel.state()); assertEquals("saved partial", cancel.partialText());
        assertFalse(cancel.appendPartial("late"));
    }
    @Test void sanitizedStoreNeverContainsRawArgumentsOrPlan() {
        AiStore store = new AiStore(); ToolCallRequest req = request("s1", "ai.write", "player/Alice Smith!");
        store.save(req, ToolRequestState.PENDING); AiStore.StoredRequest saved = store.find("s1");
        assertEquals(64, saved.argsHash().length()); assertEquals(64, saved.planHash().length());
        assertFalse(store.all().toString().contains("NEVER_PERSIST_ARG")); assertFalse(store.all().toString().contains("doThing"));
        assertFalse(saved.targetRef().contains(" ")); assertFalse(saved.targetRef().contains("!"));
        assertEquals(ApprovalService.hashCanonical(req.args()), saved.argsHash());
        AiConversation conv = AiConversation.idle("c1", 5); assertEquals(ConversationState.IDLE, conv.state()); assertEquals(64, conv.argsDigest().length());
    }
}
