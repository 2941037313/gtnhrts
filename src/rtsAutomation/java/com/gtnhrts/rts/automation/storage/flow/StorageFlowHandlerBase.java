package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowDecision;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowObservation;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.FlowTerminal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One registered handler per flow kind. Per-instruction state lives only in
 * InstructionContext.state; decode failures are terminal FAILED, never executed.
 */
public abstract class StorageFlowHandlerBase implements InstructionHandler {
    private final FlowKind flowKind;
    private final StorageFlowOrchestrator.Factory factory;

    protected StorageFlowHandlerBase(FlowKind flowKind, StorageFlowOrchestrator.Factory factory) {
        this.flowKind = Objects.requireNonNull(flowKind, "flowKind");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    @Override
    public final String kind() {
        return flowKind.instructionKind();
    }

    /** Mutable reference only inside InstructionContext.state; never static. */
    static final class Session {
        final StorageFlowOrchestrator orchestrator;
        final FlowRequest request;

        Session(StorageFlowOrchestrator orchestrator, FlowRequest request) {
            this.orchestrator = orchestrator;
            this.request = request;
        }
    }

    @Override
    public final InstructionResult begin(InstructionContext c, Instruction i) {
        if (c == null || i == null) {
            return invalid(c, "invalid-input");
        }
        if (c.state(Session.class) != null) {
            return terminal(c, InstructionStatus.FAILED, "RTS-INT-018", "reused-instruction");
        }
        FlowRequest request;
        try {
            if (!kind().equals(i.kind())) throw new IllegalArgumentException("handler kind mismatch");
            request = FlowArgs.decode(i.args());
            if (request.kind() != flowKind) throw new IllegalArgumentException("flow kind mismatch");
        } catch (RuntimeException invalid) {
            return terminal(c, InstructionStatus.FAILED, "RTS-RES-007", "invalid-args");
        }
        StorageFlowOrchestrator orchestrator;
        FlowDecision decision;
        try {
            orchestrator = Objects.requireNonNull(factory.create(), "orchestrator");
            decision = orchestrator.begin(request, i.taskId(), i.id());
        } catch (RuntimeException unavailable) {
            return terminal(c, InstructionStatus.FAILED, "RTS-INT-016", "begin-unavailable");
        }
        c.state(new Session(orchestrator, request));
        c.reportProgress(new InstructionProgress(0, 1, "rts.automation.storage.flow.progress"));
        return map(c, decision);
    }

    @Override
    public final InstructionResult tick(InstructionContext c) {
        if (c == null) return invalid(null, "invalid-context");
        Session session = c.state(Session.class);
        if (session == null) {
            return terminal(c, InstructionStatus.FAILED, "RTS-INT-007", "session-missing");
        }
        FlowDecision decision;
        try {
            if (c.cancelRequested()) {
                decision = session.orchestrator.cancel("RTS-INT-017", c.tick());
            } else {
                decision = session.orchestrator.tick(c.tick());
            }
        } catch (RuntimeException unavailable) {
            return terminal(c, InstructionStatus.UNCERTAIN, "RTS-RES-017", "tick-unavailable");
        }
        c.reportProgress(new InstructionProgress(decision.kind() == FlowDecision.Kind.DONE ? 1 : 0, 1,
                "rts.automation.storage.flow.progress"));
        return map(c, decision);
    }

    @Override
    public final InstructionResult reconcile(InstructionContext c, Instruction i) {
        if (c == null || i == null) {
            return invalid(c, "invalid-reconcile-input");
        }
        FlowRequest request;
        try {
            if (!kind().equals(i.kind())) throw new IllegalArgumentException("handler kind mismatch");
            request = FlowArgs.decode(i.args());
            if (request.kind() != flowKind) throw new IllegalArgumentException("flow kind mismatch");
        } catch (RuntimeException invalid) {
            return terminal(c, InstructionStatus.UNCERTAIN, "RTS-INT-016", "invalid-reconcile-args");
        }
        try {
            Session existing = c.state(Session.class);
            StorageFlowOrchestrator orchestrator = existing != null && existing.request.equals(request)
                    ? existing.orchestrator : Objects.requireNonNull(factory.create(), "orchestrator");
            FlowObservation observation = orchestrator.observeFresh(c.tick());
            FlowDecision decision = orchestrator.reconcile(request, observation);
            return map(c, decision);
        } catch (RuntimeException unavailable) {
            return terminal(c, InstructionStatus.UNCERTAIN, "RTS-RES-017", "reconcile-unavailable");
        }
    }

    private InstructionResult map(InstructionContext c, FlowDecision decision) {
        if (c == null || decision == null) {
            return invalid(c, "missing-decision");
        }
        if (decision.kind() == FlowDecision.Kind.MOVE) {
            return InstructionResult.running(c.instructionId(), "rts.automation.storage.flow.result.running", c.tick());
        }
        FlowTerminal terminal = decision.terminal();
        InstructionStatus status = switch (terminal) {
            case COMPLETED -> InstructionStatus.COMPLETED;
            case PARTIAL -> InstructionStatus.PARTIAL;
            case FAILED -> InstructionStatus.FAILED;
            case CANCELLED -> InstructionStatus.CANCELLED;
            case UNCERTAIN -> InstructionStatus.UNCERTAIN;
        };
        String code = decision.errorCode();
        if ((status == InstructionStatus.FAILED || status == InstructionStatus.UNCERTAIN)
                && (code == null || code.isBlank())) {
            code = "RTS-RES-017";
        }
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>(decision.evidence());
        if (evidence.isEmpty()) evidence.put("flow.kind", flowKind.name());
        String key = "rts.automation.storage.flow.result." + terminal.name().toLowerCase(java.util.Locale.ROOT);
        return InstructionResult.terminal(c.instructionId(), status, code == null ? "" : code, key, evidence, c.tick());
    }

    private static InstructionResult invalid(InstructionContext c, String reason) {
        if (c == null) return null;
        return terminal(c, InstructionStatus.FAILED, "RTS-INT-016", reason);
    }

    private static InstructionResult terminal(InstructionContext c, InstructionStatus status, String code,
            String reason) {
        if (c == null) return null;
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        evidence.put("reason", reason);
        return InstructionResult.terminal(c.instructionId(), status, code,
                "rts.automation.storage.flow.result." + status.name().toLowerCase(java.util.Locale.ROOT), evidence,
                c.tick());
    }
}
