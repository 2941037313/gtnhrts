package com.gtnhrts.rts.test.archcore.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionDeterminismTest {
    private static final GridPos A = new GridPos(4, 0, 1);
    private static final GridPos B = new GridPos(1, 0, 3);
    private static final GridPos C = new GridPos(2, 0, 2);
    private static final GridPos D = new GridPos(5, 0, 2);

    private static List<BuildStep> deterministicSteps(boolean reverse) {
        List<BuildStep> steps = new ArrayList<>();
        steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(A, CellAction.PLACE, "minecraft:stone", 0, null),
                ProjectionStateTest.cell(B, CellAction.PLACE, "minecraft:stone", 0, null)),
                Map.of(ProjectionStateTest.STONE, 2)));
        steps.add(ProjectionStateTest.step(1, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(C, CellAction.PLACE, "minecraft:stone", 0, null)),
                Map.of(ProjectionStateTest.IRON, 1)));
        steps.add(ProjectionStateTest.step(2, BuildStepKind.REMOVE, List.of(
                ProjectionStateTest.cell(D, CellAction.REMOVE, "minecraft:stone", 0, null)), Map.of()));
        if (reverse) {
            steps = new ArrayList<>(steps);
            Collections.reverse(steps);
            List<BuildStep> reversedCells = new ArrayList<>();
            for (BuildStep step : steps) {
                List<PlacementCell> cells = new ArrayList<>(step.cells());
                Collections.reverse(cells);
                reversedCells.add(new BuildStep(step.index(), step.kind(), cells, step.dependsOn(), step.atomic(), step.materialCost()));
            }
            steps = reversedCells;
        }
        return steps;
    }
    private static ProjectionStateTest.Fixture fixture(StockOrder order) {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.world.block(A, "minecraft:air", 0, null);
        f.world.block(B, "minecraft:stone", 0, null);
        f.world.block(C, "minecraft:air", 0, null);
        f.world.block(D, "minecraft:stone", 0, null);
        f.stockMap = order == StockOrder.FORWARD
                ? new LinkedHashMap<>(Map.of(ProjectionStateTest.STONE, 1, ProjectionStateTest.IRON, 1))
                : new LinkedHashMap<>(Map.of(ProjectionStateTest.IRON, 1, ProjectionStateTest.STONE, 1));
        return f;
    }
    private enum StockOrder { FORWARD, REVERSE }

    @Test
    void shuffledStepAndCellOrderProducesIdenticalModelHashAndCanonicalTargetOrder() {
        ProjectionStateTest.Fixture forward = fixture(StockOrder.FORWARD);
        ProjectionStateTest.Fixture reverse = fixture(StockOrder.REVERSE);
        ProjectionModel m1 = forward.derive(deterministicSteps(false));
        ProjectionModel m2 = reverse.derive(deterministicSteps(true));
        assertEquals(m1, m2);
        assertEquals(m1.modelHash(), m2.modelHash());
        assertEquals(m1.state(), m2.state());
        assertEquals(m1.issues(), m2.issues());
        assertEquals(m1.required(), m2.required());
        assertEquals(m1.available(), m2.available());
        assertEquals(m1.missing(), m2.missing());
        assertEquals(m1.blocked(), m2.blocked());
        // Cells are in canonical target x,y,z order regardless of plan traversal order.
        List<GridPos> expectedOrder = new ArrayList<>(List.of(A, B, C, D));
        expectedOrder.sort(ProjectionRules.TARGET_ORDER);
        assertEquals(expectedOrder, new ArrayList<>(m1.cells().keySet()));
        assertEquals(64, m1.modelHash().length());
        assertTrue(m1.modelHash().matches("[0-9a-f]{64}"));
        // Same request derived twice is equal with no hidden state/cache.
        assertEquals(m1, new ProjectionDeriver().derive(forward.request(deterministicSteps(false))));
        assertEquals(m1.modelHash(), new ProjectionDeriver().derive(forward.request(deterministicSteps(false))).modelHash());
        // A deterministic negative outcome: step0 needs stone2 but only1 exists; step1 still satisfies iron.
        assertTrue(m1.stale() == false);
        assertEquals(ProjectionStatus.MISSING_MATERIAL, m1.cells().get(A).status());
        assertEquals(ProjectionStatus.ALREADY_MATCHED, m1.cells().get(B).status());
        assertEquals(ProjectionStatus.PLACEABLE, m1.cells().get(C).status());
        assertEquals(ProjectionStatus.PLACEABLE, m1.cells().get(D).status());
    }

    @Test
    void hashChangesWithRelevantInputsAndExcludesObserverAndObservationTick() {
        ProjectionStateTest.Fixture f = fixture(StockOrder.FORWARD);
        ProjectionModel base = f.derive(deterministicSteps(false));
        // Observer position and stock observation tick are not part of the model hash when statuses are unchanged.
        ProjectionStateTest.Fixture moved = fixture(StockOrder.FORWARD);
        moved.config = new ProjectionConfig(new GridPos(100, -20, 50), -1, "");
        moved.stockMap = new LinkedHashMap<>(Map.of(ProjectionStateTest.IRON, 1, ProjectionStateTest.STONE, 1));
        BuildPlan basePlan = f.request(deterministicSteps(false)).plan();
        BuildSite site = f.site;
        // observedAtTick differs by constructing ProjectionStock explicitly.
        ProjectionRequest request = new ProjectionRequest(basePlan, site, moved.world, moved.protection, moved.occupancy,
                new ProjectionStock(moved.stockMap, true, 999L), moved.config);
        ProjectionModel relocated = new ProjectionDeriver().derive(request);
        assertEquals(base.modelHash(), relocated.modelHash());
        assertEquals(base, relocated);
        // A different range that changes statuses changes the hash.
        ProjectionStateTest.Fixture limited = fixture(StockOrder.FORWARD);
        limited.config = new ProjectionConfig(D, 0, "");
        ProjectionModel ranged = limited.derive(deterministicSteps(false));
        assertNotEquals(base.modelHash(), ranged.modelHash());
        assertEquals(ProjectionStatus.PLACEABLE, ranged.cells().get(D).status());
        assertEquals(ProjectionStatus.OUT_OF_RANGE, ranged.cells().get(A).status());
        // planHash change changes the hash even when cell status/material maps are identical.
        ProjectionStateTest.Fixture renamed = fixture(StockOrder.FORWARD);
        renamed.planHash = "different-plan-hash";
        assertNotEquals(base.modelHash(), renamed.derive(deterministicSteps(false)).modelHash());
        // Available stock change changes hash and result.
        ProjectionStateTest.Fixture richer = fixture(StockOrder.FORWARD);
        richer.stockMap = Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 1);
        ProjectionModel rich = richer.derive(deterministicSteps(false));
        assertNotEquals(base.modelHash(), rich.modelHash());
        assertEquals(ProjectionStatus.PLACEABLE, rich.cells().get(A).status());
        assertTrue(rich.missing().values().stream().allMatch(v -> v == 0));
        // Changing step material cost changes required/hash without changing plan cell states by identity.
        ProjectionStateTest.Fixture cheaper = fixture(StockOrder.FORWARD);
        List<BuildStep> cheaperSteps = new ArrayList<>(deterministicSteps(false));
        BuildStep s0 = cheaperSteps.get(0);
        cheaperSteps.set(0, new BuildStep(0, s0.kind(), s0.cells(), s0.dependsOn(), s0.atomic(), Map.of(ProjectionStateTest.STONE, 1)));
        ProjectionModel cheap = cheaper.derive(cheaperSteps);
        assertNotEquals(base.modelHash(), cheap.modelHash());
        assertEquals(ProjectionStatus.PLACEABLE, cheap.cells().get(A).status());
        // Same input under different worldRevision is both stale and hash-distinct.
        ProjectionStateTest.Fixture rev = fixture(StockOrder.FORWARD);
        rev.world.revision = 8L;
        ProjectionModel stale = rev.derive(deterministicSteps(false));
        assertTrue(stale.stale());
        assertNotEquals(base.modelHash(), stale.modelHash());
    }

    @Test
    void modelAndStateAreDefensivelyImmutableProjectionsOfUnchangedRequestInputs() {
        ProjectionStateTest.Fixture f = fixture(StockOrder.FORWARD);
        Map<ItemKey, Integer> mutableStock = new LinkedHashMap<>(Map.of(ProjectionStateTest.STONE, 1));
        ProjectionStock stock = new ProjectionStock(mutableStock, true, 5L);
        mutableStock.put(ProjectionStateTest.STONE, 999);
        assertEquals(1, stock.confirmedAvailable().get(ProjectionStateTest.STONE));
        assertThrows(UnsupportedOperationException.class, () -> stock.confirmedAvailable().put(ProjectionStateTest.STONE, 2));
        BuildPlan plan = f.request(deterministicSteps(false)).plan();
        BuildPlan planSnapshot = new BuildPlan(plan.planId(), plan.sourceHash(), plan.dimension(), plan.anchorCell(),
                plan.pivot(), plan.transform(), plan.array(), plan.steps(), plan.materialCost(), plan.issues(),
                plan.planHash(), plan.worldRevision());
        Map<GridPos, BlockIdentity> blocksBefore = new LinkedHashMap<>(f.world.blocks);
        Map<GridPos, Map<String, String>> configsBefore = new LinkedHashMap<>();
        for (Map.Entry<GridPos, Map<String, String>> e : f.world.configs.entrySet())
            configsBefore.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        ProjectionModel model = f.derive(deterministicSteps(false));
        assertEquals(f.site.worldRevision(), model.worldRevision());
        assertEquals(f.site.dimension(), model.dimension());
        assertEquals(model.planId(), model.state().planId());
        assertEquals(planSnapshot, f.request(deterministicSteps(false)).plan());
        assertEquals(planSnapshot, plan);
        assertEquals(blocksBefore, f.world.blocks);
        assertEquals(configsBefore, f.world.configs);
        assertThrows(UnsupportedOperationException.class, () -> model.cells().put(A, model.cells().get(A)));
        assertThrows(UnsupportedOperationException.class, () -> model.required().put(ProjectionStateTest.STONE, 9));
        assertThrows(UnsupportedOperationException.class, () -> model.available().put(ProjectionStateTest.STONE, 9));
        assertThrows(UnsupportedOperationException.class, () -> model.missing().put(ProjectionStateTest.STONE, 9));
        assertThrows(UnsupportedOperationException.class, () -> model.blocked().add(A));
        assertThrows(UnsupportedOperationException.class, () -> model.issues().add(new ProjectionIssue("RTS-BLD-033",
                Severity.WARNING, Optional.empty(), "x")));
        assertThrows(UnsupportedOperationException.class, () -> model.cells().get(A).expectedConfig().put("x", "y"));
        ProjectionSummary summary = model.summary();
        assertEquals(summary.total(), summary.placeable() + summary.alreadyMatched() + summary.missingMaterial()
                + summary.blocked() + summary.configMismatch() + summary.outOfRange());
        assertEquals(model.stale(), summary.stale());
        assertEquals(model.materialKnown(), summary.materialKnown());
        List<GridPos> expectedBlocked = model.cells().values().stream()
                .filter(c -> c.status() == ProjectionStatus.BLOCKED).map(ProjectionCell::target).toList();
        assertEquals(expectedBlocked, model.blocked());
        assertEquals(model.planId(), model.state().planId());
        assertEquals(model.stale(), model.state().stale());
        assertEquals(model.required(), model.state().required());
        assertEquals(model.available(), model.state().available());
        assertEquals(model.missing(), model.state().missing());
        assertEquals(model.blocked(), model.state().blocked());
        for (ProjectionCell cell : model.cells().values()) assertEquals(cell.status(), model.state().cells().get(cell.target()));
        assertThrows(UnsupportedOperationException.class, () -> model.state().cells().put(A, ProjectionStatus.BLOCKED));
        // Mutating fake world after derive must not alter this model; next derive observes new world without cache.
        f.world.unloaded.add(A);
        assertEquals(ProjectionStatus.MISSING_MATERIAL, model.cells().get(A).status());
        ProjectionModel afterChange = f.derive(deterministicSteps(false));
        assertEquals(ProjectionStatus.BLOCKED, afterChange.cells().get(A).status());
        assertEquals(ProjectionReason.CHUNK_UNLOADED, afterChange.cells().get(A).reason());
        assertNotEquals(model.modelHash(), afterChange.modelHash());
        f.world.unloaded.remove(A);
        assertEquals(model.modelHash(), f.derive(deterministicSteps(false)).modelHash());
    }
}
