package com.gtnhrts.rts.test.archcore.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionMaterialTest {
    private static final GridPos A = new GridPos(1, 0, 0);
    private static final GridPos B = new GridPos(2, 0, 0);
    private static final GridPos C = new GridPos(3, 0, 0);
    private static final GridPos D = new GridPos(4, 0, 0);

    @Test
    void wholeStepMaterialIsChargedOnceForPartialCompletionAndShortageOnlyDegradesThatStep() {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.world.block(A, "minecraft:stone", 0, null);
        f.world.block(B, "minecraft:air", 0, null);
        f.world.block(C, "minecraft:glass", 0, null);
        f.world.block(D, "minecraft:stone", 0, null);
        f.world.cfg(D, Map.of("tier", "1"));
        f.stockMap = new LinkedHashMap<>(Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 1, ProjectionStateTest.GOLD, 0));
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(A, CellAction.PLACE, "minecraft:stone", 0, null),
                ProjectionStateTest.cell(B, CellAction.PLACE, "minecraft:stone", 0, null)),
                Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 1)));
        f.steps.add(ProjectionStateTest.step(1, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(C, CellAction.PLACE, "minecraft:glass", 0, null)),
                Map.of(ProjectionStateTest.GOLD, 99)));
        f.steps.add(ProjectionStateTest.step(2, BuildStepKind.CONFIGURE, List.of(
                ProjectionStateTest.cell(D, CellAction.CONFIGURE, "minecraft:stone", 0, Map.of("tier", "2"))),
                Map.of(ProjectionStateTest.STONE, 1)));
        ProjectionModel model = f.derive();
        // Only steps with pending cells contribute: step0 full cost + step2 full cost; matched-only step1 ignored.
        assertEquals(Map.of(ProjectionStateTest.STONE, 3, ProjectionStateTest.IRON, 1), model.required());
        assertEquals(Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 1, ProjectionStateTest.GOLD, 0), model.available());
        assertEquals(1, model.missing().get(ProjectionStateTest.STONE));
        assertEquals(0, model.missing().get(ProjectionStateTest.IRON));
        assertFalse(model.missing().containsKey(ProjectionStateTest.GOLD));
        assertEquals(ProjectionStatus.ALREADY_MATCHED, model.cells().get(A).status());
        assertEquals(ProjectionStatus.PLACEABLE, model.cells().get(B).status());
        assertEquals(ProjectionStatus.ALREADY_MATCHED, model.cells().get(C).status());
        ProjectionCell degraded = model.cells().get(D);
        assertEquals(ProjectionStatus.MISSING_MATERIAL, degraded.status());
        assertEquals(ProjectionReason.MISSING_MATERIAL, degraded.reason());
        assertEquals("RTS-BLD-033", degraded.code());
        assertTrue(degraded.detail().contains("step=2"));
        assertTrue(model.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-033") && i.target().equals(Optional.of(D))));
        assertEquals(1, model.summary().placeable());
        assertEquals(2, model.summary().alreadyMatched());
        assertEquals(1, model.summary().missingMaterial());
        assertEquals(0, model.summary().configMismatch());
        assertEquals(4, model.summary().total());
        assertTrue(model.materialKnown());
        assertFalse(model.required().containsKey(ProjectionStateTest.GOLD));
        // API state keeps exact maps and statuses.
        ProjectionState state = model.state();
        assertEquals(Map.of(A, ProjectionStatus.ALREADY_MATCHED, B, ProjectionStatus.PLACEABLE,
                C, ProjectionStatus.ALREADY_MATCHED, D, ProjectionStatus.MISSING_MATERIAL), state.cells());
        assertEquals(model.required(), state.required());
        assertEquals(model.available(), state.available());
        assertEquals(model.missing(), state.missing());
    }

    @Test
    void unknownStockIgnoresNumbersDegradesAllPendingAndNeverClaimsKnownShortage() {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.stockKnown = false;
        f.stockMap = Map.of(ProjectionStateTest.STONE, 999, ProjectionStateTest.IRON, 999);
        f.world.block(A, "minecraft:stone", 0, null);
        f.world.block(B, "minecraft:air", 0, null);
        f.world.block(C, "minecraft:stone", 0, null);
        f.world.cfg(C, Map.of("tier", "1"));
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(A, CellAction.PLACE, "minecraft:stone", 0, null),
                ProjectionStateTest.cell(B, CellAction.PLACE, "minecraft:stone", 0, null)),
                Map.of(ProjectionStateTest.STONE, 2)));
        f.steps.add(ProjectionStateTest.step(1, BuildStepKind.CONFIGURE, List.of(
                ProjectionStateTest.cell(C, CellAction.CONFIGURE, "minecraft:stone", 0, Map.of("tier", "2"))),
                Map.of(ProjectionStateTest.IRON, 3)));
        ProjectionModel model = f.derive();
        assertFalse(model.materialKnown());
        assertFalse(model.summary().materialKnown());
        assertTrue(model.available().isEmpty());
        assertEquals(Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 3), model.required());
        assertEquals(model.required(), model.missing());
        assertEquals(ProjectionStatus.ALREADY_MATCHED, model.cells().get(A).status());
        assertEquals(ProjectionStatus.MISSING_MATERIAL, model.cells().get(B).status());
        assertEquals(ProjectionReason.STOCK_UNKNOWN, model.cells().get(B).reason());
        assertEquals("RTS-BLD-033", model.cells().get(B).code());
        assertEquals("stock-unknown", model.cells().get(B).detail());
        assertEquals(ProjectionStatus.MISSING_MATERIAL, model.cells().get(C).status());
        assertEquals(ProjectionReason.STOCK_UNKNOWN, model.cells().get(C).reason());
        assertEquals("stock-unknown", model.cells().get(C).detail());
        assertEquals(2, model.issues().stream().filter(i -> i.code().equals("RTS-BLD-033") && i.detail().equals("stock-unknown")).count());
        assertEquals(2, model.summary().missingMaterial());
        assertEquals(1, model.summary().alreadyMatched());
        assertEquals(0, model.summary().placeable());
        assertEquals(0, model.summary().configMismatch());
        assertEquals(model.missing(), model.state().missing());
        // Known=false with no pending material is still explicitly unknown, with no fake shortage issues.
        ProjectionStateTest.Fixture none = new ProjectionStateTest.Fixture();
        none.stockKnown = false;
        none.world.block(A, "minecraft:stone", 0, null);
        none.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, ProjectionStateTest.cell(A, CellAction.PLACE,
                "minecraft:stone", 0, null), Map.of(ProjectionStateTest.STONE, 4)));
        ProjectionModel noPending = none.derive();
        assertFalse(noPending.materialKnown());
        assertTrue(noPending.required().isEmpty());
        assertTrue(noPending.missing().isEmpty());
        assertTrue(noPending.issues().isEmpty());
    }

    @Test
    void runningPoolConsumesStepsAndFailedStepDoesNotDeduct() {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.stockMap = Map.of(ProjectionStateTest.STONE, 5, ProjectionStateTest.IRON, 1);
        for (GridPos p : List.of(A, B, C)) f.world.block(p, "minecraft:air", 0, null);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, ProjectionStateTest.cell(A, CellAction.PLACE,
                "minecraft:stone", 0, null), Map.of(ProjectionStateTest.STONE, 4)));
        f.steps.add(ProjectionStateTest.step(1, BuildStepKind.PLACE, ProjectionStateTest.cell(B, CellAction.PLACE,
                "minecraft:stone", 0, null), Map.of(ProjectionStateTest.STONE, 3)));
        f.steps.add(ProjectionStateTest.step(2, BuildStepKind.PLACE, ProjectionStateTest.cell(C, CellAction.PLACE,
                "minecraft:iron_ingot", 0, null), Map.of(ProjectionStateTest.IRON, 1)));
        ProjectionModel model = f.derive();
        assertEquals(ProjectionStatus.PLACEABLE, model.cells().get(A).status());
        assertEquals(ProjectionStatus.MISSING_MATERIAL, model.cells().get(B).status());
        assertEquals(ProjectionStatus.PLACEABLE, model.cells().get(C).status());
        assertEquals(Map.of(ProjectionStateTest.STONE, 7, ProjectionStateTest.IRON, 1), model.required());
        assertEquals(Map.of(ProjectionStateTest.STONE, 5, ProjectionStateTest.IRON, 1), model.available());
        assertEquals(2, model.missing().get(ProjectionStateTest.STONE));
        assertEquals(0, model.missing().get(ProjectionStateTest.IRON));
        assertEquals(2, model.summary().placeable());
        assertEquals(1, model.summary().missingMaterial());
        // A failed multi-item step leaves every pool item untouched for later steps.
        ProjectionStateTest.Fixture g = new ProjectionStateTest.Fixture();
        g.stockMap = Map.of(ProjectionStateTest.STONE, 5, ProjectionStateTest.IRON, 1);
        for (GridPos p : List.of(A, B)) g.world.block(p, "minecraft:air", 0, null);
        g.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, ProjectionStateTest.cell(A, CellAction.PLACE,
                "minecraft:stone", 0, null), Map.of(ProjectionStateTest.STONE, 1, ProjectionStateTest.IRON, 2)));
        g.steps.add(ProjectionStateTest.step(1, BuildStepKind.PLACE, ProjectionStateTest.cell(B, CellAction.PLACE,
                "minecraft:stone", 0, null), Map.of(ProjectionStateTest.STONE, 1)));
        ProjectionModel multi = g.derive();
        assertEquals(ProjectionStatus.MISSING_MATERIAL, multi.cells().get(A).status());
        assertEquals(ProjectionStatus.PLACEABLE, multi.cells().get(B).status());
        assertEquals(Map.of(ProjectionStateTest.STONE, 2, ProjectionStateTest.IRON, 2), multi.required());
        assertEquals(0, multi.missing().get(ProjectionStateTest.STONE));
        assertEquals(1, multi.missing().get(ProjectionStateTest.IRON));
    }
}
