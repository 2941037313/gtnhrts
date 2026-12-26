package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stateless pure planning-core entry point. Each call creates its own ledger, guard state and
 * resolver; nothing is read from the world, clock, random source or mutable static state.
 */
public final class PlanCoreSolver {

    public PlanCoreDraft solve(PlanRequest request) {
        return solve(request, PlanCoreHooks.defaults());
    }

    public PlanCoreDraft solve(PlanRequest request, PlanCoreHooks hooks) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(hooks, "hooks");
        Confidence confidence = request.observation().confidence();
        if (confidence != Confidence.CONFIRMED && confidence != Confidence.OBSERVED) {
            PlanDiagnostic diagnostic = PlanCoreDiagnostics.diagnostic(
                    PlanCoreDiagnostics.STOCK_UNKNOWN, PlanSeverity.ERROR, "observation_unknown",
                    request.goal().key().canonical(), Map.of());
            return PlanCoreDraftAssembler.empty(SearchOutcome.UNSUPPORTED, List.of(),
                    List.of(diagnostic), 0L, 0L);
        }
        List<PlanDiagnostic> catalogErrors = new ArrayList<>();
        for (PlanDiagnostic diagnostic : request.catalog().diagnostics()) {
            if (diagnostic.severity() == PlanSeverity.ERROR) {
                catalogErrors.add(diagnostic);
            }
        }
        if (!catalogErrors.isEmpty()) {
            return PlanCoreDraftAssembler.empty(SearchOutcome.UNSUPPORTED, List.of(),
                    catalogErrors, 0L, 0L);
        }
        if (request.policy().mode() == com.gtnhrts.rts.api.plan.PlanMode.MANUAL_TREE
                && !request.policy().pins().containsKey(request.goal().key())) {
            return PlanCoreDraftAssembler.empty(SearchOutcome.WAITING_FOR_SELECTION, List.of(),
                    List.of(), 0L, 0L);
        }

        BatchPlanner batchPlanner = hooks.batchPlanner() != null
                ? hooks.batchPlanner() : new CoreBatchPlanner();
        StagePass stagePass = hooks.stagePass() != null ? hooks.stagePass() : new CoreStagePass();
        RouteOrder routeOrder = hooks.routeOrder() != null
                ? hooks.routeOrder() : new CoreRouteOrder();
        StationSelector stationSelector = hooks.stationSelector() != null
                ? hooks.stationSelector() : StationSelector.defaults();
        SearchGuard guard = hooks.guard() != null
                ? hooks.guard() : new CountingGuard(request.budget());
        guard.reset();

        AllocationLedger ledger = new AllocationLedger(request.confirmedStock());
        int taken = GoalDecomposer.takeConfirmedStock(ledger, request.goal());
        int remaining = GoalDecomposer.remaining(request.goal().amount(), taken);
        if (remaining <= 0) {
            return PlanCoreDraftAssembler.ready(ledger, List.of(), 0L, guard.elapsedMillis());
        }
        NeedResolver resolver = new NeedResolver(request, ledger, batchPlanner, stagePass,
                routeOrder, stationSelector, guard);
        boolean solved = resolver.ensure(request.goal().key(), remaining, 0);
        long nodes = resolver.nodesVisited();
        long elapsed = guard.elapsedMillis();
        if (guard.stopped()) {
            SearchOutcome returned = guard.outcome();
            SearchOutcome outcome = returned == SearchOutcome.CANCELLED ? SearchOutcome.CANCELLED
                    : returned == SearchOutcome.TRUNCATED ? SearchOutcome.TRUNCATED : SearchOutcome.BUDGET;
            String reason = outcome == SearchOutcome.CANCELLED ? "cancelled"
                    : outcome == SearchOutcome.TRUNCATED ? "truncated" : "budget_exhausted";
            String code = outcome == SearchOutcome.CANCELLED
                    ? PlanCoreDiagnostics.CANCELLED : PlanCoreDiagnostics.BUDGET_EXHAUSTED;
            PlanSeverity severity = outcome == SearchOutcome.CANCELLED
                    ? PlanSeverity.WARN : PlanSeverity.ERROR;
            PlanDiagnostic diagnostic = PlanCoreDiagnostics.diagnostic(code, severity, reason,
                    request.goal().key().canonical(), Map.of());
            SearchTerminationEvidence terminal = outcome == SearchOutcome.CANCELLED
                    ? SearchTerminationEvidence.cancelled(nodes, elapsed)
                    : outcome == SearchOutcome.TRUNCATED ? SearchTerminationEvidence.truncated(nodes, elapsed)
                    : SearchTerminationEvidence.budget(nodes, elapsed);
            return PlanCoreDraftAssembler.empty(outcome, List.of(), List.of(diagnostic), nodes, elapsed, terminal);
        }
        if (solved) {
            return PlanCoreDraftAssembler.ready(ledger, resolver.diagnostics(), nodes, elapsed);
        }
        return PlanCoreDraftAssembler.empty(SearchOutcome.EXHAUSTED, resolver.failures(),
                resolver.diagnostics(), nodes, elapsed, SearchTerminationEvidence.exhausted(nodes, elapsed));
    }
}
