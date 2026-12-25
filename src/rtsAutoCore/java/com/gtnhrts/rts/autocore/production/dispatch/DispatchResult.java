package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.plan.PlanDeviation;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Either one or more assignments (full stage batches) or one explicit no-assignment result. */
public record DispatchResult(List<Assignment> assignments, String waitingReason, List<PlanDeviation> deviations,
        List<PlanDiagnostic> diagnostics) {
    public DispatchResult {
        assignments = List.copyOf(Objects.requireNonNull(assignments, "assignments"));
        Objects.requireNonNull(waitingReason, "waitingReason");
        deviations = List.copyOf(Objects.requireNonNull(deviations, "deviations"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        if (assignments.isEmpty() && !NoAssignment.REASONS.contains(waitingReason)) {
            throw new IllegalArgumentException("no-assignment result needs a known waitingReason");
        }
        if (!assignments.isEmpty() && !waitingReason.isEmpty()) {
            throw new IllegalArgumentException("assigned result must not also carry waitingReason");
        }
    }

    public boolean assigned() {
        return !assignments.isEmpty();
    }

    public Optional<NoAssignment> noAssignment() {
        return assignments.isEmpty() ? Optional.of(new NoAssignment(waitingReason, diagnostics)) : Optional.empty();
    }
}
