package com.gtnhrts.rts.test.autocore.plan.service;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDiagnostics;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.service.PlanHashCanonicalizer;
import com.gtnhrts.rts.autocore.plan.service.PlanRevisionGuard;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class PlanHashDeterminismTest {
    static final ItemKey ORE = ItemKey.of("test:ore", 0, "");
    static final ItemKey INGOT = ItemKey.of("test:ingot", 0, "");
    static final RecipeId PRESS = new RecipeId("test:press");
    static final RecipeId HAMMER = new RecipeId("test:hammer");
    static final RecipeId SMELT = new RecipeId("test:smelt");
    static final Goal GOAL = new Goal(INGOT, 1);
    static final long GENERATION = 3L;
    static final long WORLD_REVISION = 7L;

    static final class MutableRevision implements PlanRevisionGuard {
        volatile long generation, worldRevision;
        MutableRevision(long generation, long worldRevision) { this.generation = generation; this.worldRevision = worldRevision; }
        @Override public Revision current() { return new Revision(generation, worldRevision); }
        void advanceRevision(long next) { worldRevision = next; }
        void advanceGeneration(long next) { generation = next; }
    }

    static final class StepClock implements Clock {
        final AtomicLong nanos = new AtomicLong();
        @Override public long epochMillis() { return 1000L + nanos.get() / 1_000_000L; }
        @Override public long monotonicNanos() { return nanos.get(); }
        void advanceMillis(long millis) { nanos.addAndGet(millis * 1_000_000L); }
    }

    static PlanPolicy policy(PlanMode mode, Map<ResourceKey, RecipeId> pins, boolean allowRecycle,
            boolean allowChanced, boolean allowUnverified, List<CostTerm> order) {
        return new PlanPolicy(mode, pins, allowRecycle, allowChanced, allowUnverified, order, "v1");
    }

    static List<CostTerm> defaultCostOrder() {
        return List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID);
    }

    static PlanPolicy autoPolicy() { return policy(PlanMode.AUTO, Map.of(), false, true, false, defaultCostOrder()); }
    static PlanPolicy manualPolicy(Map<ResourceKey, RecipeId> pins) {
        return policy(PlanMode.MANUAL_TREE, pins, false, true, false, defaultCostOrder());
    }

    static Observation observation(long worldRevision, Confidence confidence) {
        return new Observation(10L, worldRevision, "test-source", confidence);
    }

    static PortTopology topology(Observation observation) {
        return new PortTopology("topology-1", observation.worldRevision(), List.of(), Map.of(), List.of(), observation);
    }

    static RecipeCatalog catalog(String id, long revision, Recipe... recipes) {
        return new RecipeCatalog(id, revision, List.of(recipes), List.of());
    }

    static Station smeltStation() {
        Observation observation = observation(WORLD_REVISION, Confidence.OBSERVED);
        WorldPos pos = new WorldPos(0, new BlockPos(0, 64, 0));
        MachineSpec spec = new MachineSpec("machine:smelter", "test-group", EnumSet.allOf(RecipeKind.class), 9,
                100_000, true, true, 16, 16, 16, 16, 1_000_000, 1_000_000);
        MachineCapability capability = new MachineCapability(2, 0, true, Set.of(1, 2), 16, 16, 16, 16,
                1_000_000, true, Set.of("test-group"), Evidence.CONFIRMED);
        return new Station(new StationId("smelter"), pos, spec, capability, TriState.YES, TriState.YES,
                true, Set.of(), observation);
    }

    static Recipe smeltRecipe() {
        Ingredient input = new Ingredient(List.of(ORE), List.of(), 1, IngredientUse.CONSUME, 10_000, 0, 0);
        OutputSpec output = new OutputSpec(INGOT, null, 1, 10_000, OutputRole.PRIMARY);
        return new Recipe(SMELT, "test-source", RecipeKind.MACHINE, "test-group", List.of(input), List.of(output),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null, 20, Set.of());
    }

    static PlanRequest request(String requestId, long generation, long worldRevision, Goal goal,
            Map<ResourceKey, Integer> stock, Confidence confidence, RecipeCatalog catalog, PlanPolicy policy,
            PlanBudget budget) {
        return request(requestId, generation, worldRevision, goal, stock, confidence, catalog, policy, budget, List.of());
    }

    static PlanRequest request(String requestId, long generation, long worldRevision, Goal goal,
            Map<ResourceKey, Integer> stock, Confidence confidence, RecipeCatalog catalog, PlanPolicy policy,
            PlanBudget budget, List<Station> stations) {
        Observation observation = observation(worldRevision, confidence);
        return new PlanRequest(new PlanId(requestId), generation, worldRevision, goal, stock, observation, catalog,
                stations, topology(observation), policy, budget);
    }

    static PlanRequest baseRequest() {
        return request("request-1", GENERATION, WORLD_REVISION, GOAL, Map.of(), Confidence.OBSERVED,
                catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
    }

    static PlanStage press(int batches) {
        return new PlanStage(0, "press-0", PRESS, batches, Map.of(ORE, batches), Map.of(INGOT, batches),
                Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    }

    static PlanStage hammer(int batches) {
        return new PlanStage(0, "hammer-0", HAMMER, batches, Map.of(ORE, batches), Map.of(INGOT, batches),
                Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    }

    static PlanCoreDraft readyDraft(PlanStage stage) {
        return readyDraft(stage, 3L, 5L);
    }

    static PlanCoreDraft readyDraft(PlanStage stage, long nodes, long elapsed) {
        return new PlanCoreDraft(SearchOutcome.READY, List.of(stage), List.of(), Map.of(ORE, stage.batches()),
                List.of(), List.of(), nodes, elapsed);
    }

    static PlanCoreDraft readyDraft(long nodes, long elapsed) {
        return new PlanCoreDraft(SearchOutcome.READY, List.of(), List.of(), Map.of(), List.of(), List.of(), nodes, elapsed);
    }

    static PlanCoreDraft outcome(SearchOutcome outcome) {
        return new PlanCoreDraft(outcome, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L);
    }

    static PlanServiceEngine engine(MutableRevision revision, Clock clock, PlanServiceEngine.CorePlanner planner) {
        return new PlanServiceEngine(revision, clock, planner);
    }

    static boolean isHash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    @Test
    void inputHashExcludesPolicyAndBudgetWhilePolicyHashCoversBoth() {
        PlanRequest base = baseRequest();
        String input = PlanHashCanonicalizer.inputHash(base);
        assertTrue(isHash(input));
        assertEquals(PlanHashes.inputHash(base), input);

        PlanPolicy differentPolicy = policy(PlanMode.MANUAL_TREE, Map.of(INGOT, PRESS), true, false, true,
                List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID));
        PlanRequest changedPolicy = request("request-other", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-1", 1L), differentPolicy, PlanBudget.standard());
        assertEquals(input, PlanHashCanonicalizer.inputHash(changedPolicy));
        assertNotEquals(PlanHashCanonicalizer.policyHash(base.policy(), base.budget()),
                PlanHashCanonicalizer.policyHash(differentPolicy, base.budget()));

        PlanBudget otherBudget = new PlanBudget(10, 500, 700L, 40, 20, 8);
        PlanRequest changedBudget = request("request-budget", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), otherBudget);
        assertEquals(input, PlanHashCanonicalizer.inputHash(changedBudget));
        assertNotEquals(PlanHashCanonicalizer.policyHash(base.policy(), base.budget()),
                PlanHashCanonicalizer.policyHash(base.policy(), otherBudget));

        PlanRequest changedStock = request("request-stock", GENERATION, WORLD_REVISION, GOAL, Map.of(ORE, 4),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
        assertNotEquals(input, PlanHashCanonicalizer.inputHash(changedStock));
        PlanRequest changedCatalog = request("request-catalog", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-2", 1L), autoPolicy(), PlanBudget.standard());
        assertNotEquals(input, PlanHashCanonicalizer.inputHash(changedCatalog));
        PlanRequest changedGeneration = request("request-generation", GENERATION + 1, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
        assertNotEquals(input, PlanHashCanonicalizer.inputHash(changedGeneration));
    }

    @Test
    void identicalPreviewValuesHashEquallyAcrossIdsEnginesAndNonHashEvidence() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        StepClock clock = new StepClock();
        AtomicLong calls = new AtomicLong();
        PlanServiceEngine first = engine(revision, clock, (request, hooks) ->
                readyDraft(press(1), 2L + calls.getAndIncrement(), 5L + calls.get()));
        PlanServiceEngine second = engine(revision, clock, (request, hooks) -> readyDraft(press(1)));

        Plan one = first.preview(baseRequest());
        Plan two = first.preview(baseRequest());
        Plan third = second.preview(baseRequest());
        assertEquals(PlanStatus.READY, one.status());
        assertNotEquals(one.id(), two.id());
        assertNotEquals(one.id(), third.id());
        assertNull(one.previewOf());
        assertEquals(one.planHash(), two.planHash());
        assertEquals(one.planHash(), third.planHash());
        assertEquals(one.planHash(), PlanHashCanonicalizer.planHash(one));
        assertEquals(PlanHashes.planHash(one), PlanHashCanonicalizer.planHash(one));
        assertEquals(one.stages(), third.stages());
        assertNotEquals(one.nodesVisited(), two.nodesVisited());
        assertTrue(isHash(one.planHash()));
        assertThrows(UnsupportedOperationException.class, () -> one.stages().clear());
    }

    @Test
    void planHashBindsStatusRouteQuantityProofsAndDiagnosticsButNotIdentityOrTiming() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        Plan base = engine(revision, new StepClock(), (request, hooks) -> readyDraft(press(1))).preview(baseRequest());
        Plan hammer = engine(revision, new StepClock(), (request, hooks) -> readyDraft(hammer(1))).preview(baseRequest());
        Plan doubleBatch = engine(revision, new StepClock(), (request, hooks) -> readyDraft(press(2))).preview(baseRequest());
        assertNotEquals(base.planHash(), hammer.planHash(), "route recipe changes hash");
        assertNotEquals(base.planHash(), doubleBatch.planHash(), "batch/quantity changes hash");

        PlanDiagnostic warning = PlanCoreDiagnostics.diagnostic(PlanCoreDiagnostics.CHANCED_TARGET, PlanSeverity.WARN,
                "chance", "plan", Map.of("chanceBp", 5000));
        Plan withWarning = new Plan(new PlanId("different-id"), base.generation(), base.worldRevision(), base.status(),
                base.goal(), base.inputHash(), base.policyHash(), "", new PlanId("any-preview"), base.stages(),
                base.edges(), base.baseResourcesUsed(), base.shortages(), List.of(warning), 9999L, 9999L);
        assertNotEquals(base.planHash(), PlanHashCanonicalizer.planHash(withWarning));
        String canonical = PlanHashes.planHash(withWarning);
        Plan stamped = new Plan(withWarning.id(), withWarning.generation(), withWarning.worldRevision(), withWarning.status(),
                withWarning.goal(), withWarning.inputHash(), withWarning.policyHash(), canonical, withWarning.previewOf(),
                withWarning.stages(), withWarning.edges(), withWarning.baseResourcesUsed(), withWarning.shortages(),
                withWarning.diagnostics(), withWarning.nodesVisited(), withWarning.elapsedMillis());
        assertEquals(canonical, PlanHashCanonicalizer.planHash(stamped));
        assertEquals(canonical, PlanHashCanonicalizer.planHash(withWarning), "id/timing/cached hash are not hash input");
    }
}
