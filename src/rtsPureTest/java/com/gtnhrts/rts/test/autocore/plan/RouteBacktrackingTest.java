package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.autocore.plan.core.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RouteBacktrackingTest {

    @Test
    void failedRouteRollsBackStockAndAllowsNextRecipeToSucceed() {
        ItemKey raw = PlanFixtures.item("bt_raw");
        ItemKey product = PlanFixtures.item("bt_product");
        ItemKey absentTool = PlanFixtures.item("bt_absent_tool");
        Recipe bad = PlanFixtures.recipe("r:a_bad", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.tool(absentTool, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Recipe good = PlanFixtures.recipe("r:b_good", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanRequest request = PlanFixtures.request(new Goal(product, 1),
                PlanFixtures.stock(raw, 1), List.of(bad, good),
                List.of(PlanFixtures.station("s1")));
        PlanCoreDraft first = new PlanCoreSolver().solve(request);
        PlanCoreDraft second = new PlanCoreSolver().solve(request);
        assertEquals(SearchOutcome.READY, first.outcome());
        assertEquals(first, second);
        assertEquals(1, first.stages().size());
        assertEquals("r:b_good", first.stages().get(0).recipeId().canonical());
        assertEquals(Map.of(raw, 1), first.baseResourcesUsed());
        assertTrue(first.edges().isEmpty());
    }

    @Test
    void onlyEligibleStationIsSelectedAndWrongGroupIsReported() {
        ItemKey raw = PlanFixtures.item("station_raw");
        ItemKey product = PlanFixtures.item("station_product");
        Recipe recipe = PlanFixtures.recipe("r:station", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft selected = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(recipe),
                List.of(PlanFixtures.station("bad", "group:wrong"),
                        PlanFixtures.station("good", PlanFixtures.goodGroup()))));
        assertEquals(SearchOutcome.READY, selected.outcome());
        assertEquals("good", selected.stages().get(0).preferredStation().orElseThrow().value());

        PlanCoreDraft none = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(recipe),
                List.of(PlanFixtures.station("bad", "group:wrong"))));
        assertEquals(SearchOutcome.EXHAUSTED, none.outcome());
        assertTrue(none.failures().stream().anyMatch(f -> f.stationRejects().stream()
                .anyMatch(r -> r.field().equals("machine_group"))));
    }

    @Test
    void stationEligibilityReportsEveryUnsatisfiedCapabilityField() {
        ItemKey raw = PlanFixtures.item("elig_raw");
        ItemKey product = PlanFixtures.item("elig_product");
        RecipeConditions conditions = new RecipeConditions(5, 500, true, 9, List.of(),
                Set.of("other:machine"), false, false);
        Recipe recipe = PlanFixtures.recipeWith("r:demand", PlanFixtures.goodGroup(),
                RecipeKind.MACHINE, List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)), conditions, null, Set.of());
        Station station = PlanFixtures.station("s", PlanFixtures.goodGroup(), 2,
                Evidence.CONFIRMED, TriState.YES, TriState.YES, true, Set.of(1, 2), false,
                16, 16);
        StationEligibility.Assessment assessment = StationEligibility.assess(station, recipe,
                PlanFixtures.policy());
        assertFalse(assessment.eligible());
        Set<String> fields = assessment.rejects().stream().map(StationReject::field)
                .collect(Collectors.toSet());
        assertEquals(Set.of("allowed_machine_id", "circuit", "cleanroom", "heat", "tier"),
                fields);
    }

    @Test
    void unknownStructureNeedsPolicyAndMarksStageWhileHardNoIsNeverAllowed() {
        ItemKey raw = PlanFixtures.item("unverified_raw");
        ItemKey product = PlanFixtures.item("unverified_product");
        Recipe recipe = PlanFixtures.recipe("r:unverified", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station unknown = PlanFixtures.station("s-unknown", PlanFixtures.goodGroup(), 2,
                Evidence.CONFIRMED, TriState.UNKNOWN, TriState.YES, true, Set.of(1), false,
                16, 16);
        PlanCoreDraft denied = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(recipe),
                List.of(unknown)));
        assertEquals(SearchOutcome.EXHAUSTED, denied.outcome());
        assertTrue(denied.failures().stream().anyMatch(f -> f.stationRejects().stream()
                .anyMatch(r -> r.field().equals("structure_unknown"))));

        PlanPolicy allow = PlanFixtures.policy(PlanMode.AUTO, Map.of(), false, true, true);
        PlanCoreDraft allowed = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(unknown), allow));
        assertEquals(SearchOutcome.READY, allowed.outcome());
        assertTrue(allowed.stages().get(0).flags().contains(StageFlag.UNVERIFIED_STATION));

        Station hardNo = PlanFixtures.station("s-no", PlanFixtures.goodGroup(), 2,
                Evidence.CONFIRMED, TriState.NO, TriState.YES, true, Set.of(1), false, 16, 16);
        PlanCoreDraft never = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(hardNo), allow));
        assertEquals(SearchOutcome.EXHAUSTED, never.outcome());

        Station maintenanceNo = PlanFixtures.station("s-maint", PlanFixtures.goodGroup(), 2,
                Evidence.CONFIRMED, TriState.YES, TriState.NO, true, Set.of(1), false, 16, 16);
        PlanCoreDraft neverMaint = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(maintenanceNo), allow));
        assertEquals(SearchOutcome.EXHAUSTED, neverMaint.outcome());
    }

    @Test
    void zeroBudgetAndCancellationProduceEmptyNonShortageDrafts() {
        ItemKey raw = PlanFixtures.item("budget_raw");
        ItemKey product = PlanFixtures.item("budget_product");
        Recipe recipe = PlanFixtures.recipe("r:budget", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanBudget noNodes = new PlanBudget(1, 0, 0L, 10, 10, 10);
        PlanCoreDraft budget = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(PlanFixtures.station("s1")), PlanFixtures.policy(), noNodes,
                new Observation(10L, 1L, "test",
                        com.gtnhrts.rts.api.world.Confidence.OBSERVED)));
        assertEquals(SearchOutcome.BUDGET, budget.outcome());
        assertTrue(budget.stages().isEmpty() && budget.failures().isEmpty()
                && budget.baseResourcesUsed().isEmpty());
        assertTrue(budget.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-016")));

        PlanCoreHooks cancel = new PlanCoreHooks() {
            @Override
            public SearchGuard guard() {
                return new CancellingGuard();
            }
        };
        PlanCoreDraft cancelled = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(recipe),
                List.of(PlanFixtures.station("s1"))), cancel);
        assertEquals(SearchOutcome.CANCELLED, cancelled.outcome());
        assertTrue(cancelled.stages().isEmpty() && cancelled.failures().isEmpty());
        assertTrue(cancelled.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-017")));
    }

    @Test
    void manualTreeWithoutPinWaitsAndWithPinBuildsThePlan() {
        ItemKey raw = PlanFixtures.item("manual_raw");
        ItemKey product = PlanFixtures.item("manual_product");
        Recipe recipe = PlanFixtures.recipe("r:manual", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanPolicy manual = PlanFixtures.policy(PlanMode.MANUAL_TREE, Map.of(), false, true, false);
        PlanCoreDraft waiting = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(PlanFixtures.station("s1")), manual));
        assertEquals(SearchOutcome.WAITING_FOR_SELECTION, waiting.outcome());
        assertTrue(waiting.stages().isEmpty() && waiting.failures().isEmpty());

        PlanPolicy pinned = PlanFixtures.policy(PlanMode.MANUAL_TREE,
                Map.of(product, RecipeId.parse("r:manual")), false, true, false);
        PlanCoreDraft ready = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), PlanFixtures.catalog(recipe),
                List.of(PlanFixtures.station("s1")), pinned));
        assertEquals(SearchOutcome.READY, ready.outcome());
        assertEquals("r:manual", ready.stages().get(0).recipeId().canonical());
    }

    private static final class CancellingGuard implements SearchGuard {
        @Override
        public void reset() {
        }

        @Override
        public void beginNode(int depth, String nodeKey) {
        }

        @Override
        public void checkpoint(String nodeKey) {
        }

        @Override
        public void checkCandidates(int count) {
        }

        @Override
        public void checkAlternatives(int count) {
        }

        @Override
        public void checkStages(int count) {
        }

        @Override
        public boolean stopped() {
            return true;
        }

        @Override
        public SearchOutcome outcome() {
            return SearchOutcome.CANCELLED;
        }
    }
}
