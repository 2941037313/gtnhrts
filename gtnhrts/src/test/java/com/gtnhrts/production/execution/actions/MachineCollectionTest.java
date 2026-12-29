package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.MachineProcessAction.DrainBatch;
import com.gtnhrts.production.execution.actions.MachineProcessAction.OutputFluidWaitPolicy;
import com.gtnhrts.production.execution.actions.MachineProcessAction.WindowRecovery;
import com.gtnhrts.production.execution.actions.MachineProcessAction.SolidifierFinish;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MachineCollectionTest {
    @Test
    void solidifierKeepsItsReservationUntilTheMoldAndLateNuggetsAreCollected() {
        String id = "gt.recipe.fluidsolidifier";
        var station = WorldStation.gtMachine(new BlockPos3(1, 64, 2), id, "MV", 2, 100, -1);
        var fluid = ItemKey.fluid("molten.manganese");
        var mold = ItemKey.of("gregtech:gt.metaitem.01", 32309, "Nugget mold");
        var nugget = ItemKey.of("test:nugget", 0, "Manganese nugget");
        var recipe = new RecipeStep("nugget", RecipeStep.Kind.GT_MACHINE, id, 1, -1, 2,
                List.of(IngredientSpec.nonConsumedCatalyst(mold), IngredientSpec.consumed(fluid, 16)),
                null, false, nugget, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 1000, 1000,
                Map.of(fluid, 16000), List.of(mold));
        var run = new ActiveMachineRun(stage, 0);
        run.catalystsToLoad.clear();
        run.catalystsLoaded.add(mold);
        run.collectedOutput = 1000;
        run.outputBlockedByInventory = true;
        assertTrue(run.isComplete());
        assertTrue(ProductionJob.shouldPromoteIncompleteInlineMachineRun(run));
        run.outputBlockedByInventory = false;
        assertFalse(run.canReleaseStation());
        run.catalystsLoaded.clear();
        assertFalse(run.canReleaseStation());
        run.collectedOutput += 4;
        run.solidifierSettled = true;
        assertTrue(run.canReleaseStation());
        assertFalse(ProductionJob.shouldPromoteIncompleteInlineMachineRun(run));
    }

    @Test
    void lastNuggetsAreObservedUntilTheTargetButNeverBlockAnIdleMachine() {
        var finish = new SolidifierFinish();
        assertFalse(finish.waitForLastItems(70, 60, 64));
        assertFalse(finish.waitForLastItems(63, 1, 64));
        for (int count = 1; count < 16; count++) assertTrue(finish.waitForLastItems(16, count, 64));
        assertFalse(finish.waitForLastItems(16, 16, 64));
        assertFalse(finish.waitForLastItems(16, 18, 64));
        for (int i = 0; i < 8; i++) assertTrue(finish.waitForLastItems(5, 2, 64));
        assertFalse(finish.waitForLastItems(5, 2, 64));
    }

    @Test
    void aSplitStackOf111DustStillFitsIntoSixteenCells() {
        // 第一组 64 份提取 9216 mB，第二组 47 份再提取 6768 mB。
        assertTrue(OutputFluidWaitPolicy.keepPartialCell(216, 32000, 144, 6984, 1000, true, 25));
        assertTrue(OutputFluidWaitPolicy.keepPartialCell(216, 32000, 144, 6984, 1000, false, 2));
        assertFalse(OutputFluidWaitPolicy.keepPartialCell(216, 32000, 144, 6984, 1000, false, 12));
        assertFalse(OutputFluidWaitPolicy.keepPartialCell(984, 32000, 144, 984, 1000, true, 0));
        assertFalse(OutputFluidWaitPolicy.keepPartialCell(900, 1000, 144, 6984, 1000, true, 0));
        assertFalse(OutputFluidWaitPolicy.keepPartialCell(1000, 32000, 144, 6984, 1000, true, 0));
    }

    @Test
    void drainingUsesTheCarriedFluidDeltaEvenWhileTheTankRefills() {
        assertEquals(1000, OutputFluidWaitPolicy.confirmedDrain(1000, 2000, 3000, 8));
        assertEquals(-1, OutputFluidWaitPolicy.confirmedDrain(8000, 0, 7000, 3));
        assertEquals(7000, OutputFluidWaitPolicy.confirmedDrain(8000, 0, 7000, 0));
        assertEquals(0, OutputFluidWaitPolicy.confirmedDrain(1000, 1000, 1000, 0));
    }

    @Test
    void finalOutputAfterTheMoldWasRemovedRestartsTheQuietPeriod() {
        var finish = new SolidifierFinish();
        for (int i = 0; i < 7; i++) assertEquals(SolidifierFinish.Result.WAIT, finish.check(false, false));
        assertEquals(SolidifierFinish.Result.WAIT, finish.check(false, true));
        assertEquals(SolidifierFinish.Result.COLLECT, finish.check(true, false));
        for (int i = 0; i < 7; i++) assertEquals(SolidifierFinish.Result.WAIT, finish.check(false, false));
        assertEquals(SolidifierFinish.Result.CLEAR, finish.check(false, false));
    }

    @Test
    void staleActiveMachineSignalCannotBlockCleanupForever() {
        var finish = new SolidifierFinish();
        for (int i = 0; i < 199; i++) assertEquals(SolidifierFinish.Result.WAIT, finish.check(false, true));
        assertEquals(SolidifierFinish.Result.TIMEOUT, finish.check(false, true));
    }

    @Test
    void electrolyzerCanRecoverAfterBothLoadingAndCollecting() {
        WindowRecovery window = new WindowRecovery();
        assertTrue(window.tryReopen());
        window.onProgress(); // 已投入 16 个空单元和 16000 mB 水
        assertTrue(window.tryReopen());
        window.onProgress(); // 已分批收到了氢气
        assertTrue(window.tryReopen());
    }

    @Test
    void stableDistilleryWindowResetsOnlyConsecutiveFailures() {
        WindowRecovery window = new WindowRecovery();
        for (int i = 0; i < WindowRecovery.MAX_PER_VISIT; i++) {
            assertTrue(window.tryReopen());
            for (int tick = 0; tick < WindowRecovery.STABLE_TICKS; tick++) window.onSyncedTick();
        }
        window.onProgress();
        assertFalse(window.tryReopen());
    }

    @Test
    void repeatedlyLosingTheSameWindowStopsAfterTwoRetries() {
        WindowRecovery window = new WindowRecovery();
        assertTrue(window.tryReopen());
        window.onSyncedTick();
        assertTrue(window.tryReopen());
        window.onSyncedTick();
        assertFalse(window.tryReopen());
    }

    @Test
    void smallSpaceOrReservedCellsLimitTheActualClicks() {
        assertEquals(new DrainBatch(false, 0), DrainBatch.plan(32000, 1000, 32000, 64, 0, true));
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(32000, 1000, 32000, 64, 1, true));
        assertEquals(new DrainBatch(false, 3), DrainBatch.plan(32000, 1000, 32000, 64, 3, true));
        assertEquals(new DrainBatch(true, 1), DrainBatch.plan(32000, 1000, 32000, 64, 32, true));
        assertEquals(new DrainBatch(false, 16), DrainBatch.plan(32000, 1000, 32000, 64, 32, false));
    }

    @Test
    void partialUniversalCellsAreFilledSeparatelyAndFixedCellsRespectRegisteredVolume() {
        assertEquals(new DrainBatch(false, 3), DrainBatch.plan(3200, 1000, 3200, 64, 32, true));
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(200, 200, 200, 61, 1, true));
        assertEquals(new DrainBatch(true, 1), DrainBatch.plan(432, 144, 432, 64, 3, true));
        assertEquals(new DrainBatch(false, 2), DrainBatch.plan(432, 144, 288, 64, 3, true));
        assertEquals(new DrainBatch(false, 0), DrainBatch.plan(432, 144, 0, 64, 3, true));
    }
}
