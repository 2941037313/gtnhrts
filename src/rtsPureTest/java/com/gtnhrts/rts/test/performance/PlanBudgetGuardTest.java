package com.gtnhrts.rts.test.performance;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.autocore.plan.budget.*;
import com.gtnhrts.rts.core.runtime.Clock;
import org.junit.jupiter.api.Test;

/** P142 deterministic node/depth/candidate/alternative budget assertions. */
final class PlanBudgetGuardTest {
    private static Clock clock() {
        return new Clock() {
            @Override public long epochMillis() { return 0L; }
            @Override public long monotonicNanos() { return 0L; }
        };
    }
    @Test
    void depthLimitDoesNotConsumeBeyondNodesAndTerminalOutcomeStaysFrozen() {
        PlanBudgetGuard guard = PlanBudgetGuard.start(new PlanBudget(2, 100, 1000L, 10, 10, 10), clock(), CancelToken.none());
        guard.beginNode(0, "d0");
        guard.beginNode(2, "d2");
        guard.beginNode(3, "d3-too-deep");
        assertEquals(BudgetOutcome.DEPTH_EXHAUSTED, guard.outcome());
        long nodes = guard.snapshot().nodesVisited();
        guard.reset();
        assertEquals(BudgetOutcome.CONTINUE, guard.outcome());
        assertEquals(0L, guard.snapshot().nodesVisited());
        guard.beginNode(2, "fresh");
        assertEquals(1L, guard.snapshot().nodesVisited());
        assertEquals(3L, nodes);
    }
    @Test
    void candidateStageAndAlternativeBoundsFailWithoutPartialCounts() {
        PlanBudgetGuard guard = PlanBudgetGuard.start(new PlanBudget(4, 100, 1000L, 3, 2, 1), clock(), CancelToken.none());
        guard.checkStages(4);
        assertEquals(BudgetOutcome.STAGES_EXHAUSTED, guard.outcome());
        assertEquals(4, guard.snapshot().stagesBuilt());
        PlanBudgetGuard candidate = PlanBudgetGuard.start(new PlanBudget(4, 100, 1000L, 3, 2, 1), clock(), CancelToken.none());
        candidate.checkCandidates(3);
        assertEquals(BudgetOutcome.CANDIDATES_EXHAUSTED, candidate.outcome());
        PlanBudgetGuard alternative = PlanBudgetGuard.start(new PlanBudget(4, 100, 1000L, 3, 2, 1), clock(), CancelToken.none());
        alternative.checkAlternatives(2);
        assertEquals(BudgetOutcome.ALTERNATIVES_EXHAUSTED, alternative.outcome());
        assertEquals(0, alternative.snapshot().candidates());
    }
    @Test
    void zeroNodeBudgetReportsExhaustedNotShortageOrException() {
        PlanBudgetGuard guard = PlanBudgetGuard.start(new PlanBudget(4, 0, 1000L, 3, 2, 1), clock(), CancelToken.none());
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, guard.outcome());
        assertTrue(guard.terminal());
        assertEquals(0L, guard.snapshot().nodesVisited());
    }
    @Test
    void cancelledGuardTakesPriorityAtStartAndNeverConsumes() {
        PlanBudgetGuard guard = PlanBudgetGuard.start(PlanBudget.standard(), clock(), () -> true);
        assertEquals(BudgetOutcome.CANCELLED, guard.outcome());
        guard.beginNode(0, "root");
        assertEquals(0L, guard.snapshot().nodesVisited());
        assertTrue(guard.terminal());
    }
}
