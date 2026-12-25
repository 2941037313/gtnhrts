package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.ai.core.ApprovalService;
import com.gtnhrts.rts.addons.ai.core.CancelService;
import com.gtnhrts.rts.addons.ai.core.ToolGateway;
import com.gtnhrts.rts.addons.ai.core.ToolRegistry;
import com.gtnhrts.rts.addons.ai.core.ToolRequestMachine;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.ai.AiToolSpec;
import com.gtnhrts.rts.api.ext.ai.ApprovalDecision;
import com.gtnhrts.rts.api.ext.ai.CancelReceipt;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P150 cancellation semantics: only not-yet-submitted work is cancelled; an EXECUTING request
 * only gets a cancel flag/UNCERTAIN reconciliation state and never triggers a second command.
 */
final class AiCancelSecurityTest {

    private static final class Harness {
        final ApprovalService approvals = new ApprovalService();
        final ToolRegistry registry;
        final ToolRequestMachine machine;
        final CancelService cancel;
        final int[] commands = {0};
        final ToolGateway gateway;

        Harness() {
            var assembly = new PermissionPolicyAssembler().assemble(
                    UUID.fromString("00000000-0000-0000-0000-000000000151"), ScopeId.solo("audit-cancel"),
                    Set.of(new ModuleId("core"), new ModuleId("ai")), List.of(), true);
            registry = new ToolRegistry(new DefaultPermissionService(assembly.policy()));
            for (String name : List.of("ai.read", "ai.control", "ai.write", "ai.destroy")) {
                ToolRisk risk = name.equals("ai.write") ? ToolRisk.MUTATING
                        : name.equals("ai.destroy") ? ToolRisk.DESTRUCTIVE
                        : name.equals("ai.control") ? ToolRisk.CONTROL : ToolRisk.READ_ONLY;
                assertTrue(registry.register(AiToolSpec.of(name, "ai", risk, Map.of())));
            }
            machine = new ToolRequestMachine(registry, approvals);
            cancel = new CancelService(machine);
            gateway = new ToolGateway(machine, approvals, (req, requestId) -> {
                commands[0]++;
                return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "fake-receipt");
            });
        }
    }

    private static ToolCallRequest write(String id) {
        return new ToolCallRequest(id, "call-" + id, "ai.write", "target:block", 1L, "scope:world",
                Map.of("mode", "place"), Map.of("cmd", "build"), "player:alice", "session-1");
    }

    private static ToolCallRequest read(String id) {
        return new ToolCallRequest(id, "call-" + id, "ai.read", "target:block", 1L, "scope:world",
                Map.of("query", "status"), Map.of(), "player:alice", "session-1");
    }

    @Test
    void pendingWriteCancelIsTerminalAndLateApprovalOrGatewayCannotExecute() {
        Harness h = new Harness();
        ToolCallRequest req = write("cancel-pending-1");
        String approvalId = "ap-cancel-pending-1";
        assertEquals(ToolRequestState.PENDING, h.machine.requestWithApproval(req, approvalId, 10_000L));
        CancelReceipt receipt = h.cancel.cancel(req.requestId()).orElseThrow();
        assertEquals(ToolRequestState.CANCELLED, receipt.state());
        assertTrue(receipt.cancelRequested());
        assertEquals("CANCELLED_UNSUBMITTED", receipt.code());
        assertEquals(0, h.commands[0]);

        CancelReceipt again = h.cancel.cancel(req.requestId()).orElseThrow();
        assertEquals(ToolRequestState.CANCELLED, again.state());
        assertTrue(again.cancelRequested());
        assertEquals("ALREADY_CANCELLED", again.code());
        ToolRequestMachine.Transition late = h.machine.decide(req.requestId(), ApprovalDecision.APPROVED, true, 1_000L);
        assertFalse(late.accepted());
        assertEquals(ToolRequestState.CANCELLED, late.state());
        ToolRequestMachine.Transition execute = h.gateway.execute(req.requestId(), approvalId, 1_000L);
        assertFalse(execute.accepted());
        assertEquals(ToolRequestState.CANCELLED, h.machine.state(req.requestId()).orElseThrow());
        assertEquals(0, h.commands[0]);
        assertTrue(h.cancel.cancel("missing-request").isEmpty());
    }

    @Test
    void approvedButUnsubmittedWorkCancelsWhileExecutingWorkOnlyFlagsAndStaysHonest() {
        Harness h = new Harness();
        ToolCallRequest read = read("cancel-approved-read");
        assertEquals(ToolRequestState.APPROVED, h.machine.request(read));
        CancelReceipt cancelled = h.cancel.cancel(read.requestId()).orElseThrow();
        assertEquals(ToolRequestState.CANCELLED, cancelled.state());
        assertTrue(cancelled.cancelRequested());
        assertFalse(h.gateway.execute(read.requestId(), null, 1_000L).accepted());
        assertEquals(0, h.commands[0]);

        ToolCallRequest executing = read("cancel-executing-read");
        assertEquals(ToolRequestState.APPROVED, h.machine.request(executing));
        ToolRequestMachine.Transition began = h.machine.beginExecute(executing.requestId(), null, 1_000L);
        assertTrue(began.accepted());
        assertEquals(ToolRequestState.EXECUTING, began.state());
        CancelReceipt flag = h.cancel.cancel(executing.requestId()).orElseThrow();
        assertEquals(ToolRequestState.EXECUTING, flag.state(), "already-sent work is not falsely reported cancelled");
        assertTrue(flag.cancelRequested());
        assertEquals("CANCEL_REQUESTED_EXECUTING", flag.code());
        assertEquals(0, h.commands[0]);
        // The state machine refuses a second submit/execute while EXECUTING; only a receipt may finish it.
        ToolRequestMachine.Transition duplicate = h.gateway.execute(executing.requestId(), null, 1_001L);
        assertFalse(duplicate.accepted());
        assertEquals(0, h.commands[0]);
        ToolRequestMachine.Transition done = h.machine.complete(executing.requestId(),
                ToolRequestState.UNCERTAIN, 1_002L);
        assertTrue(done.accepted());
        assertEquals(ToolRequestState.UNCERTAIN, done.state());
        CancelReceipt terminal = h.cancel.cancel(executing.requestId()).orElseThrow();
        assertEquals(ToolRequestState.UNCERTAIN, terminal.state());
        assertFalse(terminal.cancelRequested());
        assertEquals("ALREADY_TERMINAL", terminal.code());
        assertEquals(0, h.commands[0]);
    }

    @Test
    void moduleStopCancelsUnsubmittedAndMarksSubmittedUncertainWithoutNewCommands() {
        Harness h = new Harness();
        ToolCallRequest pending = write("cancel-module-pending");
        String pendingApproval = "ap-cancel-module-pending";
        h.machine.requestWithApproval(pending, pendingApproval, 10_000L);
        ToolCallRequest approved = write("cancel-module-approved");
        String approvedApproval = "ap-cancel-module-approved";
        h.machine.requestWithApproval(approved, approvedApproval, 10_000L);
        assertTrue(h.machine.decide(approved.requestId(), ApprovalDecision.APPROVED, true, 1_000L).accepted());
        ToolCallRequest executing = read("cancel-module-executing");
        h.machine.request(executing);
        h.machine.beginExecute(executing.requestId(), null, 1_000L);
        ToolCallRequest finished = read("cancel-module-finished");
        h.machine.request(finished);
        h.machine.beginExecute(finished.requestId(), null, 1_000L);
        h.machine.complete(finished.requestId(), ToolRequestState.SUCCEEDED, 1_001L);

        Map<String, ToolRequestState> states = h.machine.setModuleEnabled(false);
        assertEquals(ToolRequestState.CANCELLED, states.get(pending.requestId()));
        assertEquals(ToolRequestState.CANCELLED, states.get(approved.requestId()));
        assertEquals(ToolRequestState.UNCERTAIN, states.get(executing.requestId()));
        assertEquals(ToolRequestState.SUCCEEDED, states.get(finished.requestId()));
        assertFalse(h.machine.moduleEnabled());
        assertFalse(h.machine.decide(approved.requestId(), ApprovalDecision.APPROVED, true, 1_002L).accepted());
        assertFalse(h.gateway.execute(approved.requestId(), approvedApproval, 1_002L).accepted());
        assertFalse(h.gateway.execute(executing.requestId(), null, 1_002L).accepted());
        assertEquals(0, h.commands[0]);
        // While disabled new work is refused as CANCELLED without registering a runnable request.
        ToolCallRequest whileDisabled = read("cancel-module-new");
        assertEquals(ToolRequestState.CANCELLED, h.machine.request(whileDisabled));
        assertFalse(h.gateway.execute(whileDisabled.requestId(), null, 1_003L).accepted());
        assertEquals(0, h.commands[0]);
        // Re-enabling does not resurrect cancelled/uncertain records.
        h.machine.setModuleEnabled(true);
        assertEquals(ToolRequestState.CANCELLED, h.machine.state(pending.requestId()).orElseThrow());
        assertEquals(ToolRequestState.CANCELLED, h.machine.state(approved.requestId()).orElseThrow());
        assertEquals(ToolRequestState.UNCERTAIN, h.machine.state(executing.requestId()).orElseThrow());
        assertEquals(ToolRequestState.SUCCEEDED, h.machine.state(finished.requestId()).orElseThrow());
        assertEquals(0, h.commands[0]);
    }
}
