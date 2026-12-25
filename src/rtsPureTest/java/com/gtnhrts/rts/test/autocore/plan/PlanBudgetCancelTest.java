package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.plan.budget.BudgetCodes;
import com.gtnhrts.rts.autocore.plan.budget.BudgetCheckpoint;
import com.gtnhrts.rts.autocore.plan.budget.BudgetOutcome;
import com.gtnhrts.rts.autocore.plan.budget.BudgetSnapshot;
import com.gtnhrts.rts.autocore.plan.budget.PlanAttempt;
import com.gtnhrts.rts.autocore.plan.budget.PlanBudgetGuard;
import com.gtnhrts.rts.autocore.plan.core.SearchGuard;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreHooks;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver;
import com.gtnhrts.rts.core.runtime.CancelSource;
import com.gtnhrts.rts.test.testkit.FakeClock;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P062 budget checkpoints, cancellation precedence and determinism (boundaries 1-3,5-6,12). */
final class PlanBudgetCancelTest {

    private static PlanBudget budget(int depth, int nodes, long millis, int stages, int candidates, int alternatives) {
        return new PlanBudget(depth, nodes, millis, stages, candidates, alternatives);
    }

    private static PlanRequest request() {
        return PlanFixtures.request(new com.gtnhrts.rts.api.plan.Goal(PlanFixtures.item("gearbox"), 1),
                PlanFixtures.stock(), List.of(), List.of());
    }

    @Test
    void zeroBudgetsAreImmediateTerminalWithoutSearchOrFakeShortage() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        BudgetOutcome[] expectedZero = {BudgetOutcome.NODES_EXHAUSTED, BudgetOutcome.TIME_EXHAUSTED,
                BudgetOutcome.STAGES_EXHAUSTED, BudgetOutcome.CANDIDATES_EXHAUSTED,
                BudgetOutcome.ALTERNATIVES_EXHAUSTED};
        for (int index = 1; index <= 5; index++) {
            long[] args = {2, 4, 100L, 3, 2, 2};
            args[index] = 0;
            PlanBudgetGuard guard = PlanBudgetGuard.start(budget((int) args[0], (int) args[1], args[2],
                    (int) args[3], (int) args[4], (int) args[5]), clock, cancel.token());
            assertTrue(guard.outcome() != BudgetOutcome.CONTINUE);
            BudgetOutcome terminal = guard.outcome();
            assertEquals(expectedZero[index - 1], terminal);
            guard.beginNode(0, "root");
            guard.checkCandidates(1);
            assertEquals(terminal, guard.outcome());
            assertEquals(0L, guard.snapshot().nodesVisited());
            assertEquals(0, guard.snapshot().stagesBuilt());
            PlanAttempt attempt = PlanAttempt.start(request(), budget((int) args[0], (int) args[1], args[2],
                    (int) args[3], (int) args[4], (int) args[5]), clock, cancel.token(), 1L, 1L);
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, attempt.finalStatus(PlanStatus.READY));
            assertEquals(BudgetCodes.PLAN_BUDGET_EXHAUSTED, attempt.abortCode());
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, attempt.abortStatus());
        }
        // Explicit first terminal outcome for zero time/nodes/stages/candidates/alternatives.
        assertEquals(BudgetOutcome.TIME_EXHAUSTED, PlanBudgetGuard.start(budget(4, 4, 0, 4, 4, 4), clock,
                cancel.token()).outcome());
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, PlanBudgetGuard.start(budget(4, 0, 100, 4, 4, 4), clock,
                cancel.token()).outcome());
        assertEquals(BudgetOutcome.STAGES_EXHAUSTED, PlanBudgetGuard.start(budget(4, 4, 100, 0, 4, 4), clock,
                cancel.token()).outcome());
        assertEquals(BudgetOutcome.CANDIDATES_EXHAUSTED, PlanBudgetGuard.start(budget(4, 4, 100, 4, 0, 4), clock,
                cancel.token()).outcome());
        assertEquals(BudgetOutcome.ALTERNATIVES_EXHAUSTED, PlanBudgetGuard.start(budget(4, 4, 100, 4, 4, 0), clock,
                cancel.token()).outcome());
        assertThrows(IllegalArgumentException.class, () -> PlanBudgetGuard.start(null, clock, cancel.token()));
        assertThrows(IllegalArgumentException.class, () -> PlanBudgetGuard.start(budget(1, 1, 1, 1, 1, 1),
                null, cancel.token()));
        assertThrows(IllegalArgumentException.class, () -> PlanBudgetGuard.start(budget(1, 1, 1, 1, 1, 1), clock,
                null));
    }

    @Test
    void depthZeroAllowsOnlyRootAndNodeUnitsAreConsumedOnlyBySuccessfulBeginNode() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanBudgetGuard guard = PlanBudgetGuard.start(budget(0, 4, 100, 4, 4, 4), clock, cancel.token());
        assertEquals(BudgetOutcome.CONTINUE, guard.outcome());
        guard.beginNode(0, "root");
        assertEquals(BudgetOutcome.CONTINUE, guard.outcome());
        assertEquals(1L, guard.snapshot().nodesVisited());
        assertEquals(0, guard.snapshot().depthReached());
        guard.checkpoint("root");
        guard.checkCandidates(1);
        guard.checkAlternatives(1);
        guard.checkStages(1);
        assertEquals(BudgetOutcome.CONTINUE, guard.outcome());
        assertEquals(1L, guard.snapshot().nodesVisited());
        guard.beginNode(1, "child");
        assertEquals(BudgetOutcome.DEPTH_EXHAUSTED, guard.outcome());
        BudgetSnapshot snapshot = guard.snapshot();
        assertEquals(2L, snapshot.nodesVisited());
        assertEquals(1, snapshot.depthReached());
        assertEquals(0, snapshot.depthLimit());
        guard.beginNode(0, "again");
        guard.checkCandidates(99);
        assertEquals(BudgetOutcome.DEPTH_EXHAUSTED, guard.outcome());
        assertEquals(2L, guard.snapshot().nodesVisited());
        assertFalse(guard.checkpoint("again").proceed());
        assertEquals("root", guard.checkpoint("root").nodeKey());
        assertThrows(IllegalArgumentException.class, () -> guard.beginNode(-1, "bad"));
        assertThrows(NullPointerException.class, () -> guard.beginNode(0, null));
        assertThrows(IllegalArgumentException.class, () -> guard.checkCandidates(-1));

        // maxNodes=1: root consumes the single unit; next node fails NODES before depth check.
        PlanBudgetGuard one = PlanBudgetGuard.start(budget(5, 1, 100, 4, 4, 4), clock, cancel.token());
        one.beginNode(0, "root");
        assertEquals(BudgetOutcome.CONTINUE, one.outcome());
        one.beginNode(1, "next");
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, one.outcome());
        assertEquals(1L, one.snapshot().nodesVisited());
        PlanBudgetGuard none = PlanBudgetGuard.start(budget(5, 0, 100, 4, 4, 4), clock, cancel.token());
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, none.outcome());
        none.beginNode(0, "root");
        assertEquals(0L, none.snapshot().nodesVisited());
    }

    @Test
    void fakeClockTimeBudgetExpiresAtCheckpointAndFreezesElapsed() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanBudgetGuard guard = PlanBudgetGuard.start(budget(5, 10, 5, 9, 9, 9), clock, cancel.token());
        guard.beginNode(0, "root");
        assertEquals(BudgetOutcome.CONTINUE, guard.outcome());
        clock.advanceMillis(4L);
        BudgetCheckpoint before = guard.checkpoint("root");
        assertTrue(before.proceed());
        assertEquals(4L, before.elapsedMillis());
        clock.advanceMillis(1L);
        BudgetCheckpoint atLimit = guard.checkpoint("root");
        assertEquals(BudgetOutcome.TIME_EXHAUSTED, atLimit.outcome());
        assertEquals(5L, atLimit.elapsedMillis());
        clock.advanceMillis(100L);
        assertEquals(5L, guard.elapsedMillis());
        assertEquals(5L, guard.snapshot().elapsedMillis());
        guard.beginNode(1, "after");
        guard.checkCandidates(1);
        assertEquals(BudgetOutcome.TIME_EXHAUSTED, guard.outcome());
        assertEquals(1L, guard.snapshot().nodesVisited());
        assertTrue(guard.asSearchGuard().stopped());
        assertEquals(SearchOutcome.BUDGET, guard.asSearchGuard().outcome());

        // Before elapsed reaches limit the same counts continue; a fresh run is deterministic.
        FakeClock clock2 = new FakeClock(0L);
        PlanBudgetGuard other = PlanBudgetGuard.start(budget(5, 10, 5, 9, 9, 9), clock2, cancel.token());
        other.beginNode(0, "root");
        clock2.advanceMillis(4L);
        assertTrue(other.checkpoint("root").proceed());
        assertEquals(guard.snapshot().nodesVisited(), other.snapshot().nodesVisited());
    }

    @Test
    void stageCandidateAndAlternativeLimitsStopAndFixedOrderPrefersNodesOverDepth() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanBudgetGuard candidates = PlanBudgetGuard.start(budget(9, 9, 999, 9, 2, 9), clock, cancel.token());
        candidates.beginNode(0, "root");
        candidates.checkCandidates(2);
        assertEquals(BudgetOutcome.CONTINUE, candidates.outcome());
        candidates.checkCandidates(3);
        assertEquals(BudgetOutcome.CANDIDATES_EXHAUSTED, candidates.outcome());
        assertEquals(3, candidates.snapshot().candidates());
        BudgetOutcome frozen = candidates.outcome();
        candidates.checkStages(99);
        candidates.checkAlternatives(99);
        assertEquals(frozen, candidates.outcome());

        PlanBudgetGuard stages = PlanBudgetGuard.start(budget(9, 9, 999, 2, 9, 9), clock, cancel.token());
        stages.beginNode(0, "root");
        stages.checkStages(2);
        stages.checkStages(3);
        assertEquals(BudgetOutcome.STAGES_EXHAUSTED, stages.outcome());
        assertEquals(3, stages.snapshot().stagesBuilt());

        PlanBudgetGuard alternatives = PlanBudgetGuard.start(budget(9, 9, 999, 9, 9, 2), clock, cancel.token());
        alternatives.beginNode(0, "root");
        alternatives.checkAlternatives(2);
        alternatives.checkAlternatives(3);
        assertEquals(BudgetOutcome.ALTERNATIVES_EXHAUSTED, alternatives.outcome());
        assertEquals(3, alternatives.snapshot().alternatives());

        PlanBudgetGuard nodesFirst = PlanBudgetGuard.start(budget(0, 1, 999, 9, 9, 9), clock, cancel.token());
        nodesFirst.beginNode(0, "root");
        nodesFirst.beginNode(1, "child");
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, nodesFirst.outcome(),
                "node-unit exhaustion precedes depth when maxNodes=1 and maxDepth=0");
    }

    @Test
    void cancelWinsSamePointOverTimeAndBudgetAndIsIdempotentWithoutConsumption() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanBudgetGuard guard = PlanBudgetGuard.start(budget(4, 4, 5, 4, 4, 4), clock, cancel.token());
        guard.beginNode(0, "root");
        clock.advanceMillis(5L);
        cancel.cancel();
        BudgetCheckpoint cancelled = guard.checkpoint("root");
        assertEquals(BudgetOutcome.CANCELLED, cancelled.outcome());
        assertEquals(1L, cancelled.nodesVisited());
        assertEquals(1L, guard.snapshot().nodesVisited());
        cancel.cancel();
        guard.beginNode(1, "after");
        guard.checkCandidates(999);
        assertEquals(BudgetOutcome.CANCELLED, guard.outcome());
        assertEquals(1L, guard.snapshot().nodesVisited());
        assertEquals(BudgetOutcome.CANCELLED, PlanBudgetGuard.start(budget(4, 4, 5, 0, 0, 0), clock,
                cancel.token()).outcome());

        PlanAttempt attempt = PlanAttempt.start(request(), request().budget(), new FakeClock(0L),
                cancel.token(), 1L, 1L);
        assertEquals(PlanStatus.CANCELLED, attempt.abortStatus());
        assertEquals(BudgetCodes.PLAN_CANCELLED, attempt.abortCode());
        assertEquals(PlanStatus.CANCELLED, attempt.finalStatus(PlanStatus.READY));
        assertEquals(BudgetOutcome.CANCELLED, attempt.guard().outcome());
        CancelSource other = new CancelSource();
        PlanBudgetGuard active = PlanBudgetGuard.start(budget(4, 4, 100, 4, 4, 4), clock, other.token());
        active.beginNode(0, "root");
        other.cancel();
        assertEquals(BudgetOutcome.CANCELLED, active.checkpoint("root").outcome());
    }

    @Test
    void searchGuardAdapterMapsBudgetAndCancelAndResetStartsFreshAttempt() {
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanBudgetGuard guard = PlanBudgetGuard.start(budget(3, 2, 100, 3, 3, 3), clock, cancel.token());
        SearchGuard adapter = guard.asSearchGuard();
        assertFalse(adapter.stopped());
        assertNull(adapter.outcome());
        adapter.beginNode(0, "root");
        adapter.beginNode(1, "child");
        adapter.beginNode(2, "grandchild");
        assertTrue(adapter.stopped());
        assertEquals(SearchOutcome.BUDGET, adapter.outcome());
        adapter.reset();
        assertFalse(adapter.stopped());
        assertNull(adapter.outcome());
        assertEquals(0L, guard.snapshot().nodesVisited());
        adapter.beginNode(0, "root");
        cancel.cancel();
        adapter.checkCandidates(1);
        assertEquals(SearchOutcome.CANCELLED, adapter.outcome());
        assertTrue(adapter.stopped());
        assertEquals(0L, adapter.elapsedMillis());
    }

    @Test
    void p057SolverUsesAdapterAndAbortedAttemptsExposeNoPartialStages() {
        ItemKey raw = PlanFixtures.item("raw");
        ItemKey product = PlanFixtures.item("product");
        Recipe recipe = PlanFixtures.recipe("test:guarded", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)), List.of(PlanFixtures.guaranteed(product, 1)));
        PlanBudget tiny = new PlanBudget(48, 0, 100_000L, 64, 64, 64);
        Observation observation = new Observation(10L, 1L, "test", Confidence.OBSERVED);
        PlanRequest request = PlanFixtures.request(new Goal(product, 1), PlanFixtures.stock(raw, 4),
                PlanFixtures.catalog(recipe), List.of(PlanFixtures.station("s")), PlanFixtures.policy(), tiny,
                observation);
        FakeClock clock = new FakeClock(0L);
        CancelSource cancel = new CancelSource();
        PlanAttempt attempt = PlanAttempt.start(request, tiny, clock, cancel.token(), 1L, 1L);
        PlanCoreHooks hooks = new PlanCoreHooks() {
            @Override
            public SearchGuard guard() {
                return attempt.guard().asSearchGuard();
            }
        };
        PlanCoreDraft draft = new PlanCoreSolver().solve(request, hooks);
        assertEquals(SearchOutcome.BUDGET, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, attempt.guard().outcome());
        assertEquals(PlanStatus.BUDGET_EXHAUSTED, attempt.finalStatus(PlanStatus.READY));
        assertEquals(BudgetCodes.PLAN_BUDGET_EXHAUSTED, attempt.abortCode());
        assertEquals(0L, attempt.snapshot().nodesVisited());

        CancelSource cancelled = new CancelSource();
        PlanAttempt cancelledAttempt = PlanAttempt.start(request, tiny, clock, cancelled.token(), 1L, 1L);
        cancelled.cancel();
        PlanCoreHooks cancelHooks = new PlanCoreHooks() {
            @Override
            public SearchGuard guard() {
                return cancelledAttempt.guard().asSearchGuard();
            }
        };
        PlanCoreDraft cancelledDraft = new PlanCoreSolver().solve(request, cancelHooks);
        assertEquals(SearchOutcome.CANCELLED, cancelledDraft.outcome());
        assertTrue(cancelledDraft.stages().isEmpty());
        assertEquals(PlanStatus.CANCELLED, cancelledAttempt.finalStatus(PlanStatus.READY));
        assertEquals(BudgetCodes.PLAN_CANCELLED, cancelledAttempt.abortCode());
        assertEquals(0L, cancelledAttempt.snapshot().nodesVisited());
    }
}
