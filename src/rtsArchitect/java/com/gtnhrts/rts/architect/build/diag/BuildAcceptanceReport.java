package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.build.FormationState;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Read-only acceptance result; placement completion or projection DONE never sets accepted. */
public record BuildAcceptanceReport(String planId, String planHash, long worldRevision, long observedAtTick,
        long checkedAtTick, Outcome outcome, boolean accepted, BuildProgress progress,
        Optional<FormationState> formation, List<BuildFinding> findings, BuildReportEvidence evidence) {
    public enum Outcome { ACCEPTED, INCOMPLETE, UNKNOWN, STALE, BLOCKED }
    public BuildAcceptanceReport {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(planHash, "planHash");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(formation, "formation");
        Objects.requireNonNull(evidence, "evidence");
        findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        if (accepted != (outcome == Outcome.ACCEPTED) || worldRevision < 0 || observedAtTick < 0 || checkedAtTick < 0) {
            throw new IllegalArgumentException("acceptance state/revision mismatch");
        }
    }
}
