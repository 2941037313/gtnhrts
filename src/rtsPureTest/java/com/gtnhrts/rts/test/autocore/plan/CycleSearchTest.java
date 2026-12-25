package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionKind;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CycleSearchTest {

    @Test
    void selfConsumingRecipeIsRejectedWithoutInfiniteRecursion() {
        ItemKey a = PlanFixtures.item("self_a");
        Recipe recipe = PlanFixtures.recipe("r:self", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(a, 1)),
                List.of(PlanFixtures.guaranteed(a, 1)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(a, 1), Map.of(), List.of(recipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(RouteRejectionReason.SELF_LOOP)
                || f.routeRejects().contains(RouteRejectionReason.TARGET_PROTECTED)));
    }

    @Test
    void twoKeyCycleIsCutAtTheRepeatedActiveKey() {
        ItemKey a = PlanFixtures.item("cycle_a");
        ItemKey b = PlanFixtures.item("cycle_b");
        Recipe makeA = PlanFixtures.recipe("r:make_a", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(b, 1)), List.of(PlanFixtures.guaranteed(a, 1)));
        Recipe makeB = PlanFixtures.recipe("r:make_b", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(a, 1)), List.of(PlanFixtures.guaranteed(b, 1)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(a, 1), Map.of(), List.of(makeA, makeB),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.failures().stream().anyMatch(f -> f.steps().contains("cycle")));
        assertTrue(draft.nodesVisited() > 0);
    }

    @Test
    void depthBudgetStopsAsBudgetNotCycleOrShortage() {
        ItemKey a = PlanFixtures.item("depth_a");
        ItemKey b = PlanFixtures.item("depth_b");
        Recipe makeA = PlanFixtures.recipe("r:depth_a", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(b, 1)), List.of(PlanFixtures.guaranteed(a, 1)));
        Recipe makeB = PlanFixtures.recipe("r:depth_b", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(a, 1)), List.of(PlanFixtures.guaranteed(b, 1)));
        PlanBudget budget = new PlanBudget(1, 1_000, 0L, 100, 100, 100);
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(a, 1), Map.of(), PlanFixtures.catalog(makeA, makeB),
                List.of(PlanFixtures.station("s1")), PlanFixtures.policy(), budget,
                new com.gtnhrts.rts.api.world.Observation(10L, 1L, "test",
                        com.gtnhrts.rts.api.world.Confidence.OBSERVED)));
        assertEquals(SearchOutcome.BUDGET, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.failures().isEmpty());
        assertTrue(draft.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-016")));
    }

    @Test
    void recycleIsRejectedByDefaultAllowedOnlyWhenEnabledAndPinned() {
        ItemKey product = PlanFixtures.item("recycled");
        ItemKey scrap = PlanFixtures.item("scrap");
        Recipe recycle = PlanFixtures.recipeWith("r:recycle", PlanFixtures.goodGroup(),
                RecipeKind.MACHINE, List.of(PlanFixtures.consume(scrap, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null,
                Set.of(RecipeFlag.RECYCLE));
        PlanCoreDraft rejected = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(scrap, 1), List.of(recycle),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, rejected.outcome());
        assertTrue(rejected.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(RouteRejectionReason.RECYCLE_DISABLED)));

        PlanPolicy enabledNotPinned = PlanFixtures.policy(PlanMode.AUTO, Map.of(), true, true, false);
        PlanCoreDraft  notPinned = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(scrap, 1), PlanFixtures.catalog(recycle),
                List.of(PlanFixtures.station("s1")), enabledNotPinned));
        assertEquals(SearchOutcome.EXHAUSTED, notPinned.outcome());
        assertTrue(notPinned.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(RouteRejectionReason.RECYCLE_NOT_PINNED)));

        PlanPolicy pinned = PlanFixtures.policy(PlanMode.AUTO,
                Map.of(product, RecipeId.parse("r:recycle")), true, true, false);
        PlanCoreDraft allowed = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(scrap, 1), PlanFixtures.catalog(recycle),
                List.of(PlanFixtures.station("s1")), pinned));
        assertEquals(SearchOutcome.READY, allowed.outcome());
        assertEquals(1, allowed.stages().size());
        assertTrue(allowed.stages().get(0).flags().contains(StageFlag.RECYCLE));
    }

    @Test
    void reservedToolKeysCannotBeConsumedByNestedRoute() {
        ItemKey product = PlanFixtures.item("tool_product");
        ItemKey intermediate = PlanFixtures.item("tool_intermediate");
        ItemKey tool = PlanFixtures.item("reusable_tool");
        Recipe goal = PlanFixtures.recipe("r:tool_goal", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(intermediate, 1), PlanFixtures.tool(tool, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Recipe consumesTool = PlanFixtures.recipe("r:tool_bad", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(tool, 1)),
                List.of(PlanFixtures.guaranteed(intermediate, 1)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(tool, 1),
                List.of(goal, consumesTool), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertTrue(draft.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(RouteRejectionReason.RESERVED_TOOL_PROTECTED)));
        assertTrue(draft.stages().isEmpty());
    }
}
