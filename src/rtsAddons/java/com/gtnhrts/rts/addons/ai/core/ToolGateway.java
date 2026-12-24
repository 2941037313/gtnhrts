package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import java.util.Objects;

/** Safe gateway boundary: missing gateway fails closed; submit exceptions without receipts become UNCERTAIN. */
public final class ToolGateway {
    public interface CommandGateway {
        Receipt submit(ToolCallRequest request, String requestId);
    }
    public record Receipt(boolean accepted, ToolRequestState state, String code) {
        public Receipt { code = code == null ? "" : code; }
    }
    private final ToolRequestMachine machine;
    private final CommandGateway gateway;
    private final ApprovalService approvals;
    public ToolGateway(ToolRequestMachine machine, ApprovalService approvals, CommandGateway gateway) {
        this.machine = Objects.requireNonNull(machine, "machine"); this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.gateway = gateway;
    }
    public synchronized ToolRequestMachine.Transition execute(String requestId, String approvalId, long nowMs) {
        ToolRequestMachine.Transition started = machine.beginExecute(requestId, approvalId, nowMs);
        if (!started.accepted()) return started;
        ToolCallRequest request = machine.requestOf(requestId).orElseThrow();
        if (gateway == null) return finish(requestId, ToolRequestState.FAILED, "GATEWAY_UNAVAILABLE");
        Receipt receipt;
        try {
            receipt = gateway.submit(request, requestId);
        } catch (RuntimeException uncertain) {
            return finish(requestId, ToolRequestState.UNCERTAIN, "GATEWAY_OUTCOME_UNKNOWN");
        }
        if (receipt == null) return finish(requestId, ToolRequestState.UNCERTAIN, "GATEWAY_OUTCOME_UNKNOWN");
        if (!receipt.accepted()) return finish(requestId, ToolRequestState.FAILED, receipt.code());
        ToolRequestState reported = receipt.state() == null ? ToolRequestState.UNCERTAIN : receipt.state();
        if (reported != ToolRequestState.SUCCEEDED && reported != ToolRequestState.FAILED && reported != ToolRequestState.UNCERTAIN) {
            reported = ToolRequestState.UNCERTAIN;
        }
        return finish(requestId, reported, receipt.code());
    }
    private ToolRequestMachine.Transition finish(String requestId, ToolRequestState terminal, String code) {
        ToolRequestMachine.Transition done = machine.complete(requestId, terminal, 0L);
        return done.accepted() ? new ToolRequestMachine.Transition(true, code == null ? "" : code, done.state())
                : new ToolRequestMachine.Transition(false, done.code(), done.state());
    }
}
