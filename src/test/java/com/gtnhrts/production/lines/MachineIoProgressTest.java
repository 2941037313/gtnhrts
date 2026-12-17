package com.gtnhrts.production.lines;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.lines.ProductionLine.Mode;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MachineIoProgressTest {
    @Test
    void lateStackUpdateCreditsTheWholeWindowAndDoesNotChaseTheNextDelivery() {
        MachineIoProgress.OutputWindow window = new MachineIoProgress.OutputWindow(61, 67);
        assertEquals(34, window.received(95));
        assertEquals(0, window.received(95));
        assertEquals(2, window.received(97));
        assertEquals(31, window.remaining());
        assertEquals(31, window.received(128));
        assertEquals(0, window.remaining());
        assertEquals(0, window.received(129));
        assertEquals(0, window.received(128));
    }

    @Test
    void sharedInputChestBalancesIngredientsByRecipeRatio() {
        ItemKey copper = ItemKey.of("test:copper", 0, "铜");
        ItemKey tin = ItemKey.of("test:tin", 0, "锡");
        Map<ItemKey, Integer> needs = new LinkedHashMap<>();
        needs.put(copper, 768);
        needs.put(tin, 256);
        Map<ItemKey, Integer> totals = Map.copyOf(needs);
        for (int stack = 0; stack < 16; stack++) {
            var next = LineExecutionPolicy.feedOrder(needs, totals).iterator().next();
            assertEquals(stack % 4 == 1 ? tin : copper, next.getKey());
            needs.put(next.getKey(), next.getValue() - 64);
        }
        assertEquals(0, needs.get(copper));
        assertEquals(0, needs.get(tin));
    }

    @Test
    void manualPauseDoesNotCountAsAnIdlePipeTimeout() {
        MachineIoProgress io = new MachineIoProgress(0, 100, 30);
        io.observe(15000, false);
        io.resume();
        assertTrue(io.shouldVisit(80, 20, false, false));
        assertFalse(io.stalledAfterEmptyVisit());
        io.observe(21000, false);
        assertTrue(io.stalledAfterEmptyVisit());
    }

    @Test
    void slowHopperCanTakeMoreThanTwelveEmptyChecksBeforeReturningItems() {
        MachineIoProgress io = new MachineIoProgress(0, 800, 2048);
        long lastVisit = 0;
        int visits = 0;
        for (int tick = 1; tick <= 9000; tick++) {
            io.observe(tick, false);
            if (io.shouldVisit(tick - lastVisit, visits, false, true)) {
                assertFalse(io.stalledAfterEmptyVisit());
                visits++;
                lastVisit = tick;
            }
        }
        assertTrue(visits > 12 && visits < 50);
        io.recordTransfer();
        io.observe(20000, false);
        assertFalse(io.stalledAfterEmptyVisit());
        io.observe(30000, false);
        assertTrue(io.stalledAfterEmptyVisit());
    }

    @Test
    void activeMachineAllowsRefillAndCollectionThenGetsAnEarlyCheckOnStop() {
        MachineIoProgress io = new MachineIoProgress(0, 200, 3);
        io.observe(20000, true);
        assertFalse(io.stalledAfterEmptyVisit());
        assertFalse(io.shouldVisit(1, 0, true, false));
        assertTrue(io.shouldVisit(100, 20, true, false));
        assertTrue(io.shouldVisit(300, 30, false, false));
        io.observe(20001, false);
        assertTrue(io.shouldVisit(15, 30, false, false));
        assertFalse(io.stalledAfterEmptyVisit());
        assertFalse(io.shouldVisit(15, 30, false, false));
        io.observe(25999, false);
        assertFalse(io.stalledAfterEmptyVisit());
        io.observe(26000, false);
        assertTrue(io.stalledAfterEmptyVisit());
    }

    @Test
    void delayedDeliveryReservesOldStockAcrossVisitsAndNeverOvercollects() {
        int oldStock = 48;
        int chest = oldStock;
        int remaining = 250;
        for (int arrived : List.of(0, 1, 6, 64, 0, 0, 30, 165)) {
            chest += arrived;
            int take = LineExecutionPolicy.computeClampableHarvest(Mode.SINGLE_MACHINE_PROXY, remaining, chest, oldStock);
            assertEquals(Math.min(arrived, remaining), take);
            chest -= take;
            remaining -= take;
            assertTrue(chest >= oldStock);
        }
        assertEquals(0, remaining);
        assertEquals(oldStock + 16, chest);
        assertEquals(0, LineExecutionPolicy.computeClampableHarvest(Mode.SINGLE_MACHINE_PROXY, 20, 45, oldStock));
        assertEquals(20, LineExecutionPolicy.computeClampableHarvest(Mode.PASSIVE, 20, 45, oldStock));
        assertEquals(0, LineExecutionPolicy.computeClampableHarvest(Mode.BLACK_BOX, 20, 45, oldStock));
    }

    @Test
    void fullPortDoesNotCreatePhantomBatchesAndTopUpsOnlyCountCompleteSets() {
        ItemKey copper = ItemKey.of("test:copper", 0, "铜");
        ItemKey tin = ItemKey.of("test:tin", 0, "锡");
        Map<ItemKey, Integer> required = Map.of(copper, 192, tin, 64);
        assertEquals(0, LineExecutionPolicy.computeFullyFedBatches(64, required, required, Map.of()));
        assertEquals(0, LineExecutionPolicy.computeFullyFedBatches(64, required, Map.of(tin, 64), Map.of()));
        assertEquals(21, LineExecutionPolicy.computeFullyFedBatches(64, required, Map.of(copper, 128, tin, 20), Map.of()));
        assertEquals(64, LineExecutionPolicy.computeFullyFedBatches(64, required, Map.of(), Map.of()));
    }

    @Test
    void oneMachineRunKeepsItsOwnWaitStateAndNeverCompletesOnTimeAlone() {
        for (StationType type : List.of(StationType.GT_SINGLEBLOCK, StationType.GT_MULTIBLOCK, StationType.VANILLA_FURNACE)) {
            ItemKey input = ItemKey.of("test:dust", 0, "粉");
            ItemKey output = ItemKey.of("test:ingot", 0, "锭");
            BlockPos3 pos = new BlockPos3(2, 60, 2);
            WorldStation ws = new WorldStation(pos, type, "furnace", "测试炉", 1, 0, 0);
            RecipeStep recipe = new RecipeStep("test", RecipeStep.Kind.SMELTING, "furnace", 1, 0,
                    200, List.of(), List.of(), false, output, 1, List.of());
            ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, ws, 128,
                    128, Map.of(input, 128), List.of());
            ActiveMachineRun run = new ActiveMachineRun(stage, ws, 0);
            assertFalse(run.usesMachineIo());
            run.boundLine = ProductionLine.singleMachineProxy("furnace", "炉", pos, List.of(), List.of(), null);
            run.updateActivity(null, 30000);
            assertTrue(run.usesMachineIo());
            assertTrue(run.isReadyForVisit(null, 30000));
            assertFalse(run.machineIo().stalledAfterEmptyVisit());
            assertFalse(run.isComplete());
            run.collectedOutput = 127;
            assertFalse(run.isComplete());
            run.collectedOutput++;
            assertTrue(run.isComplete());
        }
    }
}
