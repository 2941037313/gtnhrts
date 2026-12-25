package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Explicit no-assignment outcome; never a silently fabricated station or empty success. */
public record NoAssignment(String waitingReason, List<PlanDiagnostic> diagnostics) {
    public static final Set<String> REASONS = Set.of("WAIT_OCCUPIED", "WAIT_PORT", "NEED_REPLAN", "BLOCKED", "BUDGET",
            "CANCELLED");

    public NoAssignment {
        if (waitingReason == null || !REASONS.contains(waitingReason)) {
            throw new IllegalArgumentException("unknown no-assignment reason");
        }
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public boolean replan() {
        return waitingReason.equals("NEED_REPLAN") || waitingReason.equals("BLOCKED")
                || waitingReason.equals("BUDGET");
    }
}
