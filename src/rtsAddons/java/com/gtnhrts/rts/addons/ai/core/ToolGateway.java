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
    private final ToolCircuitBreaker breaker;
    public ToolGateway(ToolRequestMachine machine, ApprovalService approvals, CommandGateway gateway) {
        this(machine, approvals, gateway, null);
    }
    public ToolGateway(ToolRequestMachine machine, ApprovalService approvals, CommandGateway gateway, ToolCircuitBreaker breaker) {
        this.machine = Objects.requireNonNull(machine, "machine"); this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.gateway = gateway; this.breaker = breaker;
    }
    public synchronized ToolRequestMachine.Transition execute(String requestId, String approvalId, long nowMs) {
        ToolCallRequest request = machine.requestOf(requestId).orElse(null);
        if (request == null) return machine.beginExecute(requestId, approvalId, nowMs);
        if (breaker != null && !breaker.allow(request.tool())) {
            return new ToolRequestMachine.Transition(false, "CIRCUIT_OPEN", machine.state(requestId).orElse(null));
        }
        ToolRequestMachine.Transition started = machine.beginExecute(requestId, approvalId, nowMs);
        if (!started.accepted()) return started;
        if (gateway == null) return finish(requestId, ToolRequestState.FAILED, "GATEWAY_UNAVAILABLE");
        Receipt receipt;
        try {
            receipt = gateway.submit(request, requestId);
        } catch (RuntimeException uncertain) {
            if (breaker != null) breaker.recordFailure(request.tool());
            return finish(requestId, ToolRequestState.UNCERTAIN, "GATEWAY_OUTCOME_UNKNOWN");
        }
        if (receipt == null) { if (breaker != null) breaker.recordFailure(request.tool()); return finish(requestId, ToolRequestState.UNCERTAIN, "GATEWAY_OUTCOME_UNKNOWN"); }
        if (!receipt.accepted()) { if (breaker != null) breaker.recordFailure(request.tool()); return finish(requestId, ToolRequestState.FAILED, receipt.code()); }
        ToolRequestState reported = receipt.state() == null ? ToolRequestState.UNCERTAIN : receipt.state();
        if (reported != ToolRequestState.SUCCEEDED && reported != ToolRequestState.FAILED && reported != ToolRequestState.UNCERTAIN) {
            reported = ToolRequestState.UNCERTAIN;
        }
        if (breaker != null) { if (reported == ToolRequestState.SUCCEEDED) breaker.recordSuccess(request.tool()); else breaker.recordFailure(request.tool()); }
        return finish(requestId, reported, receipt.code());
    }
    private ToolRequestMachine.Transition finish(String requestId, ToolRequestState terminal, String code) {
        ToolRequestMachine.Transition done = machine.complete(requestId, terminal, 0L);
        return done.accepted() ? new ToolRequestMachine.Transition(true, code == null ? "" : code, done.state())
                : new ToolRequestMachine.Transition(false, done.code(), done.state());
    }
}
