package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import java.util.LinkedHashMap;

/** Binds one action kind to the neutral driver; InstructionResult conversion happens only here. */
public final class ActionInstructionHandler implements InstructionHandler {
    private final ActionKind kind;
    private final ActionDriver driver;

    ActionInstructionHandler(ActionKind kind, ActionDriver driver) {
        this.kind = kind;
        this.driver = driver;
    }

    @Override public String kind() { return kind.instructionKind(); }

    @Override
    public InstructionResult begin(InstructionContext c, Instruction i) {
        if (c == null || i == null) return terminal(c, InstructionStatus.FAILED, ActionCodes.INVALID_ARGS,
                evidence("reason", "invalid-input"), 0L);
        if (c.state(ActionContext.class) != null) {
            return terminal(c, InstructionStatus.FAILED, ActionCodes.INT_REUSED_OP,
                    evidence("reason", "duplicate-instruction"), c.tick());
        }
        ActionRequest request;
        try {
            request = ActionInstructionKinds.parse(i);
            if (request.kind() != kind) throw new ActionInstructionKinds.InvalidArgs(ActionCodes.UNSUPPORTED);
        } catch (ActionInstructionKinds.InvalidArgs invalid) {
            return terminal(c, InstructionStatus.FAILED, invalid.code,
                    evidence("reason", invalid.code.equals(ActionCodes.UNSUPPORTED) ? "unknown-kind" : "invalid-args"),
                    c.tick());
        } catch (RuntimeException invalid) {
            return terminal(c, InstructionStatus.FAILED, ActionCodes.INVALID_ARGS,
                    evidence("reason", "invalid-args"), c.tick());
        }
        ActionContext context = new ActionContext(c, i.id(), i.taskId(), request);
        c.state(context);
        try {
            ActionReceipt receipt = driver.begin(context, request);
            c.reportProgress(new InstructionProgress(0, 1, ActionInstructionKinds.messageKey("")));
            return record(c, context, receipt);
        } catch (RuntimeException unavailable) {
            ActionReceipt receipt = driver.failed(context, ActionCodes.UNSUPPORTED, "begin-boundary-error",
                    ActionStatus.REJECTED);
            return record(c, context, receipt);
        }
    }

    @Override
    public InstructionResult tick(InstructionContext c) {
        if (c == null) return terminal((InstructionContext) null, InstructionStatus.FAILED, ActionCodes.INVALID_ARGS,
                evidence("reason", "invalid-context"), 0L);
        ActionContext context = c.state(ActionContext.class);
        if (context == null) {
            return terminal(c, InstructionStatus.FAILED, ActionCodes.INT_STALE,
                    evidence("reason", "action-state-missing"), c.tick());
        }
        InstructionResult previous = context.attachment("lastResult", InstructionResult.class).orElse(null);
        if (previous != null && previous.status().isTerminal()) return previous;
        try {
            ActionReceipt receipt = driver.tick(context);
            return record(c, context, receipt);
        } catch (RuntimeException unavailable) {
            ActionReceipt receipt = driver.failed(context, ActionCodes.UNSUPPORTED, "tick-boundary-error",
                    ActionStatus.REJECTED);
            return record(c, context, receipt);
        }
    }

    @Override
    public InstructionResult reconcile(InstructionContext c, Instruction i) {
        if (c == null || i == null) return terminal(c, InstructionStatus.UNCERTAIN, ActionCodes.UNCONFIRMED,
                evidence("reconcile", "invalid-input", "replay", "forbidden"), 0L);
        if (c.state(ActionContext.class) == null) {
            // A fresh recovery context has no live session/handle; still parse strictly and only read.
            try {
                ActionRequest request = ActionInstructionKinds.parse(i);
                if (request.kind() != kind) throw new ActionInstructionKinds.InvalidArgs(ActionCodes.UNSUPPORTED);
                ActionContext recovery = new ActionContext(c, i.id(), i.taskId(), request);
                ActionReceipt receipt = driver.reconcile(recovery, request);
                return terminal(c, resultStatus(receipt), receipt.code(),
                        receipt.evidence().entries(), receipt.observedAtTick());
            } catch (ActionInstructionKinds.InvalidArgs invalid) {
                return terminal(c, InstructionStatus.UNCERTAIN, ActionCodes.UNCONFIRMED,
                        evidence("reconcile", "invalid-args", "replay", "forbidden"), c.tick());
            } catch (RuntimeException unavailable) {
                return terminal(c, InstructionStatus.UNCERTAIN, ActionCodes.UNCONFIRMED,
                        evidence("reconcile", "read-only-failed", "replay", "forbidden"), c.tick());
            }
        }
        ActionContext context = c.state(ActionContext.class);
        try {
            ActionReceipt receipt = driver.reconcile(context, context.request());
            return terminal(c, resultStatus(receipt), receipt.code(), receipt.evidence().entries(),
                    receipt.observedAtTick());
        } catch (RuntimeException unavailable) {
            return terminal(c, InstructionStatus.UNCERTAIN, ActionCodes.UNCONFIRMED,
                    ActionRecovery.merge(context, "reconcile", "read-only-failed", "replay", "forbidden").entries(),
                    c.tick());
        }
    }

    private InstructionResult record(InstructionContext c, ActionContext context, ActionReceipt receipt) {
        context.attach("lastReceipt", receipt);
        InstructionResult result = map(c.instructionId(), context, receipt, c.tick());
        context.attach("lastResult", result);
        return result;
    }

    private static InstructionResult map(com.gtnhrts.rts.api.core.InstructionId id, ActionContext context,
            ActionReceipt receipt, long tick) {
        InstructionStatus status = resultStatus(receipt);
        long observed = receipt.observedAtTick();
        if (status == InstructionStatus.RUN) {
            return InstructionResult.running(id, ActionInstructionKinds.messageKey(receipt.code()), observed);
        }
        return terminal(id, status, receipt.code(), receipt.evidence().entries(), observed);
    }

    private static InstructionStatus resultStatus(ActionReceipt receipt) {
        return switch (receipt.status()) {
            case ACCEPTED -> InstructionStatus.COMPLETED;
            case PARTIAL -> InstructionStatus.PARTIAL;
            case REJECTED -> InstructionStatus.FAILED;
            case TIMEOUT, UNKNOWN -> InstructionStatus.UNCERTAIN;
            case NOT_SENT -> receipt.code().isEmpty() ? InstructionStatus.RUN
                    : (receipt.code().equals(ActionCodes.INT_CANCELLED)
                    || receipt.code().equals(ActionCodes.INT_YIELDED)
                    || receipt.code().equals(ActionCodes.INT_OWNERSHIP)
                    ? InstructionStatus.CANCELLED : InstructionStatus.FAILED);
            case SENT -> receipt.code().isEmpty() ? InstructionStatus.RUN : InstructionStatus.UNCERTAIN;
        };
    }

    private static InstructionResult terminal(com.gtnhrts.rts.api.core.InstructionId id, InstructionStatus status,
            String code, java.util.Map<String, String> evidence, long tick) {
        String key = code == null || code.isEmpty() ? "" : ActionInstructionKinds.messageKey(code);
        return InstructionResult.terminal(id, status, code == null ? "" : code, key, evidence, tick);
    }

    private static InstructionResult terminal(InstructionContext c, InstructionStatus status, String code,
            java.util.Map<String, String> evidence, long tick) {
        return terminal(c == null ? null : c.instructionId(), status, code, evidence, tick);
    }

    private static java.util.Map<String, String> evidence(String... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }
}
