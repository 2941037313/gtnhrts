package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Assembles the immutable draft without inventing ids, hashes or ShortageProofs. */
final class PlanCoreDraftAssembler {

    private PlanCoreDraftAssembler() {
    }

    static PlanCoreDraft ready(AllocationLedger ledger, List<PlanDiagnostic> diagnostics,
            long nodesVisited, long elapsedMillis) {
        Objects.requireNonNull(ledger, "ledger");
        return new PlanCoreDraft(SearchOutcome.READY, ledger.stages(), ledger.edges(),
                ledger.baseResourcesUsed(), List.of(), diagnostics, nodesVisited, elapsedMillis,
                SearchTerminationEvidence.ready(nodesVisited, elapsedMillis));
    }

    static PlanCoreDraft empty(SearchOutcome outcome, List<FailureEvidence> failures,
            List<PlanDiagnostic> diagnostics, long nodesVisited, long elapsedMillis) {
        return empty(outcome, failures, diagnostics, nodesVisited, elapsedMillis,
                SearchTerminationEvidence.derived(outcome, nodesVisited, elapsedMillis));
    }
    static PlanCoreDraft empty(SearchOutcome outcome, List<FailureEvidence> failures,
            List<PlanDiagnostic> diagnostics, long nodesVisited, long elapsedMillis,
            SearchTerminationEvidence terminal) {
        Objects.requireNonNull(outcome, "outcome");
        if (outcome == SearchOutcome.READY) {
            throw new IllegalArgumentException("READY draft requires a ledger");
        }
        return new PlanCoreDraft(outcome, List.of(), List.of(), Map.of(),
                outcome == SearchOutcome.EXHAUSTED ? failures : List.of(), diagnostics,
                nodesVisited, elapsedMillis, terminal);
    }
}
