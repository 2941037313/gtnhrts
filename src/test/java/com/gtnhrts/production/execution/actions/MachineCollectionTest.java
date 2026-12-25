package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.actions.MachineProcessAction.DrainBatch;
import com.gtnhrts.production.execution.actions.MachineProcessAction.OutputDrainReceipt.State;
import com.gtnhrts.production.execution.actions.MachineProcessAction.OutputDrainReceipt;
import com.gtnhrts.production.execution.actions.MachineProcessAction.OutputFluidWaitPolicy;
import com.gtnhrts.production.execution.actions.MachineProcessAction.SolidifierFinish;
import com.gtnhrts.production.execution.actions.MachineProcessAction.TargetDeltaPolicy;
import com.gtnhrts.production.execution.actions.MachineProcessAction.WindowRecovery;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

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
    void delayedExtractorCellDoesNotGetLostInRubberFromAnotherStage() {
        // #11 已收 2592 mB，#12 提取机从 144 降到 0，背包晚于旧的 2 tick 等待期。
        OutputDrainReceipt receipt = new OutputDrainReceipt(0, 144, 144, 2592);
        for (int tick = 0; tick < 6; tick++) {
            assertEquals(State.WAITING, receipt.check(TargetDeltaPolicy.computeVisitCollectedDelta(2592, 2592, 0)));
        }
        assertEquals(State.RECEIVED, receipt.check(TargetDeltaPolicy.computeVisitCollectedDelta(2736, 2592, 0)));
    }

    @Test
    void missingOrPartialDeliveryTimesOutWithoutCreditingTankLoss() {
        for (int delivered : new int[] {0, 72}) {
            OutputDrainReceipt receipt = new OutputDrainReceipt(2000, 592, 2592, 2000);
            int total = 2000 + delivered;
            assertEquals(State.WAITING, receipt.check(total));
            for (int tick = 0; tick < 30; tick++) assertNotEquals(State.RECEIVED, receipt.check(total));
            assertEquals(State.TIMEOUT, receipt.check(total));
            assertEquals(delivered, receipt.received(total));
        }
    }

    @Test
    void multipleTankDrainsRequireSeparateReceiptsAndRespectRemainingDemand() {
        OutputDrainReceipt first = new OutputDrainReceipt(0, 2000, 2592, 0);
        assertEquals(State.WAITING, first.check(1000));
        assertEquals(State.RECEIVED, first.check(2000));
        OutputDrainReceipt second = new OutputDrainReceipt(2000, 1000, 2592, 2000);
        assertEquals(State.WAITING, second.check(2000));
        assertEquals(State.WAITING, second.check(2591));
        assertEquals(State.RECEIVED, second.check(2592));
    }

    private static ActiveMachineRun extractorRun() {
        RecipeStep recipe = new RecipeStep("test", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor", 2, -1,
                40, List.of(), List.of(), false, ItemKey.fluid("molten.rubber"), 144, List.of());
        return new ActiveMachineRun(new PlannedStage(0, recipe, null, 1, 144, Map.of(), List.of()), 0);
    }

    @Test
    void pauseAndResumeReconcileOnlyTheUncreditedPartOfTheSameDrain() {
        ActiveMachineRun run = extractorRun();
        run.outputDrainReceipt = new OutputDrainReceipt(0, 144, 144, 2592);
        assertTrue(run.isReadyForVisit(null, 0));
        run.collectedOutput = 48;
        run.outputDrainReceipt.reconcileInterrupted(run, 2592 + 48);
        assertEquals(48, run.collectedOutput);
        run.outputDrainReceipt.reconcileInterrupted(run, 2592 + 96);
        run.outputDrainReceipt.reconcileInterrupted(run, 2592 + 96);
        assertEquals(96, run.collectedOutput);
        run.outputDrainReceipt.reconcileInterrupted(run, 2592 + 144);
        assertTrue(run.isComplete());
        assertEquals(144, run.collectedOutput);
        assertEquals(State.RECEIVED, run.outputDrainReceipt.check(run.collectedOutput));
    }

    @Test
    void unrelatedStockAndAnExpiredReceiptCannotBeCreditedOnResume() {
        ActiveMachineRun run = extractorRun();
        OutputDrainReceipt expired = new OutputDrainReceipt(0, 144, 144, 2592);
        run.outputDrainReceipt = new OutputDrainReceipt(0, 144, 144, 2592);
        expired.reconcileInterrupted(run, 2736);
        run.outputDrainReceipt.reconcileInterrupted(run, 2592);
        run.outputDrainReceipt.reconcileInterrupted(run, 3592);
        run.outputDrainReceipt.reconcileInterrupted(run, 2304);
        assertEquals(0, run.collectedOutput);
        assertFalse(run.isComplete());
    }

    @Test
    void lastSyncTickCanStillConfirmTheOutputBeforeReportingFailure() {
        OutputDrainReceipt late = new OutputDrainReceipt(0, 144, 144, 2592);
        OutputDrainReceipt missing = new OutputDrainReceipt(0, 144, 144, 2592);
        for (int tick = 0; tick < 13; tick++) {
            assertEquals(State.WAITING, late.check(0));
            assertEquals(State.WAITING, missing.check(0));
        }
        assertEquals(State.RECEIVED, late.check(144));
        assertEquals(State.TIMEOUT, missing.check(0));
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
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(3000, 1000, 250, 8, 8, true));
        assertEquals(new DrainBatch(false, 2), DrainBatch.plan(3000, 125, 250, 8, 8, true));
        assertEquals(new DrainBatch(false, 2), DrainBatch.plan(3000, 1000, 1250, 8, 8, true));
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(250, 250, 250, 8, 8, true));
    }

    @Test void collectAfterProductionOrBeforeTheNextBatchWouldBlock() {
        assertFalse(OutputFluidWaitPolicy.blocksNextBatch(4000, 32000, 1000));
        assertFalse(OutputFluidWaitPolicy.blocksNextBatch(900, 1000, 100));
        assertTrue(OutputFluidWaitPolicy.blocksNextBatch(900, 1000, 101));
        assertTrue(OutputFluidWaitPolicy.blocksNextBatch(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 100));
        assertTrue(MachineProcessAction.postponeDrain(250, 3000, 250, 1000, true));
        assertFalse(MachineProcessAction.postponeDrain(250, 3000, 250, 1000, false));
        assertFalse(MachineProcessAction.postponeDrain(900, 1000, 250, 2000, true));
        assertFalse(MachineProcessAction.postponeDrain(250, 3000, 250, 250, true));
    }
}
