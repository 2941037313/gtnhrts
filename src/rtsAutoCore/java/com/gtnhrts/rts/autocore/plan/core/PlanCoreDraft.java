package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Immutable core result before P061/P063/P064 attach ids, hashes and ShortageProofs. */
public record PlanCoreDraft(
        SearchOutcome outcome,
        List<PlanStage> stages,
        List<PlanEdge> edges,
        Map<ResourceKey, Integer> baseResourcesUsed,
        List<FailureEvidence> failures,
        List<PlanDiagnostic> diagnostics,
        long nodesVisited,
        long elapsedMillis,
        SearchTerminationEvidence terminal) {
    /** Backward-compatible original constructor: terminal typed conservatively from outcome. */
    public PlanCoreDraft(SearchOutcome outcome, List<PlanStage> stages, List<PlanEdge> edges,
            Map<ResourceKey, Integer> baseResourcesUsed, List<FailureEvidence> failures,
            List<PlanDiagnostic> diagnostics, long nodesVisited, long elapsedMillis) {
        this(outcome, stages, edges, baseResourcesUsed, failures, diagnostics, nodesVisited, elapsedMillis,
                SearchTerminationEvidence.derived(outcome, nodesVisited, elapsedMillis));
    }

    private static final Comparator<FailureEvidence> FAILURE_ORDER = Comparator
            .comparingInt(FailureEvidence::depth).reversed()
            .thenComparing(f -> f.resource().canonical())
            .thenComparingInt(f -> firstReasonOrdinal(f.routeRejects()))
            .thenComparing(Comparator.comparingInt(FailureEvidence::required).reversed())
            .thenComparingInt(FailureEvidence::available)
            .thenComparingInt(FailureEvidence::stageIndex);

    public PlanCoreDraft {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(stages, "stages");
        Objects.requireNonNull(edges, "edges");
        Objects.requireNonNull(baseResourcesUsed, "baseResourcesUsed");
        Objects.requireNonNull(failures, "failures");
        Objects.requireNonNull(diagnostics, "diagnostics");
        Objects.requireNonNull(terminal, "terminal");
        if (terminal.outcome() != outcome) {
            throw new IllegalArgumentException("terminal outcome must match draft outcome");
        }
        if (nodesVisited < 0 || elapsedMillis < 0) {
            throw new IllegalArgumentException("nodesVisited/elapsedMillis must be >= 0");
        }
        List<PlanStage> stageCopy = new ArrayList<>();
        for (PlanStage stage : stages) {
            stageCopy.add(Objects.requireNonNull(stage, "stage"));
        }
        stageCopy.sort(Comparator.comparingInt(PlanStage::index));
        for (int i = 0; i < stageCopy.size(); i++) {
            if (stageCopy.get(i).index() != i) {
                throw new IllegalArgumentException("stage indexes must be contiguous from zero");
            }
        }
        List<PlanEdge> edgeCopy = EdgeBuilder.normalize(edges);
        Map<ResourceKey, Integer> base = copyBase(baseResourcesUsed);
        List<FailureEvidence> failureCopy = new ArrayList<>();
        for (FailureEvidence failure : failures) {
            failureCopy.add(Objects.requireNonNull(failure, "failure"));
        }
        failureCopy.sort(FAILURE_ORDER);
        for (int i = 0; i < failureCopy.size(); i++) {
            failureCopy.set(i, failureCopy.get(i).withTerminal(terminal));
        }
        List<PlanDiagnostic> diagnosticCopy = PlanCoreDiagnostics.distinctSorted(diagnostics);
        if (outcome == SearchOutcome.READY) {
            if (!failures.isEmpty() || !failureCopy.isEmpty()) {
                throw new IllegalArgumentException("READY draft must not carry shortage failures");
            }
        } else {
            if (!stageCopy.isEmpty() || !edgeCopy.isEmpty() || !base.isEmpty()) {
                throw new IllegalArgumentException("non-READY draft must not carry a partial plan");
            }
            if (!failureCopy.isEmpty() && outcome != SearchOutcome.EXHAUSTED) {
                throw new IllegalArgumentException("only EXHAUSTED draft may carry failure evidence");
            }
            if (outcome != SearchOutcome.EXHAUSTED && !failureCopy.isEmpty()) {
                throw new IllegalArgumentException("non-EXHAUSTED draft must not carry failures");
            }
        }
        stages = Collections.unmodifiableList(stageCopy);
        edges = edgeCopy;
        baseResourcesUsed = base;
        failures = Collections.unmodifiableList(failureCopy);
        diagnostics = diagnosticCopy;
        if (outcome == SearchOutcome.EXHAUSTED && !terminal.failuresAuthoritative()) {
            throw new IllegalArgumentException("EXHAUSTED terminal must authorize failure evidence");
        }
        if (outcome != SearchOutcome.EXHAUSTED && !failureCopy.isEmpty()) {
            throw new IllegalArgumentException("only EXHAUSTED may carry failure evidence");
        }
    }

    public boolean ready() {
        return outcome == SearchOutcome.READY;
    }

    private static int firstReasonOrdinal(List<RouteRejectionReason> reasons) {
        return reasons.isEmpty() ? -1 : reasons.get(0).ordinal();
    }

    private static Map<ResourceKey, Integer> copyBase(Map<ResourceKey, Integer> source) {
        TreeMap<String, ResourceKey> order = new TreeMap<>();
        for (ResourceKey key : source.keySet()) {
            order.put(Objects.requireNonNull(key, "resource key").canonical(), key);
        }
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (ResourceKey key : order.values()) {
            Integer amount = Objects.requireNonNull(source.get(key), "base amount");
            if (amount < 0) {
                throw new IllegalArgumentException("base resources must be >= 0");
            }
            if (amount > 0) {
                copy.put(key, amount);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
