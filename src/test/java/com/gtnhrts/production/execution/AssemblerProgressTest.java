package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AssemblerProgressTest {
    private final ItemKey part = ItemKey.of("test:part", 0, "Part");
    private final ItemKey drill = ItemKey.of("test:diamond_drill", 0, "Diamond drill");
    private final WorldStation machine = WorldStation.gtMachine(new BlockPos3(1, 64, 2),
            "gt.recipe.assembler", "Assembler", 1, 1, -1);
    private final RecipeStep recipe = new RecipeStep("drill", RecipeStep.Kind.GT_MACHINE, machine.machineId,
            1, -1, 1200, List.of(IngredientSpec.consumed(part, 1)), List.of(), false, drill, 1, List.of());
    private final ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(1, recipe, machine,
            1, 1, Map.of(part, 1), List.of());
    private final ActiveMachineRun run = new ActiveMachineRun(stage, 0);

    @Test void emptyVisitsDuringTheFirstBatchDoNotReleaseOrReloadTheAssembler() {
        run.loadedOnce = true;
        run.observeActivity(0, 20);
        assertFalse(run.waitingForFirstOutput());
        run.remainingItemsToLoad.clear();
        run.observeActivity(0, 1500);
        var plan = ProductionPlan.ok(drill, 1, List.of(stage), Map.of(), Map.of(), null);
        for (int tick = 1600; tick < 2700; tick += 100) {
            run.observeActivity(0, tick);
            assertTrue(run.waitingForFirstOutput());
            assertEquals(TaskReport.State.WORKING, JobReports.machine(plan, run, tick).state());
            assertFalse(run.hasRemainingInputsToLoad());
            assertFalse(run.canReleaseStation());
            run.lastVisitTick = tick;
        }
        run.observeActivity(0, 2700);
        assertFalse(run.waitingForFirstOutput());
        assertEquals(TaskReport.State.WAITING, JobReports.machine(plan, run, 2700).state());
        run.observeActivity(0, 2800);
        assertFalse(run.waitingForFirstOutput());
        assertFalse(run.canReleaseStation());
        run.collectedOutput = 1;
        assertTrue(run.canReleaseStation());
    }

    @Test void earlyOutputOrAnInventoryBlockStillTakesPriority() {
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(0, 1);
        run.outputBlockedByInventory = true;
        assertFalse(run.waitingForFirstOutput());
        run.outputBlockedByInventory = false;
        run.collectedOutput = 1;
        assertFalse(run.waitingForFirstOutput());
        assertTrue(run.canReleaseStation());
    }

    @Test void uncertainClicksNameTheRightStageAndRecoveryLocation() {
        var table = WorldStation.craftingStation(new BlockPos3(1, 64, 3), "Table");
        var first = new ProductionPlan.PlannedStage(0, new RecipeStep("part", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1, List.of(), List.of(), true, part, 1, List.of()),
                table, 1, 1, Map.of(), List.of());
        var plan = ProductionPlan.ok(drill, 1, List.of(first, stage), Map.of(), Map.of(), null);
        var craft = new CraftStationAction(first);
        var assemble = new MachineProcessAction(stage);
        var grid = JobReports.review(JobReports.target(plan),
                JobReports.action(plan, 0, craft, null, false, false), craft, "grid receipt");
        var input = JobReports.review(JobReports.target(plan),
                JobReports.action(plan, 1, assemble, null, true, false), assemble, "input receipt");
        assertTrue(grid.step().contains("#1/2") && grid.step().contains("Part"));
        assertTrue(grid.advice().contains("合成格") || grid.advice().contains("grid"));
        assertTrue(input.step().contains("#2/2") && input.step().contains("Assembler"));
        assertTrue(input.advice().contains("勿重复投料") || input.advice().contains("without reloading"));
        assertEquals(TaskReport.State.HELD, input.state());
        assertEquals("input receipt", input.reason());
    }
}
