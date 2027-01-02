package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SharedBlastFurnaceTest {
    private static final ItemKey DUST = ItemKey.of("test:stainless_dust");
    private static final ItemKey INGOT = ItemKey.of("test:stainless_ingot");
    private static final ItemKey OXYGEN = ItemKey.fluid("oxygen");
    private static final BlockPos3 BUS = new BlockPos3(14, 68, 73);
    private static final BlockPos3 LEFT = new BlockPos3(13, 68, 73);
    private static final BlockPos3 RIGHT = new BlockPos3(15, 68, 73);
    private static final RecipeStep STEEL = new RecipeStep("stainless", RecipeStep.Kind.GT_MACHINE,
            "gt.recipe.blastfurnace", 3, 11, 1700, false, false, 1200,
            List.of(IngredientSpec.consumed(DUST, 1), IngredientSpec.circuit(11),
                    IngredientSpec.consumed(OXYGEN, 1000)), null, false, INGOT, 1, List.of());

    private static WorldStation furnace(int x, int z, BlockPos3 bus, BlockPos3 hatch) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 68, z), STEEL.machineId, "EBF", 3, 1000, 1801, false,
                List.of("gt:fl_in_mb=32000"), List.of(bus), List.of(new BlockPos3(x == 13 ? 12 : 16, 68, 73)),
                List.of(hatch), List.of());
    }

    private static final List<WorldStation> GROUP = List.of(furnace(13, 71, BUS, LEFT), furnace(15, 75, BUS, RIGHT),
            furnace(15, 71, BUS, RIGHT), furnace(13, 75, BUS, LEFT));

    private static ProductionPlan plan(int count, List<WorldStation> machines) {
        var plan = ProductionPlanner.plan(INGOT, count, true, Map.of(DUST, count, OXYGEN, count * 1000),
                machines, item -> INGOT.equals(item) ? List.of(STEEL) : List.of(), Map.of(), null);
        assertTrue(plan.success, plan.summary);
        return plan;
    }

    @Test void fourControllersUseTwoPhysicalHatchesInOneWave() {
        for (int count : new int[]{48, 64}) {
            var plan = plan(count, GROUP);
            assertEquals(1, plan.stages.size());
            var stage = plan.stages.get(0);
            var batch = new MultiblockBatch(stage, GROUP);
            assertEquals(List.of(BUS), batch.buses);
            assertEquals(List.of(LEFT, RIGHT), batch.hatches);
            assertEquals(count, batch.limit(BUS, DUST, count));
            assertEquals(count * 500, batch.limit(LEFT, OXYGEN, count * 1000));
            assertEquals(count * 500, batch.limit(RIGHT, OXYGEN, count * 1000));
        }
    }

    @Test void sharedHatchesCountOnceAndDoNotMultiplyByControllerCount() {
        assertEquals(List.of(64, 16), plan(80, GROUP).stages.stream().map(s -> s.batches).toList());
        assertEquals(2, plan(48, List.of(GROUP.get(0), GROUP.get(3))).stages.size());
    }

    private static ActiveMachineRun run(int count, int later) {
        var run = new ActiveMachineRun(plan(count, GROUP).stages.get(0), 0);
        run.parallel = new MultiblockBatch(run.stage, GROUP);
        run.sharedFluidDemandMb.put("oxygen", later);
        return run;
    }

    private static boolean canPour(ActiveMachineRun run, BlockPos3 hatch, int carried) {
        int need = run.parallel.limit(hatch, OXYGEN, run.remainingFluidsToLoad.get(OXYGEN));
        int capacity = run.parallel.owner(hatch).inputFluidVolume(0);
        return FluidGuiHelper.fitsHatchDemand(run, "oxygen", need, capacity, carried, carried);
    }

    @Test void oneEightBucketCellCoversBothFourBucketHatchesEvenWithLaterOrders() {
        for (var port : List.of(LEFT, RIGHT)) {
            var run = run(8, 88000);
            assertTrue(canPour(run, port, 8000));
            assertTrue(canPour(run, port, 8001));
            assertEquals(8000, run.confirmFluidInput(port, OXYGEN, 8000, null));
            assertEquals(0, run.remainingFluidsToLoad.get(OXYGEN));
            assertFalse(run.hasFluidReturns());
            assertEquals(0, run.parallel.limit(LEFT, OXYGEN, 8000));
            assertEquals(0, run.parallel.limit(RIGHT, OXYGEN, 8000));
        }
    }

    @Test void verifiedSurplusCanAvoidDecantWithoutSpendingTheNextStagesOxygen() {
        // 日志中的旧计划：32 + 16。水槽发出 64000，但服务端只收了 32000。
        var run = run(32, 16000);
        assertTrue(canPour(run, LEFT, 64000));
        int actual = MachineProcessAction.InputTopUpLogic.confirmedPour(64000, 64000, 32000, 0);
        assertEquals(32000, actual);
        int credited = run.parallel.confirmPour(LEFT, OXYGEN, 32000, actual);
        assertEquals(16000, credited);
        run.remainingFluidsToLoad.put(OXYGEN, 32000 - credited);
        run.committedFluidDemandMb.put("oxygen", 16000);
        assertFalse(canPour(run, RIGHT, 32000));
        assertEquals(16000, run.parallel.reassignToFedFurnaces(RIGHT, OXYGEN, 16000));
        assertEquals(0, run.parallel.reassignToFedFurnaces(RIGHT, OXYGEN, 16000));
        assertEquals(16000, run.sharedFluidDemandMb.get("oxygen"));
    }

    @Test void lastSixteenCanRunFromOneTankWithoutPlacingItOnTheGround() {
        var run = run(16, 0);
        assertTrue(canPour(run, RIGHT, 32000));
        assertEquals(0, run.parallel.reassignToFedFurnaces(LEFT, OXYGEN, 8000));
        assertEquals(8000, run.parallel.confirmPour(RIGHT, OXYGEN, 16000, 32000));
        assertEquals(8000, run.parallel.reassignToFedFurnaces(LEFT, OXYGEN, 8000));
        assertTrue(canPour(run(16, 16000), RIGHT, 32000));
    }

    @Test void splitTheReturnBetweenActualReceiptAndOneMoreCycle() {
        var run = run(16, 0);
        run.confirmFluidInput(LEFT, OXYGEN, 32000, null);
        run.confirmFluidInput(RIGHT, OXYGEN, 32000, null);
        var batch = run.parallel;
        batch.settleReturn(LEFT, 15000, 1000);
        assertEquals(16000, batch.settledAt(LEFT));
        assertEquals(32000, batch.sharedReturnMb());
        batch.received(RIGHT, 32000);
        assertFalse(run.hasFluidReturns());
    }

    @Test void sharedReturnsUseActualPoursMinusReassignedBatches() {
        var run = run(16, 0);
        assertEquals(8000, run.confirmFluidInput(RIGHT, OXYGEN, 32000, null));
        var batch = run.parallel;
        assertEquals(24000, batch.sharedReturnMb());
        assertEquals(8000, batch.reassignToFedFurnaces(LEFT, OXYGEN, 8000));
        assertEquals(16000, batch.sharedReturnMb());
        assertTrue(run.hasFluidReturns());
        assertFalse(batch.canReturn(RIGHT, 32000, 16001));
        assertFalse(batch.canReturn(RIGHT, 32000, 15999));
        assertTrue(batch.canReturn(RIGHT, 32000, 16000));
        batch.received(RIGHT, 144);
        assertTrue(batch.canReturn(RIGHT, 32000, 15856));
        assertFalse(batch.canReturn(RIGHT, 32000, 16000));
        assertThrows(IllegalArgumentException.class, () -> batch.received(RIGHT, 15857));
        batch.received(RIGHT, 15856);
        assertFalse(run.hasFluidReturns());
    }

    @Test void sharedOutputAllowsOneFurnaceToRunExtraWholeBatches() {
        var run = run(48, 0);
        run.confirmFluidInput(LEFT, OXYGEN, 32000, null);
        run.confirmFluidInput(RIGHT, OXYGEN, 32000, null);
        var batch = run.parallel;
        assertEquals(16000, batch.sharedReturnMb());
        assertTrue(batch.canReturn(LEFT, 32000, 10000));
        batch.received(LEFT, 10000);
        assertFalse(batch.canReturn(RIGHT, 32000, 8000));
        assertTrue(batch.canReturn(RIGHT, 32000, 6000));
        batch.received(RIGHT, 6000);
        assertFalse(run.hasFluidReturns());
    }

    @Test void interruptedSharedHatchesOnlyRefundTheGroupTotal(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var run = run(48, 0);
        run.confirmFluidInput(LEFT, OXYGEN, 32000, null);
        run.confirmFluidInput(RIGHT, OXYGEN, 32000, null);
        var snapshot = new JobRecoveryManager.RecoverySnapshot(INGOT, 48, 0, false, List.of(), 10)
                .withFluidBalances(JobRecoveryManager.balances(List.of(run)));
        var file = dir.resolve("handoff").toFile();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertTrue(restored.needsHarvest());
        assertEquals(snapshot.fluidBalances, restored.fluidBalances);
        var balances = new java.util.ArrayList<>(restored.fluidBalances);
        assertTrue(balances.get(0).canReclaim(10000));
        balances.get(0).settle(balances, 10000);
        assertFalse(balances.get(1).canReclaim(8000));
        assertFalse(balances.get(1).canReclaim(5999));
        assertTrue(balances.get(1).canReclaim(6000));
        balances.get(1).settle(balances, 6000);
        assertFalse(restored.withFluidBalances(balances).needsHarvest());
        assertFalse(balances.get(0).canReclaim(1000));
    }

    @Test void balancedSupplyStillUsesBothHatchesAndOnlyWholeBatchesCanMove() {
        var run = run(48, 0);
        assertTrue(canPour(run, LEFT, 64000));
        int credited = run.parallel.confirmPour(LEFT, OXYGEN, 48000, 32000);
        assertEquals(24000, credited);
        run.remainingFluidsToLoad.put(OXYGEN, 48000 - credited);
        assertTrue(canPour(run, RIGHT, 32000));
        assertEquals(24000, run.parallel.confirmPour(RIGHT, OXYGEN, 24000, 32000));
        assertEquals(0, run.parallel.limit(RIGHT, OXYGEN, 24000));
        assertEquals(0, run.parallel.shareableExtra(OXYGEN, 8000, 8999));
        assertEquals(1000, run.parallel.shareableExtra(OXYGEN, 8000, 9500));
    }

    @Test void exactStockCoversUnequalHatchesInEitherVisitOrder() {
        // 48 桶恰好够 48 锭。一个仓实际接收 32 桶，另一个只剩 16 桶，缺口必须恰为 8 批。
        for (var first : List.of(LEFT, RIGHT)) {
            var second = first.equals(LEFT) ? RIGHT : LEFT;
            var run = run(48, 0);
            assertTrue(canPour(run, first, 48000));
            int left = 48000 - run.parallel.confirmPour(first, OXYGEN, 48000, 32000);
            run.remainingFluidsToLoad.put(OXYGEN, left);
            assertTrue(canPour(run, second, 16000));
            left -= run.parallel.confirmPour(second, OXYGEN, left, 16000);
            assertEquals(8000, left);
            assertEquals(8000, run.parallel.reassignToFedFurnaces(second, OXYGEN, left));
            assertEquals(0, run.parallel.limit(second, OXYGEN, 48000));
        }
    }

    @Test void futureDemandDoesNotPreventFillingBothHatchesAndNetConsumptionIsSixteenBuckets() {
        var run = run(16, 88000);
        for (var port : List.of(LEFT, RIGHT)) {
            assertTrue(canPour(run, port, 32000));
            assertEquals(8000, run.confirmFluidInput(port, OXYGEN, 32000, null));
        }
        assertEquals(48000, run.parallel.sharedReturnMb());
        run.parallel.received(LEFT, 16000);
        run.parallel.received(RIGHT, 32000);
        assertFalse(run.hasFluidReturns());
        assertEquals(0, run.remainingFluidsToLoad.get(OXYGEN));
    }

    @Test void actualFreeSpaceAndCommittedDemandAreBothRespected() {
        var run = run(16, 16000);
        run.committedFluidDemandMb.put("oxygen", 16000);
        assertFalse(FluidGuiHelper.fitsHatchDemand(run, "oxygen", 8000, 32000, 32000, 32000));
        assertTrue(FluidGuiHelper.fitsHatchDemand(run, "oxygen", 8000, 16000, 32000, 32000));
        assertFalse(FluidGuiHelper.fitsHatchDemand(run, "oxygen", 8000, 16001, 32000, 32000));
        assertFalse(FluidGuiHelper.fitsHatchDemand(run, "oxygen", 8000, 0, 32000, 32000));
    }

    @Test void independentBusesAndMultipleFluidsCannotShareSurplus() {
        var run = run(32, 0);
        run.parallel = new MultiblockBatch(run.stage, List.of(GROUP.get(0), furnace(15, 71, BUS.offset(1, 1, 0), RIGHT)));
        assertFalse(canPour(run, LEFT, 32000));
        assertEquals(16000, run.parallel.confirmPour(LEFT, OXYGEN, 32000, 32000));
        assertEquals(0, run.parallel.reassignToFedFurnaces(RIGHT, OXYGEN, 16000));
        var mixed = new RecipeStep("mixed", RecipeStep.Kind.GT_MACHINE, STEEL.machineId, 3, 11, 100,
                List.of(IngredientSpec.consumed(DUST, 1), IngredientSpec.consumed(OXYGEN, 1000),
                        IngredientSpec.consumed(ItemKey.fluid("nitrogen"), 1000)), null, false, INGOT, 1, List.of());
        assertFalse(StageMetrics.canShareBlastFeed(mixed));
    }

    @Test void occupiedBusCooldownStartsAfterTheLongControllerCheck() {
        var dispatch = new MachineDispatch(plan(64, GROUP), new boolean[1], Map.of());
        var controller = GROUP.get(0).pos;
        dispatch.beginDispatch(237);
        dispatch.defer(controller, 349, "occupied");
        dispatch.beginDispatch(350);
        assertEquals(59, dispatch.retryDelay(controller));
        dispatch.beginDispatch(409);
        assertEquals(0, dispatch.retryDelay(controller));
    }
}
