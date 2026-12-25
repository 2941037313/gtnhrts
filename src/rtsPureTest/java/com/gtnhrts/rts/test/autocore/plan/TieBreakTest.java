package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.cost.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TieBreakTest {
    private static RouteCandidate candidate(RecipeId recipeId, int stageIndex, String stageId, long duration) {
        return PlanDeterminismTest.candidate(recipeId, stageIndex, stageId, 0, false, false, 0, Map.of(), duration, 1,
                true, "");
    }

    @Test
    void tieBreakComparesRecipeThenStageIndexThenStageIdThenCanonicalResource() {
        RecipeId a = new RecipeId("test:a");
        RecipeId b = new RecipeId("test:b");
        ItemKey stone = PlanDeterminismTest.STONE;
        ItemKey iron = PlanDeterminismTest.IRON;
        assertTrue(TieBreak.compare(a, 0, "s", stone, b, 0, "s", stone) < 0);
        assertTrue(TieBreak.compare(b, 0, "s", stone, a, 99, "z", iron) > 0,
                "recipeId precedes stage/resource");
        assertTrue(TieBreak.compare(a, 1, "s", stone, a, 2, "s", stone) < 0);
        assertTrue(TieBreak.compare(a, 2, "z", stone, a, 1, "a", iron) > 0);
        assertTrue(TieBreak.compare(a, 0, "a", stone, a, 0, "b", stone) < 0);
        int actual = TieBreak.compare(a, 0, "a", iron, a, 0, "a", stone);
        int expected = Integer.signum(iron.canonical().compareTo(stone.canonical()));
        assertEquals(expected, Integer.signum(actual), "actual=" + actual + " iron=" + iron.canonical()
                + " stone=" + stone.canonical());
        assertEquals(0, TieBreak.compare(a, 0, null, null, a, 0, "", null));
        assertEquals(TieBreak.key(a, 0, null, null), TieBreak.key(a, 0, "", null));
        assertNotEquals(TieBreak.key(a, 0, "s", stone), TieBreak.key(b, 0, "s", stone));
        assertNotEquals(TieBreak.key(a, 0, "s", stone), TieBreak.key(a, 1, "s", stone));
        assertNotEquals(TieBreak.key(a, 0, "s", stone), TieBreak.key(a, 0, "t", stone));
        assertNotEquals(TieBreak.key(a, 0, "s", stone), TieBreak.key(a, 0, "s", iron));
        assertTrue(TieBreak.key(a, 0, "s", stone).contains("test:a"));
        // RouteCandidate overload is a direct wrapper over the same four tie-break components.
        RouteCandidate ca = candidate(a, 0, "s", 5L);
        RouteCandidate cb = candidate(b, 0, "s", 5L);
        assertEquals(Integer.signum(TieBreak.compare(a, 0, "s", null, b, 0, "s", null)),
                Integer.signum(TieBreak.compare(ca, cb)));
        // Four-argument overload compares a tuple against the canonical empty sentinel.
        assertTrue(TieBreak.compare(a, 0, "s", stone) > 0);
    }

    @Test
    void equalCostCandidatesFallThroughToStableTieBreakIndependentOfInputOrder() {
        RecipeId recipe = PlanDeterminismTest.RECIPE_A;
        RouteCandidate c1 = candidate(recipe, 1, "b", 5L);
        RouteCandidate c2 = candidate(recipe, 0, "b", 5L);
        RouteCandidate c3 = candidate(recipe, 0, "a", 5L);
        RouteCandidate c4 = candidate(recipe, 1, "a", 5L);
        PlanPolicy policy = PlanDeterminismTest.policy(List.of(CostTerm.DURATION, CostTerm.RECIPE_ID));
        List<RouteCandidate> expected = List.of(c3, c2, c4, c1);
        List<List<RouteCandidate>> permutations = List.of(
                List.of(c1, c2, c3, c4), List.of(c4, c1, c2, c3), List.of(c2, c4, c1, c3),
                List.of(c3, c4, c1, c2));
        for (List<RouteCandidate> input : permutations) {
            RouteRanking ranking = RouteRanker.rank(input, policy);
            assertEquals(expected, ranking.ordered());
            assertTrue(ranking.diagnostics().isEmpty());
        }
        // CostModel.compare is antisymmetric and zero exactly for equal tie-break identities.
        assertTrue(CostModel.compare(c1, c2, policy) > 0);
        assertTrue(CostModel.compare(c2, c1, policy) < 0);
        assertEquals(0, CostModel.compare(c2, candidate(recipe, 0, "b", 5L), policy));
        // Candidate values differing only in unlisted terms are equal under the listed cost order.
        RouteCandidate otherIgnored = PlanDeterminismTest.candidate(recipe, 0, "b", 0, false, false, 99, Map.of(
                PlanDeterminismTest.STONE, 123L, PlanDeterminismTest.WATER, 9L), 5L, 99, true, "");
        assertEquals(0, CostModel.compare(c2, otherIgnored, policy));
    }

    @Test
    void chainedTieBreakKeysAreDistinctAndComparableInOrder() {
        RecipeId recipe = new RecipeId("test:recipe");
        List<RouteCandidate> ordered = List.of(
                PlanDeterminismTest.candidate(recipe, 0, "a", 0, false, false, 0, Map.of(), 5L, 1, true, ""),
                PlanDeterminismTest.candidate(recipe, 0, "b", 0, false, false, 0, Map.of(), 5L, 1, true, ""),
                PlanDeterminismTest.candidate(recipe, 1, "a", 0, false, false, 0, Map.of(), 5L, 1, true, ""));
        Set<String> keys = new LinkedHashSet<>();
        for (RouteCandidate candidate : ordered) keys.add(TieBreak.key(candidate.recipeId(), candidate.stageIndex(),
                candidate.stageId(), null));
        assertEquals(3, keys.size());
        assertEquals(3, new HashSet<>(keys).size());
        for (int i = 0; i < ordered.size(); i++)
            for (int j = 0; j < ordered.size(); j++) {
                int expected = Integer.compare(i, j);
                int actual = TieBreak.compare(ordered.get(i).recipeId(), ordered.get(i).stageIndex(),
                        ordered.get(i).stageId(), null, ordered.get(j).recipeId(), ordered.get(j).stageIndex(),
                        ordered.get(j).stageId(), null);
                assertEquals(Integer.signum(expected), Integer.signum(actual));
            }
    }

    @Test
    void explicitPinNeedsFeasiblePinnedCandidateAndNeverRewritesFlags() {
        RecipeId pinnedRecipe = PlanDeterminismTest.RECIPE_A;
        RecipeId otherRecipe = PlanDeterminismTest.RECIPE_B;
        ResourceKey pinKey = PlanDeterminismTest.STONE;
        PlanPolicy pinnedPolicy = PlanDeterminismTest.policy(PlanDeterminismTest.DEFAULT_POLICY.costOrder(),
                PlanMode.AUTO, Map.of(pinKey, pinnedRecipe), true, true, false);
        RouteCandidate unpinned = candidate(pinnedRecipe, 0, "s", 5L);
        RouteRanking unsatisfied = RouteRanker.rank(List.of(unpinned), pinnedPolicy);
        assertEquals(List.of(unpinned), unsatisfied.ordered());
        assertFalse(unsatisfied.ordered().get(0).pinned());
        PlanDiagnostic pinError = unsatisfied.diagnostics().stream()
                .filter(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)).findFirst().orElseThrow();
        assertEquals(PlanSeverity.ERROR, pinError.severity());
        assertEquals(-1, pinError.stageIndex());
        assertEquals(pinKey.canonical(), pinError.nodeKey());
        assertTrue(pinError.args().containsValue(pinnedRecipe.canonical()));
        // Feasible pinned matching candidate satisfies the pin.
        RouteCandidate pinned = PlanDeterminismTest.candidate(pinnedRecipe, 0, "s", 0, true, false, 0, Map.of(),
                5L, 1, true, "");
        RouteRanking satisfied = RouteRanker.rank(List.of(unpinned, pinned), pinnedPolicy);
        assertEquals(List.of(pinned, unpinned), satisfied.ordered());
        assertTrue(satisfied.ordered().get(0).pinned());
        assertTrue(satisfied.diagnostics().stream().noneMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)));
        // A pinned candidate for a different recipe does not satisfy this pin.
        RouteCandidate wrongRecipe = PlanDeterminismTest.candidate(otherRecipe, 0, "s", 0, true, false, 0, Map.of(),
                5L, 1, true, "");
        RouteRanking wrong = RouteRanker.rank(List.of(wrongRecipe, unpinned), pinnedPolicy);
        assertTrue(wrong.diagnostics().stream().anyMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)));
        // Infeasible pinned candidates cannot satisfy a pin and remain excluded from ordered.
        RouteCandidate infeasiblePinned = PlanDeterminismTest.candidate(pinnedRecipe, 0, "s", 0, true, false, 0,
                Map.of(), 5L, 1, false, CostCodes.PIN_UNSATISFIED);
        RouteRanking failed = RouteRanker.rank(List.of(infeasiblePinned), pinnedPolicy);
        assertTrue(failed.ordered().isEmpty());
        assertTrue(failed.diagnostics().stream().allMatch(d -> d.code().equals(CostCodes.PIN_UNSATISFIED)));
        // RouteRanking defensively rejects an infeasible candidate in ordered and copies sorting.
        assertThrows(IllegalArgumentException.class, () -> new RouteRanking(List.of(infeasiblePinned), List.of()));
        assertThrows(UnsupportedOperationException.class, () -> satisfied.ordered().add(unpinned));
        assertThrows(UnsupportedOperationException.class, () -> satisfied.diagnostics().clear());
    }
}
