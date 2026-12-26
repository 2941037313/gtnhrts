package com.gtnhrts.rts.autocore.plan.core;

import java.util.Objects;

/**
 * Explicit search terminal proof boundary. Only EXHAUSTED is exhaustive and may authorize
 * P063 shortage classification; budget/cancel/truncated/unsupported never authorize a proof.
 */
public record SearchTerminationEvidence(
        SearchOutcome outcome,
        SearchTerminationKind kind,
        String code,
        boolean exhaustive,
        boolean failuresAuthoritative,
        long nodesVisited,
        long elapsedMillis) {
    public SearchTerminationEvidence {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(kind, "kind");
        code = code == null ? "" : code;
        if (nodesVisited < 0 || elapsedMillis < 0) throw new IllegalArgumentException("terminal counters");
        if (kind == SearchTerminationKind.UNSPECIFIED) {
            if (exhaustive || failuresAuthoritative) {
                throw new IllegalArgumentException("unspecified terminal cannot authorize failures");
            }
        } else {
            if (outcome == SearchOutcome.TRUNCATED && kind != SearchTerminationKind.TRUNCATED
                    || outcome != SearchOutcome.TRUNCATED && kind == SearchTerminationKind.TRUNCATED) {
                throw new IllegalArgumentException("TRUNCATED outcome/kind mismatch");
            }
            if (exhaustive != (outcome == SearchOutcome.EXHAUSTED)) {
                throw new IllegalArgumentException("only EXHAUSTED is exhaustive");
            }
        }
        if (failuresAuthoritative && (!exhaustive || kind != SearchTerminationKind.EXHAUSTED)) {
            throw new IllegalArgumentException("only exhausted search authorizes shortage failures");
        }
    }
    public static SearchTerminationEvidence ready(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.READY, SearchTerminationKind.READY, "", false, false,
                nodes, elapsed);
    }
    public static SearchTerminationEvidence exhausted(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.EXHAUSTED, SearchTerminationKind.EXHAUSTED, "", true,
                true, nodes, elapsed);
    }
    public static SearchTerminationEvidence budget(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.BUDGET, SearchTerminationKind.BUDGET_EXHAUSTED,
                PlanCoreDiagnostics.BUDGET_EXHAUSTED, false, false, nodes, elapsed);
    }
    public static SearchTerminationEvidence cancelled(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.CANCELLED, SearchTerminationKind.CANCELLED,
                PlanCoreDiagnostics.CANCELLED, false, false, nodes, elapsed);
    }
    public static SearchTerminationEvidence truncated(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.TRUNCATED, SearchTerminationKind.TRUNCATED,
                PlanCoreDiagnostics.BUDGET_EXHAUSTED, false, false, nodes, elapsed);
    }
    public static SearchTerminationEvidence unsupported(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.UNSUPPORTED, SearchTerminationKind.UNSUPPORTED, "",
                false, false, nodes, elapsed);
    }
    public static SearchTerminationEvidence waiting(long nodes, long elapsed) {
        return new SearchTerminationEvidence(SearchOutcome.WAITING_FOR_SELECTION,
                SearchTerminationKind.WAITING_FOR_SELECTION, "", false, false, nodes, elapsed);
    }
    /** Legacy/missing typed evidence: explicitly unspecified, never authoritative. */
    public static SearchTerminationEvidence untyped() {
        return new SearchTerminationEvidence(SearchOutcome.EXHAUSTED, SearchTerminationKind.UNSPECIFIED, "", false,
                false, 0L, 0L);
    }
    public static SearchTerminationEvidence derived(SearchOutcome outcome, long nodes, long elapsed) {
        Objects.requireNonNull(outcome, "outcome");
        return switch (outcome) {
            case READY -> ready(nodes, elapsed);
            case EXHAUSTED -> exhausted(nodes, elapsed);
            case BUDGET -> budget(nodes, elapsed);
            case CANCELLED -> cancelled(nodes, elapsed);
            case TRUNCATED -> truncated(nodes, elapsed);
            case UNSUPPORTED -> unsupported(nodes, elapsed);
            case WAITING_FOR_SELECTION -> waiting(nodes, elapsed);
        };
    }
    public boolean unspecified() { return kind == SearchTerminationKind.UNSPECIFIED; }
}
