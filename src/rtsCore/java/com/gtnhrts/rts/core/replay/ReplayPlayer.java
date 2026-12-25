package com.gtnhrts.rts.core.replay;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure read-only player: folds recorded metadata into deterministic outcomes; never executes world actions. */
public final class ReplayPlayer {
    private static final java.util.Set<String> VALID_KINDS = java.util.Set.of("task", "instruction", "queue", "control", "module", "plan", "build", "storage", "async",
            "receipt", "window", "diagnostic", "network", "cancel");
    public record Step(long seq, long tick, String kind, String target, String outcome, String state) {}
    public record Result(String traceDigest, String scenarioId, List<Step> steps, String resultDigest, int injected) {
        public Result { steps = List.copyOf(steps); }
    }
    private static final class Budget { final FaultSpec spec; int used; Budget(FaultSpec s) { spec = s; } }
    public Result replay(ReplayTrace trace, ReplayPlan plan) {
        if (trace == null || plan == null) throw new IllegalArgumentException("RTS-REPLAY-MISSING");
        List<Budget> budgets = new ArrayList<>();
        for (FaultSpec spec : plan.faults()) budgets.add(new Budget(spec));
        Map<String, String> states = new LinkedHashMap<>();
        List<Step> steps = new ArrayList<>();
        int injected = 0;
        for (ReplayEvent event : trace.events()) {
            if (!VALID_KINDS.contains(event.kind())) throw new IllegalArgumentException("RTS-REPLAY-UNKNOWN-EVENT:" + event.kind());
            String previous = states.getOrDefault(event.target(), "NONE");
            FaultKind fault = null;
            for (Budget b : budgets) {
                if (b.used >= b.spec.count() || b.spec.atTick() != event.tick()) continue;
                if (!b.spec.target().equals("*") && !b.spec.target().equals(event.target())) continue;
                fault = b.spec.kind(); b.used++; injected++; break;
            }
            String outcome, state;
            if (fault != null) {
                outcome = outcomeForFault(fault);
                state = stateForFault(fault, previous);
            } else {
                String[] normal = normal(event, previous);
                outcome = normal[0]; state = normal[1];
            }
            states.put(event.target(), state);
            steps.add(new Step(event.seq(), event.tick(), event.kind(), event.target(), outcome, state));
        }
        String digest = ImportCodec.sha256(fingerprint(trace, plan, steps).getBytes(StandardCharsets.UTF_8));
        return new Result(trace.traceDigest(), plan.scenarioId(), steps, digest, injected);
    }
    private static String outcomeForFault(FaultKind k) {
        return switch (k) {
            case FILE_WRITE_FAILURE, DISK_FULL -> "ROLLED_BACK";
            case READ_CORRUPTION -> "REJECTED_CORRUPTION";
            case WINDOW_DELAY -> "DELAYED_NO_ACTION"; case WINDOW_REJECT -> "REJECTED_WINDOW";
            case WRONG_WINDOW, WINDOW_REUSE -> "NEEDS_ATTENTION"; case CURSOR_CHANGE -> "CURSOR_MISMATCH";
            case CONTAINER_PARTIAL, UNCONFIRMED -> "UNCERTAIN"; case NETWORK_TIMEOUT, NETWORK_DISCONNECT -> "UNCERTAIN";
            case CANCEL -> "CANCEL_REQUESTED_OR_CANCELLED"; case EMERGENCY_STOP -> "STOPPED_WITHOUT_REPLAY";
            case MISSING_MODULE, VERSION_MISMATCH -> "REFUSED";
        };
    }
    private static String stateForFault(FaultKind k, String previous) {
        boolean terminal = List.of("SUCCEEDED", "FAILED", "UNCERTAIN", "CANCELLED", "DENIED").contains(previous);
        return switch (k) {
            case FILE_WRITE_FAILURE, DISK_FULL, READ_CORRUPTION, WINDOW_DELAY, WINDOW_REJECT,
                    MISSING_MODULE, VERSION_MISMATCH -> previous;
            case WRONG_WINDOW, WINDOW_REUSE, CURSOR_CHANGE, CONTAINER_PARTIAL, UNCONFIRMED -> "NEEDS_ATTENTION";
            case NETWORK_TIMEOUT, NETWORK_DISCONNECT -> terminal ? previous : "UNCERTAIN";
            case CANCEL -> previous.equals("EXECUTING") ? "CANCEL_REQUESTED" : (terminal ? previous : "CANCELLED");
            case EMERGENCY_STOP -> previous.equals("EXECUTING") ? "UNCERTAIN" : (terminal ? previous : "CANCELLED");
        };
    }
    private static String[] normal(ReplayEvent e, String previous) {
        switch (e.kind()) {
            case "task", "instruction":
                if (List.of("SUCCEEDED", "FAILED", "UNCERTAIN", "CANCELLED", "DENIED").contains(previous)) return new String[]{"IGNORED_TERMINAL", previous};
                return new String[]{"ACCEPTED" + (e.redactedFields().containsKey("operationKey") ? ":" + e.redactedFields().get("operationKey") : ""), "PENDING"};
            case "receipt": {
                if (!previous.equals("EXECUTING") && !previous.equals("PENDING")) return new String[]{"LATE_RECEIPT_DROPPED", previous};
                String status = e.redactedFields().getOrDefault("status", "UNCERTAIN");
                if (!List.of("SUCCEEDED", "FAILED", "UNCERTAIN").contains(status)) status = "UNCERTAIN";
                return new String[]{"RECEIPT_RECORDED", status};
            }
            case "cancel":
                if (previous.equals("PENDING") || previous.equals("APPROVED")) return new String[]{"CANCELLED_UNSUBMITTED", "CANCELLED"};
                if (previous.equals("EXECUTING")) return new String[]{"CANCEL_REQUESTED", "CANCEL_REQUESTED"};
                return new String[]{"NOOP_TERMINAL", previous};
            default: return new String[]{"OBSERVED", previous};
        }
    }
    private static String fingerprint(ReplayTrace trace, ReplayPlan plan, List<Step> steps) {
        StringBuilder b = new StringBuilder(trace.traceDigest()).append('|').append(plan.scenarioId()).append('|').append(plan.seed());
        for (Step s : steps) b.append('|').append(s.seq()).append(':').append(s.tick()).append(':').append(s.outcome()).append(':').append(s.state());
        return b.toString();
    }
}
