package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.cost.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class CostOrderTest {
    private static RouteCandidate c(String recipe, int stageIndex, String stageId, long duration,
            Map<ResourceKey, Long> material) {
        return PlanDeterminismTest.candidate(recipe, stageIndex, stageId, duration, material);
    }
    private static RouteCandidate with(RecipeId recipeId, boolean pinned, boolean recycle, int tinkers,
            Map<ResourceKey, Long> material, long duration, int tier) {
        return PlanDeterminismTest.candidate(recipeId, 0, "s", 0, pinned, recycle, tinkers, material, duration, tier,
                true, "");
    }

    @Test
    void invalidPolicyOrderOrVersionIsRejectedAndNeverFilledWithDefaults() {
        assertThrows(IllegalArgumentException.class, () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(), "v1"));
        assertThrows(IllegalArgumentException.class, () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.DURATION, CostTerm.DURATION, CostTerm.RECIPE_ID), "v1"));
        assertThrows(IllegalArgumentException.class, () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.RECIPE_ID, CostTerm.DURATION), "v1"));
        assertThrows(IllegalArgumentException.class, () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.DURATION, CostTerm.RECIPE_ID), "v2"));
        CostOrderValidator.validate(PlanDeterminismTest.DEFAULT_POLICY);
        List<CostTerm> effective = CostOrderValidator.effectiveOrder(PlanDeterminismTest.DEFAULT_POLICY);
        assertEquals(PlanDeterminismTest.DEFAULT_POLICY.costOrder(), effective);
        assertThrows(UnsupportedOperationException.class, () -> effective.add(CostTerm.PIN));
        IllegalArgumentException nullPolicy = assertThrows(IllegalArgumentException.class,
                () -> CostOrderValidator.validate(null));
        assertTrue(nullPolicy.getMessage().contains(CostCodes.UNSUPPORTED));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> CostOrderValidator.effectiveOrder(null))
                .getMessage().contains(CostCodes.UNSUPPORTED));
        // Explicit omission of a term is legal and is not backfilled.
        PlanPolicy omitted = PlanDeterminismTest.policy(List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID));
        assertEquals(List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID), CostOrderValidator.effectiveOrder(omitted));
        CostOrderValidator.validate(omitted);
    }

    @Test
    void eachTermHasItsFrozenDirectionAndCostOrderIsLexicographicNotWeighted() {
        RecipeId baseId = new RecipeId("test:base");
        RouteCandidate base = with(baseId, false, false, 0, Map.of(), 10L, 1);
        // PIN: satisfied (pinned=true) ranks before unsatisfied.
        RouteCandidate pinned = with(baseId, true, false, 0, Map.of(), 100L, 9);
        assertTrue(CostModel.compare(pinned, base, PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // RECYCLE: non-recycle before recycle when PIN is equal.
        RouteCandidate recycle = with(baseId, false, true, 0, Map.of(), 1L, 1);
        assertTrue(CostModel.compare(base, recycle, PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // TINKERS: fewer uses first.
        assertTrue(CostModel.compare(with(baseId, false, false, 0, Map.of(), 10L, 1),
                with(baseId, false, false, 3, Map.of(), 1L, 0), PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // MATERIAL: smaller canonical vector first (same recipe/stage identity fails only by material before duration).
        PlanPolicy materialOnly = PlanDeterminismTest.policy(List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID));
        assertTrue(CostModel.compare(with(baseId, false, false, 0, Map.of(PlanDeterminismTest.STONE, 1L), 100L, 9),
                with(baseId, false, false, 0, Map.of(PlanDeterminismTest.STONE, 2L), 1L, 0), materialOnly) < 0);
        // DURATION: shorter first.
        assertTrue(CostModel.compare(base, with(baseId, false, false, 0, Map.of(), 11L, 0),
                PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // MACHINE_TIER: lower tier first when earlier terms tie.
        assertTrue(CostModel.compare(base, with(baseId, false, false, 0, Map.of(), 10L, 2),
                PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // RECIPE_ID: canonical lexical ascending when all previous terms tie.
        RouteCandidate idA = with(new RecipeId("test:a"), false, false, 0, Map.of(), 10L, 1);
        RouteCandidate idB = with(new RecipeId("test:b"), false, false, 0, Map.of(), 10L, 1);
        assertTrue(CostModel.compare(idA, idB, PlanDeterminismTest.DEFAULT_POLICY) < 0);
        // Reversing MATERIAL vs DURATION order flips the winner: no aggregate score/sum.
        RouteCandidate fastHeavy = with(baseId, false, false, 0, Map.of(PlanDeterminismTest.STONE, 10L), 5L, 1);
        RouteCandidate slowLight = with(baseId, false, false, 0, Map.of(PlanDeterminismTest.STONE, 5L), 10L, 1);
        assertTrue(CostModel.compare(slowLight, fastHeavy, materialOnly) < 0);
        PlanPolicy durationFirst = PlanDeterminismTest.policy(List.of(CostTerm.DURATION, CostTerm.RECIPE_ID));
        assertTrue(CostModel.compare(fastHeavy, slowLight, durationFirst) < 0);
        // A lower tier never implicitly buys speed credit for a slower machine.
        RouteCandidate slowLowTier = with(baseId, false, false, 0, Map.of(), 50L, 1);
        RouteCandidate fastHighTier = with(baseId, false, false, 0, Map.of(), 5L, 8);
        assertTrue(CostModel.compare(fastHighTier, slowLowTier, PlanDeterminismTest.DEFAULT_POLICY) < 0);
    }

    @Test
    void materialVectorIsCanonicalPerKeyWithNoUnitSumOrPriceOffset() {
        ItemKey a = ItemKey.of("test:a", 0, "");
        ItemKey b = ItemKey.of("test:b", 0, "");
        assertTrue(CostModel.compareMaterial(Map.of(a, 4L), Map.of(a, 4L, b, 1L)) < 0);
        assertTrue(CostModel.compareMaterial(Map.of(a, 5L), Map.of(a, 4L, b, 99L)) > 0);
        // Fluid canonical keys precede item canonical keys; compare the first differing key only.
        Map<ResourceKey, Long> fluidHeavy = new LinkedHashMap<>();
        fluidHeavy.put(PlanDeterminismTest.WATER, 1L);
        fluidHeavy.put(PlanDeterminismTest.STONE, 100L);
        Map<ResourceKey, Long> itemHeavy = new LinkedHashMap<>();
        itemHeavy.put(PlanDeterminismTest.STONE, 1L);
        itemHeavy.put(PlanDeterminismTest.WATER, 2L);
        assertTrue(CostModel.compareMaterial(fluidHeavy, itemHeavy) < 0,
                "first canonical differing key is the fluid; counts are not summed/converted");
        assertEquals(0, CostModel.compareMaterial(Map.of(a, 4L), Map.of(a, 4L, b, 0L)));
        // Candidate material normalization drops zero entries, rejects negative values and sorts keys.
        RouteCandidate normalized = new RouteCandidate(new RecipeId("test:norm"), 0, "s", 0, false, false, 0,
                Map.of(PlanDeterminismTest.STONE, 0L, b, 2L, a, 1L), 0, 0, true, "");
        assertEquals(List.of(a, b), new ArrayList<>(normalized.materialBase().keySet()));
        assertFalse(normalized.materialBase().containsKey(PlanDeterminismTest.STONE));
        assertEquals(normalized.materialBase(), normalized.costVector().materialBase());
        assertThrows(IllegalArgumentException.class, () -> new RouteCandidate(new RecipeId("test:neg"), 0, "s", 0,
                false, false, 0, Map.of(a, -1L), 0, 0, true, ""));
        assertThrows(UnsupportedOperationException.class, () -> normalized.materialBase().put(a, 1L));
        CostVector zeros = new CostVector(false, false, 0, Map.of(a, 0L), 0, 0, "test:base");
        assertTrue(zeros.materialBase().isEmpty());
    }

    @Test
    void omittedDurationNeverParticipatesAndListedDurationPrecedesTier() {
        RecipeId id = new RecipeId("test:timing");
        RouteCandidate slowLowTier = with(id, false, false, 0, Map.of(), 100L, 1);
        RouteCandidate fastHighTier = with(id, false, false, 0, Map.of(), 1L, 9);
        PlanPolicy noDuration = PlanDeterminismTest.policy(List.of(CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID));
        assertTrue(CostModel.compare(slowLowTier, fastHighTier, noDuration) < 0);
        assertEquals(0, CostModel.compare(new RouteCandidate(id, 0, "s", 0, false, false, 0, Map.of(), 100L, 1, true, ""),
                new RouteCandidate(id, 0, "s", 0, false, false, 0, Map.of(), 1L, 1, true, ""), noDuration));
        assertTrue(CostModel.compare(fastHighTier, slowLowTier, PlanDeterminismTest.DEFAULT_POLICY) < 0);
        PlanPolicy durationFirst = PlanDeterminismTest.policy(List.of(CostTerm.DURATION, CostTerm.MACHINE_TIER,
                CostTerm.RECIPE_ID));
        assertTrue(CostModel.compare(fastHighTier, slowLowTier, durationFirst) < 0);
        // A slower route cannot be rescued by a higher-tier machine when DURATION is ordered first.
        RouteCandidate slowerHigherTier = with(id, false, false, 0, Map.of(), 10L, 9);
        assertTrue(CostModel.compare(fastHighTier, slowerHigherTier, durationFirst) < 0);
    }

    @Test
    void recycleFilterRecycleOrderingAndExplicitPinsUseOnlyExistingCodes() {
        RecipeId normalId = new RecipeId("test:normal");
        RecipeId recycleId = new RecipeId("test:recycle");
        RouteCandidate normal = with(normalId, false, false, 0, Map.of(), 100L, 1);
        RouteCandidate recycled = with(recycleId, false, true, 0, Map.of(), 1L, 0);
        RouteCandidate pinnedRecycled = with(recycleId, true, true, 0, Map.of(), 1L, 0);
        RouteRanking forbidden = RouteRanker.rank(List.of(recycled, normal), PlanDeterminismTest.DEFAULT_POLICY);
        assertEquals(List.of(normal), forbidden.ordered());
        PlanDiagnostic recycleDiag = forbidden.diagnostics().stream()
                .filter(d -> d.code().equals(CostCodes.RECYCLE_ONLY)).findFirst().orElseThrow();
        assertEquals(PlanSeverity.ERROR, recycleDiag.severity());
        assertEquals(recycleId.canonical(), recycleDiag.nodeKey());
        RouteRanking onlyRecycle = RouteRanker.rank(List.of(recycled), PlanDeterminismTest.DEFAULT_POLICY);
        assertTrue(onlyRecycle.ordered().isEmpty());
        assertEquals(1, onlyRecycle.diagnostics().size());
        assertEquals(CostCodes.RECYCLE_ONLY, onlyRecycle.diagnostics().get(0).code());
        // Even a pinned recycle route is excluded when allowRecycle=false (no silent permission).
        RouteRanking pinnedForbidden = RouteRanker.rank(List.of(pinnedRecycled, normal), PlanDeterminismTest.DEFAULT_POLICY);
        assertEquals(List.of(normal), pinnedForbidden.ordered());
        assertTrue(pinnedForbidden.diagnostics().stream().anyMatch(d -> d.code().equals(CostCodes.RECYCLE_ONLY)));
        // allowRecycle=true keeps recycle routes; default RECYCLE term sorts them after non-recycle,
        // while an explicit pin outranks RECYCLE because PIN appears first in the default order.
        PlanPolicy allowRecycle = PlanDeterminismTest.policy(PlanDeterminismTest.DEFAULT_POLICY.costOrder(),
                PlanMode.AUTO, Map.of(), true, true, false);
        RouteRanking allowed = RouteRanker.rank(List.of(recycled, normal), allowRecycle);
        assertEquals(List.of(normal, recycled), allowed.ordered());
        assertTrue(allowed.diagnostics().isEmpty());
        RouteRanking pinnedFirst = RouteRanker.rank(List.of(recycled, pinnedRecycled, normal), allowRecycle);
        assertEquals(List.of(pinnedRecycled, normal, recycled), pinnedFirst.ordered());
        // A costOrder with RECYCLE before PIN makes non-recycle win even over a pinned recycle route.
        PlanPolicy recycleFirst = PlanDeterminismTest.policy(List.of(CostTerm.RECYCLE, CostTerm.PIN, CostTerm.RECIPE_ID),
                PlanMode.AUTO, Map.of(), true, true, false);
        assertEquals(List.of(normal, pinnedRecycled, recycled), RouteRanker.rank(List.of(recycled, pinnedRecycled, normal),
                recycleFirst).ordered());
        // Pins: an unpinned feasible route never satisfies a pin and is not relabelled.
        Map<ResourceKey, RecipeId> pins = Map.of(PlanDeterminismTest.STONE, recycleId);
        PlanPolicy pinnedPolicy = PlanDeterminismTest.policy(PlanDeterminismTest.DEFAULT_POLICY.costOrder(),
                PlanMode.AUTO, pins, true, true, false);
        RouteRanking unsatisfied = RouteRanker.rank(List.of(normal, recycled), pinnedPolicy);
        assertEquals(List.of(normal, recycled), unsatisfied.ordered());
        assertTrue(unsatisfied.ordered().stream().noneMatch(RouteCandidate::pinned));
        assertTrue(unsatisfied.diagnostics().stream().anyMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)
                && d.severity() == PlanSeverity.ERROR));
        RouteRanking satisfied = RouteRanker.rank(List.of(normal, pinnedRecycled), pinnedPolicy);
        assertEquals(List.of(pinnedRecycled, normal), satisfied.ordered());
        assertTrue(satisfied.diagnostics().stream().noneMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)));
        // A non-feasible candidate never enters ordered; 011/012 status evidence is propagated.
        RouteCandidate infeasiblePin = PlanDeterminismTest.candidate(recycleId, 0, "s", 0, true, true, 0, Map.of(),
                1L, 0, false, CostCodes.PIN_UNSATISFIED);
        RouteRanking failed = RouteRanker.rank(List.of(infeasiblePin, normal), pinnedPolicy);
        assertEquals(List.of(normal), failed.ordered());
        assertTrue(failed.diagnostics().stream().anyMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)));
        assertThrows(IllegalArgumentException.class, () -> RouteRanker.rank(null, pinnedPolicy));
    }
}
