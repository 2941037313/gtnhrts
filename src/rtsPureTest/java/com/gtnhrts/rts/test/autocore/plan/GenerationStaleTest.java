package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.plan.budget.BudgetCodes;
import com.gtnhrts.rts.autocore.plan.budget.BudgetOutcome;
import com.gtnhrts.rts.autocore.plan.budget.GenerationVerdict;
import com.gtnhrts.rts.autocore.plan.budget.PlanAttempt;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import com.gtnhrts.rts.core.runtime.CancelSource;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.test.testkit.FakeClock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P062 attempt generation/worldRevision/policy-hash stale and unsupported tests (boundaries 7,11). */
final class GenerationStaleTest {

    private static PlanRequest request() {
        return PlanFixtures.request(new Goal(PlanFixtures.item("gearbox"), 1), PlanFixtures.stock(),
                List.of(), List.of());
    }

    private static PlanRequest with(PlanRequest base, long generation, long worldRevision, Observation observation,
            RecipeCatalog catalog) {
        return new PlanRequest(base.requestId(), generation, worldRevision, base.goal(), base.confirmedStock(),
                observation, catalog, base.stations(), base.topology(), base.policy(), base.budget());
    }

    private static PlanAttempt start(PlanRequest request, long liveGeneration, long liveWorldRevision) {
        return PlanAttempt.start(request, request.budget(), new FakeClock(0L), new CancelSource().token(),
                liveGeneration, liveWorldRevision);
    }

    @Test
    void startBindsLiveGenerationAndRevisionAndCheckLiveRejectsEachChangeAsStale() {
        PlanRequest request = request();
        PlanAttempt attempt = start(request, 1L, 1L);
        assertNull(attempt.abortStatus());
        assertEquals("", attempt.abortCode());
        assertEquals(Generation.of(1L), attempt.generation());
        assertEquals(1L, attempt.worldRevision());
        assertEquals(BudgetOutcome.CONTINUE, attempt.guard().outcome());
        assertEquals(PlanStatus.READY, attempt.finalStatus(PlanStatus.READY));
        assertEquals(PlanStatus.NO_SOLUTION, attempt.finalStatus(PlanStatus.NO_SOLUTION));
        assertEquals(PlanStatus.WAITING_FOR_SELECTION, attempt.finalStatus(PlanStatus.WAITING_FOR_SELECTION));
        assertTrue(attempt.checkLive(Generation.of(1L), 1L, attempt.policyHash()).current());

        GenerationVerdict generation = attempt.checkLive(Generation.of(2L), 1L, attempt.policyHash());
        assertFalse(generation.current());
        assertEquals(BudgetCodes.PLAN_STALE, generation.code());
        assertEquals("generationMismatch", generation.reason());
        assertEquals(PlanStatus.STALE, attempt.abortStatus());
        assertEquals(BudgetCodes.PLAN_STALE, attempt.abortCode());
        assertEquals(PlanStatus.STALE, attempt.finalStatus(PlanStatus.READY));
        assertEquals(PlanStatus.STALE, attempt.finalStatus(PlanStatus.NO_SOLUTION));
        assertEquals(PlanStatus.STALE, attempt.finalStatus(PlanStatus.WAITING_FOR_SELECTION));
        assertEquals(0L, attempt.snapshot().nodesVisited());
        assertEquals(0, attempt.snapshot().stagesBuilt());

        PlanAttempt revision = start(request, 1L, 1L);
        GenerationVerdict changedRevision = revision.checkLive(Generation.of(1L), 2L, revision.policyHash());
        assertFalse(changedRevision.current());
        assertEquals("worldRevisionMismatch", changedRevision.reason());
        assertEquals(PlanStatus.STALE, revision.finalStatus(PlanStatus.READY));

        PlanAttempt policy = start(request, 1L, 1L);
        GenerationVerdict changedPolicy = policy.checkLive(Generation.of(1L), 1L, "sha256:not-the-policy");
        assertFalse(changedPolicy.current());
        assertEquals("policyHashMismatch", changedPolicy.reason());
        assertEquals(PlanStatus.STALE, policy.finalStatus(PlanStatus.READY));

        PlanAttempt oldGeneration = start(request, 2L, 1L);
        assertEquals(PlanStatus.STALE, oldGeneration.abortStatus());
        assertEquals(BudgetCodes.PLAN_STALE, oldGeneration.abortCode());
        assertEquals(PlanStatus.STALE, oldGeneration.finalStatus(PlanStatus.READY));
        assertEquals(0L, oldGeneration.snapshot().nodesVisited());
        PlanAttempt oldRevision = start(request, 1L, 2L);
        assertEquals(PlanStatus.STALE, oldRevision.abortStatus());
        assertEquals(PlanStatus.STALE, oldRevision.finalStatus(PlanStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.start(null, request.budget(),
                new FakeClock(0L), com.gtnhrts.rts.api.core.CancelToken.none(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.start(request, null, new FakeClock(0L),
                new CancelSource().token(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.start(request, request.budget(),
                new FakeClock(0L), new CancelSource().token(), -1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.start(request, request.budget(),
                new FakeClock(0L), new CancelSource().token(), 1L, -1L));
    }

    @Test
    void generationAndWorldRevisionMovesMidSearchStopExpansionAndKeepNoPartialPlan() {
        GenerationSource generations = new GenerationSource();
        long liveWorld = 7L;
        PlanRequest request = with(request(), generations.current().value(), liveWorld,
                new Observation(10L, liveWorld, "test", Confidence.OBSERVED), request().catalog());
        PlanAttempt attempt = PlanAttempt.start(request, request.budget(), new FakeClock(0L),
                new CancelSource().token(), generations.current().value(), liveWorld);
        assertNull(attempt.abortStatus());
        assertEquals(BudgetOutcome.CONTINUE, attempt.guard().outcome());
        assertTrue(attempt.checkLive(generations.current(), liveWorld, attempt.policyHash()).current());
        Generation advanced = generations.advance();
        GenerationVerdict verdict = attempt.checkLive(advanced, liveWorld, attempt.policyHash());
        assertFalse(verdict.current());
        assertEquals("generationMismatch", verdict.reason());
        assertEquals(PlanStatus.STALE, attempt.finalStatus(PlanStatus.READY));
        assertEquals(0L, attempt.snapshot().nodesVisited());
        assertEquals(0, attempt.snapshot().stagesBuilt());
        assertEquals(0L, attempt.snapshot().elapsedMillis());
        assertEquals("RTS-PLAN-018", attempt.abortCode());
        // P027 owns late-result discard; P062 only reports the frozen stale/generation status.
        assertEquals("RTS-RUN-005", BudgetCodes.RUN_STALE_RESULT);
        assertEquals("RTS-ASYNC-004", BudgetCodes.ASYNC_OVERWRITTEN);
        assertEquals("RTS-RUN-002", BudgetCodes.RUN_BUDGET_EXHAUSTED);
        assertEquals("RTS-ASYNC-002", BudgetCodes.ASYNC_CANCELLED);
        // Once stale, further dispatch/generation checks never turn it back into READY.
        assertFalse(attempt.checkLive(generations.current(), liveWorld, attempt.policyHash()).current());
        assertEquals(PlanStatus.STALE, attempt.finalStatus(PlanStatus.READY));
    }

    @Test
    void unknownObservationOrErroredCatalogIsUnsupportedWithoutSearchOrZeroFill() {
        PlanRequest base = request();
        PlanRequest unknown = with(base, base.generation(), base.worldRevision(),
                new Observation(10L, 1L, "test", Confidence.UNKNOWN), base.catalog());
        PlanAttempt attempt = start(unknown, 1L, 1L);
        assertEquals(PlanStatus.UNSUPPORTED, attempt.abortStatus());
        assertEquals(BudgetCodes.PLAN_INPUT_UNKNOWN, attempt.abortCode());
        assertEquals(PlanStatus.UNSUPPORTED, attempt.finalStatus(PlanStatus.READY));
        assertEquals(PlanStatus.UNSUPPORTED, attempt.finalStatus(PlanStatus.NO_SOLUTION));
        assertEquals(0L, attempt.snapshot().nodesVisited());
        for (Confidence low : List.of(Confidence.UNKNOWN, Confidence.ESTIMATED)) {
            PlanRequest withLow = with(base, 1L, 1L, new Observation(10L, 1L, "test", low), base.catalog());
            assertEquals(PlanStatus.UNSUPPORTED, start(withLow, 1L, 1L).abortStatus(), low.name());
        }
        PlanRequest observed = with(base, 1L, 1L, new Observation(10L, 1L, "test", Confidence.CONFIRMED),
                base.catalog());
        assertEquals(BudgetOutcome.CONTINUE, start(observed, 1L, 1L).guard().outcome());

        PlanDiagnostic error = new PlanDiagnostic(BudgetCodes.PLAN_UNSUPPORTED, PlanSeverity.ERROR,
                "rts.plan.test.error", Map.of(), -1, "");
        PlanRequest badCatalog = with(base, 1L, 1L, base.observation(), new RecipeCatalog("bad", 1L,
                List.of(), List.of(error)));
        PlanAttempt unsupported = start(badCatalog, 1L, 1L);
        assertEquals(PlanStatus.UNSUPPORTED, unsupported.abortStatus());
        assertEquals(BudgetCodes.PLAN_UNSUPPORTED, unsupported.abortCode());
        assertEquals(PlanStatus.UNSUPPORTED, unsupported.finalStatus(PlanStatus.READY));
        assertEquals(0L, unsupported.snapshot().nodesVisited());
        PlanDiagnostic warning = new PlanDiagnostic("RTS-PLAN-005", PlanSeverity.WARN, "rts.plan.test.warn",
                Map.of(), -1, "");
        PlanRequest warned = with(base, 1L, 1L, base.observation(), new RecipeCatalog("warn", 1L,
                List.of(), List.of(warning)));
        assertNull(start(warned, 1L, 1L).abortStatus());
    }

    @Test
    void p061PolicyFingerprintCoversPolicyAndBudgetOnlyAndIsClockIndependent() {
        PlanPolicy policy = PlanFixtures.policy();
        PlanBudget budget = PlanBudget.standard();
        String baseline = PlanAttempt.policyHash(policy, budget);
        assertTrue(baseline.matches("[0-9a-f]{64}"), "P061 canonical hash is 64 lowercase hex without a prefix");
        assertEquals(PlanHashes.policyHash(policy, budget), baseline);
        assertEquals(baseline, PlanAttempt.policyHash(PlanFixtures.policy(), PlanBudget.standard()));
        assertNotEquals(baseline, PlanAttempt.policyHash(policy, new PlanBudget(47, 120_000, 6000L, 2048, 300, 64)));
        assertNotEquals(baseline, PlanAttempt.policyHash(policy, new PlanBudget(48, 119_999, 6000L, 2048, 300, 64)));
        assertNotEquals(baseline, PlanAttempt.policyHash(PlanFixtures.policy(com.gtnhrts.rts.api.plan.PlanMode.AUTO,
                Map.of(), true, true, false), budget));
        assertNotEquals(baseline, PlanAttempt.policyHash(new PlanPolicy(com.gtnhrts.rts.api.plan.PlanMode.AUTO,
                Map.of(), false, true, false, List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID), "v1"), budget));
        PlanRequest request = request();
        PlanAttempt attempt = PlanAttempt.start(request, budget, new FakeClock(0L), new CancelSource().token(),
                1L, 1L);
        long clockBefore = attempt.policyHash().hashCode();
        FakeClock moved = new FakeClock(0L);
        moved.advanceMillis(5000L);
        PlanAttempt later = PlanAttempt.start(request, budget, moved, new CancelSource().token(), 1L, 1L);
        assertEquals(attempt.policyHash(), later.policyHash());
        assertEquals(clockBefore, later.policyHash().hashCode());
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.policyHash(null, budget));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.policyHash(policy, null));
    }
}
