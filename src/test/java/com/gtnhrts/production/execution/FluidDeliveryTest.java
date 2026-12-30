package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FluidDeliveryTest {
    private static final ItemKey RUBBER = ItemKey.fluid("molten.rubber");
    private static final BlockPos3 A = new BlockPos3(10, 2, 0), B = new BlockPos3(12, 2, 0);

    private static PlannedStage stage(int batches) {
        var machine = WorldStation.gtMachine(A, "gt.recipe.fluidsolidifier", "Solidifier", 1, 1, -1);
        var mold = ItemKey.of("test:mold");
        var step = new RecipeStep("rubber", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(RUBBER, 18), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:rod"), 1, List.of());
        return new PlannedStage(0, step, machine, batches, batches, Map.of(RUBBER, batches * 18), List.of(mold), Set.of());
    }

    @Test void distilleryTakesTheLastCellAndAccountsForOnlyTheBatchesItActuallyConsumes() {
        var machine = WorldStation.gtMachine(A, "gt.recipe.distillery", "Distillery", 3, 1, -1);
        var oil = ItemKey.fluid("oil");
        var step = new RecipeStep("oil_gas", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, 4, 30,
                List.of(IngredientSpec.consumed(oil, 50)), null, false, ItemKey.fluid("gas_sulfuricgas"), 60, List.of());
        var stage = new PlannedStage(0, step, machine, 107, 6420, Map.of(oil, 5350), List.of(), Set.of());
        assertTrue(FluidDelivery.ordinaryCellRecipe(stage, oil));
        var delivery = FluidDelivery.forInput(stage, "oil");
        assertTrue(delivery.ordinaryTail(350, 1000));
        assertTrue(delivery.ordinaryTail(900, 1000));
        assertFalse(delivery.ordinaryTail(350, 64000));
        assertTrue(FluidDelivery.ordinaryCellRecipe(stage(1), RUBBER));
        for (int extra : List.of(0, 1, 13)) {
            var run = new ActiveMachineRun(stage, 0);
            run.confirmFluidInput(A, oil, 5000, null, false, -1);
            run.confirmFluidInput(A, oil, 1000, null, false, -1);
            assertEquals(650, run.borrowedMb);
            assertFalse(run.finishCellAt(601));
            if (extra == 13) assertEquals(0, run.useLastCell());
            else assertTrue(run.finishCellAt(650 - extra * 50));
            assertEquals(650 - extra * 50, run.borrowedMb);
            assertEquals(6420 + extra * 60, run.expectedHarvest());
            run.collectedOutput = 6420;
            assertEquals(extra == 0, run.isComplete());
            run.collectedOutput += extra * 60;
            assertTrue(run.isComplete());
        }
    }

    private ActiveMachineRun heated(int initial, boolean credit, ItemKey output) {
        var machine = WorldStation.gtMachine(A, "gt.recipe.fluidheater", "Heater", 3, 1, -1);
        var step = new RecipeStep("heat", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 1,
                List.of(IngredientSpec.consumed(RUBBER, 50)), null, false, output, 60, List.of());
        var stage = new PlannedStage(0, step, machine, 2, 120, Map.of(RUBBER, 100), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.recordInitialStandingInputFluid(RUBBER.getFluidName(), initial);
        if (credit) run.creditStandingInput(RUBBER, initial);
        run.confirmFluidInput(A, RUBBER, 200, null);
        return run;
    }

    @Test void singleTankStopLevelCountsStandingFluidOnceRegardlessOfInitialCredit() {
        for (boolean credit : List.of(false, true)) {
            var run = heated(10, credit, ItemKey.fluid("heated"));
            assertEquals(credit ? 110 : 100, run.borrowedMb);
            assertFalse(run.finishCellAt(160));
            assertFalse(run.finishCellAt(100));
            assertTrue(run.finishCellAt(110));
            assertEquals(110, run.borrowedMb);
            assertTrue(run.finishCellAt(60));
            assertEquals(180, run.expectedHarvest());
            assertEquals(60, run.borrowedMb);
            assertTrue(run.finishCellAt(60));
            assertEquals(1, run.extraFluidBatches());
        }
    }

    @Test void workingAssemblerConsumesOneMoreBatchWithoutInventingAReceipt() {
        var solder = ItemKey.fluid("molten.solderingalloy");
        var machine = WorldStation.gtMachine(A, "gt.recipe.assembler", "Assembler", 3, 1, -1);
        var step = new RecipeStep("cpu", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, 4, 30,
                List.of(IngredientSpec.consumed(solder, 72)), null, false, ItemKey.of("test:cpu"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, step, machine, 64, 64,
                Map.of(solder, 4608), List.of(), Set.of()), 0);
        run.confirmFluidInput(A, solder, 32040, null);
        assertEquals(27432, run.borrowedMb);
        assertFalse(run.accountRunningBatch(27360));
        run.collectedOutput = 64;
        assertFalse(run.accountRunningBatch(27361));
        assertFalse(run.accountRunningBatch(0));
        assertTrue(run.accountRunningBatch(27360));
        assertFalse(run.accountRunningBatch(27288));
        assertEquals(64, run.collectedOutput);
        run.confirmReturn(16000, 27360);
        run.confirmReturn(11360, 11360);
        assertEquals(0, run.borrowedMb);
    }

    @Test void singleFluidMachineRequiresEnoughReceivedOutputForEveryWholeExtraBatch() {
        for (var output : List.of(ItemKey.fluid("heated"), ItemKey.of("test:solid"))) {
            for (int extra : List.of(1, 2)) {
                var run = heated(0, false, output);
                int remaining = 100 - 50 * extra;
                run.collectedOutput = 120 + 60 * extra - 1;
                assertFalse(run.reconcileExtraCast(remaining));
                assertEquals(100, run.borrowedMb);
                run.collectedOutput++;
                assertFalse(run.reconcileExtraCast(remaining + 1));
                assertTrue(run.reconcileExtraCast(remaining));
                assertEquals(60 * extra, run.extraCastItems());
                assertEquals(remaining, run.borrowedMb);
                assertFalse(run.reconcileExtraCast(0));
            }
        }
        var leak = heated(0, false, ItemKey.fluid("heated"));
        leak.collectedOutput = 240;
        leak.pouredByRunInputFluidMb.clear();
        assertFalse(leak.reconcileExtraCast(0));
    }

    @Test void circuitCastingAccountsForEachBlankMoldFromTheLastUniversalCell() {
        var station = WorldStation.gtMachine(A, "gt.recipe.fluidsolidifier", "Solidifier", 2, 1, -1);
        var brass = ItemKey.fluid("molten.brass");
        var mold = ItemKey.of("TConstruct:blankPattern", 1);
        var recipe = new RecipeStep("blank", RecipeStep.Kind.GT_MACHINE, station.machineId, 2, 1, 20,
                List.of(IngredientSpec.consumed(brass, 144)), null, false, mold, 1, List.of());
        var stage = new PlannedStage(0, recipe, station, 1, 1, Map.of(brass, 144), List.of());
        assertTrue(FluidDelivery.ordinaryCellRecipe(stage, brass));
        for (int amount : List.of(288, 432, 576, 1000)) {
            var run = new ActiveMachineRun(stage, 0);
            assertEquals(144, run.confirmFluidInput(A, brass, amount, null));
            assertEquals(amount % 144, run.useLastCell());
            assertEquals(amount / 144, run.expectedHarvest());
            run.collectedOutput = 1;
            assertFalse(run.isComplete());
            run.collectedOutput = amount / 144;
            assertTrue(run.isComplete());
            assertEquals(0, run.borrowedMb);
        }
        var stopped = new ActiveMachineRun(stage, 0);
        stopped.confirmFluidInput(A, brass, 576, null);
        assertTrue(stopped.finishCellAt(432));
        assertTrue(stopped.finishCellAt(288));
        assertTrue(stopped.finishCellAt(288));
        assertEquals(2, stopped.expectedHarvest());
        assertEquals(288, stopped.borrowedMb);
    }

    @Test void pouringRequiresASafeUseForTheRemainderAndCannotStartAnExtraBatch() {
        var quote = FluidDelivery.forInput(stage(1), RUBBER.getFluidName());
        assertFalse(quote.solidLimited());
        assertTrue(quote.accepts(18, 30, true, true));
        assertFalse(quote.accepts(18, 30, false, true));
        assertFalse(quote.accepts(18, 30, true, false));
        assertTrue(quote.accepts(18, 18, false, false));
        assertFalse(quote.accepts(18, 36, true, true));
        assertFalse(quote.accepts(18, 1000, true, true));
        assertTrue(new FluidDelivery(18, true).accepts(18, 1000, true, true));
    }

    @Test void privateInputKeepsTwelveWithoutReservingAnEmptyCellOrHoldingTheNextJob() {
        var run = new ActiveMachineRun(stage(1), 0);
        assertTrue(run.canKeepInput("molten.rubber"));
        assertEquals(18, run.confirmFluidInput(A, RUBBER, 30, ItemKey.of("test:cell"), true));
        assertEquals(30, run.getPouredInputFluidMb("molten.rubber"));
        assertEquals(0, run.remainingFluidsToLoad.get(RUBBER));
        assertFalse(run.hasFluidReturns());
        assertNull(run.returnCarrier);
        run.solidifierSettled = true;
        run.collectedOutput = 1;
        assertTrue(run.canReleaseStation());
        assertTrue(JobRecoveryManager.balances(List.of(run)).isEmpty());
    }

    @Test void existingSupplyAndReservedFluidCannotBecomePrivateRemainders() {
        var run = new ActiveMachineRun(stage(1), 0);
        run.recordInitialStandingInputFluid("molten.rubber", 1);
        assertEquals(17, run.creditStandingInput(RUBBER, 1));
        assertFalse(run.canKeepInput("molten.rubber"));
        var reserved = new ActiveMachineRun(stage(1), 0);
        reserved.sharedFluidDemand.add("molten.rubber");
        assertFalse(reserved.canKeepInput("MOLTEN.RUBBER"));
        assertEquals(18, reserved.confirmFluidInput(A, RUBBER, 30, ItemKey.of("test:cell"), true));
        assertEquals(12, reserved.borrowedMb);
        assertFalse(reserved.canReleaseStation());
        reserved.confirmReturn(12);
        assertFalse(reserved.hasFluidReturns());
    }

    @Test void aLargeCellRequiresAVerifiedRemovableMoldASingleInputAndAnAccurateBaseline() {
        var run = new ActiveMachineRun(stage(2), 0);
        String name = RUBBER.getFluidName();
        assertFalse(run.canWatchMold(name, 36, 8000)); // not yet installed
        run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
        assertTrue(run.canWatchMold(name, 36, 8000));
        assertTrue(run.canWatchMold(name, 36, 16_000));
        assertFalse(run.canWatchMold(name, 36, 16_001));
        assertFalse(run.canWatchMold(name, 36, 37)); // ordinary safe remainder, no active monitoring
        assertFalse(run.canWatchMold("molten.tin", 36, 8000));
        assertFalse(run.canWatchMold(name, 18, 8000));
        run.recordInitialStandingInputFluid(name, 1);
        assertFalse(run.canWatchMold(name, 36, 8000));
        run = new ActiveMachineRun(stage(2), 0);
        run.catalystsToLoad.clear(); // An absent requirement alone does not prove a removable mold in the original slot.
        assertFalse(run.canWatchMold(name, 36, 8000));
    }

    @Test void sharedFluidRefillsStopOnStaleStockButAllowProgressAcrossManyChests() {
        var run = new ActiveMachineRun(stage(2), 0);
        for (int missing = 12; missing > 0; --missing) assertTrue(run.canFetchSharedInput(missing));
        for (int repeat = 0; repeat < 7; repeat++) assertTrue(run.canFetchSharedInput(1));
        assertFalse(run.canFetchSharedInput(1));
        assertFalse(run.canFetchSharedInput(2));
        run.resetSharedInputProgress();
        assertTrue(run.canFetchSharedInput(1));
        assertFalse(run.canFetchSharedInput(0));
    }

    @Test void aSubBatchCreditMustBeAlreadyDeductedAndCannotCoverAnotherOrdersDemand() {
        var run = new ActiveMachineRun(stage(8), 0);
        run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
        String name = RUBBER.getFluidName();
        run.recordInitialStandingInputFluid(name, 8);
        assertFalse(run.canWatchMold(name, 136, 8000));
        assertEquals(136, run.creditStandingInput(RUBBER, 8));
        assertFalse(run.canWatchMold(name, 136, 16_000));
        assertTrue(run.canWatchMold(name, 136, 15_992));
        assertFalse(run.canWatchMold(name, 144, 8000));
        run.sharedFluidDemand.add(name);
        assertFalse(run.canWatchMold(name, 136, 8000));
        run.sharedFluidDemand.clear();
        assertTrue(run.canWatchMold(name, 136, 8000));
        assertEquals(136, run.confirmFluidInput(A, RUBBER, 8000, ItemKey.of("test:cell"), false));
        assertEquals(7864, run.borrowedMb);
        assertFalse(run.canKeepInput(name));
        var full = new ActiveMachineRun(stage(8), 0);
        full.catalystsLoaded.add(full.catalystsToLoad.remove(0));
        full.recordInitialStandingInputFluid(name, 18);
        assertEquals(126, full.creditStandingInput(RUBBER, 18));
        assertFalse(full.canWatchMold(name, 126, 8000));
    }

    private static ActiveMachineRun delayedCast(int poured) {
        var run = new ActiveMachineRun(stage(2), 0);
        run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
        String name = RUBBER.getFluidName();
        run.recordInitialStandingInputFluid(name, 8);
        assertEquals(28, run.creditStandingInput(RUBBER, 8));
        assertTrue(run.canWatchMold(name, 28, poured));
        assertEquals(28, run.confirmFluidInput(A, RUBBER, poured, ItemKey.of("test:cell"), false));
        run.meteredCast = true;
        run.catalystsLoaded.clear();
        return run;
    }

    @Test void unconsumedCoolantCanReturnInOneOrSeveralReceipts() {
        var coolant = ItemKey.fluid("ic2coolant");
        var machine = WorldStation.gtMachine(A, "gt.recipe.assembler", "Assembler", 2, 1, -1);
        var recipe = new RecipeStep("coolant", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(coolant, 250)), null, false, ItemKey.of("test:part"), 1, List.of());
        var plan = new PlannedStage(0, recipe, machine, 1, 1, Map.of(coolant, 250), List.of());
        for (int first : List.of(100, 250, 350, 500)) {
            var run = new ActiveMachineRun(plan, 0);
            run.confirmFluidInput(A, coolant, 500, null);
            assertEquals(250, run.borrowedMb);
            assertFalse(run.matchesReturnLevel(249));
            assertTrue(run.matchesReturnLevel(500));
            assertFalse(run.matchesReturnLevel(501));
            assertThrows(com.gtnhrts.interaction.click.ClickReceipts.Hold.class, () -> run.confirmReturn(501));
            run.confirmReturn(first, 500);
            assertEquals(500 - first, run.borrowedMb);
            if (first < 500) {
                assertFalse(run.matchesReturnLevel(501 - first));
                assertEquals(500 - first, JobRecoveryManager.balances(List.of(run)).get(0).poured());
                run.confirmReturn(500 - first);
            }
            assertFalse(run.hasFluidReturns());
        }
    }

    @Test void recoveryReclaimsOnlyOwnCoolantAndClearsOnlyVerifiedEmptySingleInputs() {
        var balance = new JobRecoveryManager.FluidBalance(A, A, stage(1).station.metaTileId, "ic2coolant", 0, 500, 250);
        assertTrue(balance.canReclaim(500));
        assertFalse(balance.canReclaim(501));
        assertThrows(IllegalArgumentException.class, () -> balance.received(501));
        assertFalse(balance.received(500).pending());
        assertEquals(0, balance.received(500).poured());
        assertEquals(200, balance.received(300).poured());
        assertEquals(150, balance.received(100).due());
        assertSame(balance, balance.emptyInput(B, stage(1).station));
        assertSame(balance, balance.emptyInput(A, null));
        assertFalse(balance.emptyInput(A, stage(1).station).pending());
        var hatch = new JobRecoveryManager.FluidBalance(B, A, balance.meta(), balance.fluid(), 0, 500, 250);
        assertFalse(hatch.canReclaim(500));
        assertSame(hatch, hatch.emptyInput(B, stage(1).station));
    }

    @Test void fastSolidifierUsesThreeExtraChargesBeforeTheMoldComesOut() {
        var steel = ItemKey.fluid("molten.steel");
        var machine = WorldStation.gtMachine(A, "gt.recipe.fluidsolidifier", "HV", 3, 1, -1);
        var mold = ItemKey.of("test:longRodMold");
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 1,
                List.of(IngredientSpec.consumed(steel, 144), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:longSteelRod"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, machine, 2, 2,
                Map.of(steel, 288), List.of(mold)), 0);
        run.catalystsToLoad.clear();
        run.confirmFluidInput(A, steel, 720, null);
        assertEquals(432, run.borrowedMb);
        run.solidifierSettled = true;
        run.collectedOutput = 4;
        assertFalse(run.reconcileExtraCast(0));
        run.collectedOutput = 5;
        assertFalse(run.reconcileExtraCast(1));
        var balance = JobRecoveryManager.balances(List.of(run)).get(0);
        assertFalse(balance.emptyInput(A, machine).pending());
        assertTrue(run.reconcileExtraCast(0));
        assertEquals(3, run.extraCastItems());
        assertEquals(0, run.borrowedMb);
        assertTrue(run.canReleaseStation());
    }

    @Test void onlyPairedSurplusItemsAndWholeChargesCanReduceTheReturn() {
        var run = delayedCast(8_000);
        assertEquals(7_972, run.borrowedMb);
        run.collectedOutput = 3;
        assertFalse(run.reconcileExtraCast(7_954)); // still working
        run.solidifierSettled = true;
        run.collectedOutput = 2;
        assertFalse(run.reconcileExtraCast(7_954)); // reduced tank level alone
        run.collectedOutput = 3;
        assertFalse(run.reconcileExtraCast(7_972)); // extra item alone
        assertFalse(run.reconcileExtraCast(7_953));
        assertFalse(run.reconcileExtraCast(-1));
        assertFalse(run.reconcileExtraCast(7_936)); // two charges, only one extra item
        assertEquals(7_972, run.borrowedMb);
        run.collectedOutput = 3;
        assertTrue(run.reconcileExtraCast(7_954));
        assertFalse(run.reconcileExtraCast(7_936)); // no double booking
        assertEquals(7_954, run.borrowedMb);
        assertFalse(run.canReleaseStation());
        run.confirmReturn(7_954);
        assertTrue(run.canReleaseStation());
    }

    @Test void theExtraCastMayUseTheLastDropButRequiresVerifiedSupply() {
        var run = delayedCast(46); // 8 L in the machine + 46 L poured = 3 x 18 L
        run.collectedOutput = 3;
        run.solidifierSettled = true;
        run.pouredByRunInputFluidMb.clear();
        assertFalse(run.reconcileExtraCast(0));
        run.recordPouredInputFluid(run.borrowedFluid, 46);
        assertTrue(run.reconcileExtraCast(0));
        assertFalse(run.hasFluidReturns());
        assertNull(run.borrowedFluid);
        assertNull(run.returnCarrier);
        assertTrue(run.canReleaseStation());
    }

    @Test void aMeteredCellMustBePaidBackEvenAfterTheOutputHasArrived() {
        var run = new ActiveMachineRun(stage(2), 0);
        run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
        var empty = ItemKey.of("test:largeCell");
        assertEquals(36, run.confirmFluidInput(A, RUBBER, 8000, empty, false));
        assertEquals(7964, run.borrowedMb);
        assertEquals(empty, run.returnCarrier);
        assertTrue(run.watchingMold());
        assertFalse(run.canWatchMold(RUBBER.getFluidName(), 36, 8000)); // no second pour
        run.catalystsLoaded.clear();
        assertFalse(run.watchingMold());
        run.solidifierSettled = true;
        run.collectedOutput = 2;
        assertFalse(run.canReleaseStation());
        run.confirmReturn(7964);
        assertNull(run.returnCarrier);
        assertTrue(run.canReleaseStation());
    }

    @Test void exactWholeOrderPreservesTheStartingBalanceWithoutBorrowingOrClaimingIt() {
        var run = new ActiveMachineRun(stage(8), 0);
        String name = RUBBER.getFluidName();
        run.recordInitialStandingInputFluid(name, 8);
        assertEquals(136, run.creditStandingInput(RUBBER, 8));
        assertFalse(run.preserveStandingInput(RUBBER, 8, 152));
        assertFalse(run.preserveStandingInput(RUBBER, 7, 144));
        assertEquals(136, run.remainingFluidsToLoad.get(RUBBER));
        assertTrue(run.preserveStandingInput(RUBBER, 8, 144));
        assertFalse(run.preserveStandingInput(RUBBER, 8, 144));
        assertEquals(144, run.remainingFluidsToLoad.get(RUBBER));
        assertEquals(144, run.confirmFluidInput(A, RUBBER, 144, null, true));
        assertEquals(144, run.getPouredInputFluidMb(name));
        assertEquals(8, run.getInitialStandingInputFluidMb(name));
        assertFalse(run.canKeepInput(name));
        assertFalse(run.hasFluidReturns());
        var balance = JobRecoveryManager.balances(List.of(run)).get(0);
        assertEquals(8, balance.initial());
        assertEquals(144, balance.poured());
        assertEquals(0, balance.due());
        run.collectedOutput = 8;
        run.solidifierSettled = true;
        assertTrue(JobRecoveryManager.balances(List.of(run)).isEmpty());
    }

    @Test void aFullExtraBatchOrAnExistingReservationNeverPermitsReversingTheCredit() {
        String name = RUBBER.getFluidName();
        var full = new ActiveMachineRun(stage(8), 0);
        full.recordInitialStandingInputFluid(name, 18);
        assertEquals(126, full.creditStandingInput(RUBBER, 18));
        assertFalse(full.preserveStandingInput(RUBBER, 18, 144));
        var reserved = new ActiveMachineRun(stage(8), 0);
        reserved.recordInitialStandingInputFluid(name, 8);
        assertEquals(136, reserved.creditStandingInput(RUBBER, 8));
        reserved.sharedFluidDemand.add(name);
        assertFalse(reserved.preserveStandingInput(RUBBER, 8, 144));
        reserved.sharedFluidDemand.clear();
        reserved.sharedFluidDemandMb.put(name, 8);
        assertFalse(reserved.preserveStandingInput(RUBBER, 8, 144));
        reserved.sharedFluidDemandMb.clear();
        reserved.recordPouredInputFluid(name, 1);
        assertFalse(reserved.preserveStandingInput(RUBBER, 8, 144));
        assertEquals(136, reserved.remainingFluidsToLoad.get(RUBBER));
    }

    @Test void guardUsesOneBatchEvenForLongOrdersAndAlreadyCreditedLiquid() {
        var rule = FluidDelivery.forInput(stage(8), RUBBER.getFluidName());
        assertTrue(rule.withinBatch(144, 161));
        assertFalse(rule.withinBatch(144, 162));
        assertTrue(rule.withinBatch(10, 27));
        assertFalse(rule.withinBatch(10, 28));
        assertFalse(new FluidDelivery(0, false).withinBatch(1, 2));
    }

    @Test void returnsAreTiedToTheirHatchAndHoldTheMachineThroughPartialReceipts() {
        var run = new ActiveMachineRun(stage(1), 0);
        run.solidifierSettled = true;
        run.collectedOutput = 1;
        var outstanding = run.hatchReturns;
        outstanding.poured(A, "RUBBER", 30, 18);
        outstanding.poured(B, "rubber", 20, 18);
        assertEquals(12, outstanding.at(A).get("rubber"));
        assertFalse(run.canReleaseStation());
        assertThrows(IllegalArgumentException.class, () -> outstanding.received(B, "rubber", 12));
        outstanding.received(A, "rubber", 10);
        outstanding.received(B, "rubber", 2);
        assertFalse(run.canReleaseStation());
        outstanding.received(A, "rubber", 2);
        assertTrue(run.canReleaseStation());
    }

    @Test void twoDirectFluidsAreAccountedForEvenWhenSolidsArriveViaALine() {
        var second = ItemKey.fluid("molten.tin");
        var wire = ItemKey.of("test:cable");
        var one = stage(1);
        var stage = new PlannedStage(0, one.recipe, one.station, 1, 1,
                Map.of(RUBBER, 18, second, 10, wire, 1), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        var draft = new com.gtnhrts.production.lines.FacilityDraft("id", "machine", A, null);
        draft.addPort(B, true, false, "wire input");
        run.boundLine = draft.build();
        assertTrue(run.usesExternalInput());
        assertEquals(18, run.confirmFluidInput(A, RUBBER, 30, null));
        assertEquals(10, run.confirmFluidInput(A, second, 16, null));
        assertEquals(12, run.borrowedMb);
        var balances = JobRecoveryManager.balances(List.of(run));
        assertEquals(2, balances.size());
        assertTrue(balances.stream().allMatch(b -> b.lineId().equals("id")));
        assertTrue(new JobRecoveryManager.RecoverySnapshot(wire, 1, 0, false, List.of(), 0)
                .withFluidBalances(balances).needsHarvest());
        assertEquals(18, balances.stream().mapToInt(JobRecoveryManager.FluidBalance::due).sum());
        run.confirmReturn(12);
        assertTrue(run.hasFluidReturns());
        assertEquals(6, run.borrowedMb);
        assertEquals(second.getFluidName(), run.borrowedFluid);
        run.confirmReturn(6);
        assertFalse(run.hasFluidReturns());
    }

    @Test void oneDrainIncludesTheSameFluidAlreadyInTheTankWithoutCreditingItTwice() {
        var run = delayedCast(8000);
        run.collectedOutput = 2;
        assertEquals(7972, run.borrowedMb);
        assertTrue(run.matchesReturnLevel(7972));
        assertTrue(run.matchesReturnLevel(8008));
        assertFalse(run.matchesReturnLevel(8009));
        run.confirmReturn(7972);
        assertFalse(run.hasFluidReturns());

        var full = new ActiveMachineRun(stage(2), 0);
        full.recordInitialStandingInputFluid(RUBBER.getFluidName(), 8);
        full.confirmFluidInput(A, RUBBER, 8000, null);
        assertEquals(7964, full.borrowedMb);
        assertTrue(full.matchesReturnLevel(7973));
        assertTrue(full.matchesReturnLevel(7972));
        full.confirmReturn(7972);
        assertFalse(full.hasFluidReturns());
    }

    @Test void nonPipedInitialResidualSmallerThanStageDemandStillAllowsOverfillReclaim() {
        // 受固体限产的配方：槽内原有 92 L 熔融聚乙烯，本工序共需 144 L（还差 52 L），非管道供液时允许倒入 1000 L 并在完工后抽回 948 L。
        assertTrue(FluidDelivery.canReclaimOverfillWithInitialResidual(false, 92, 144));
        assertTrue(FluidDelivery.canReclaimOverfillWithInitialResidual(false, 0, 144));
        // 非管道纯流体也按开局读数核对。
        assertTrue(FluidDelivery.canReclaimOverfillWithInitialResidual(false, 2, 18));
        // 管道常备供液或原有液体已 >= 本工序总需求时仍禁止超量回抽，防止抽走外部管网/存量液体。
        assertFalse(FluidDelivery.canReclaimOverfillWithInitialResidual(true, 92, 144));
        assertFalse(FluidDelivery.canReclaimOverfillWithInitialResidual(true, 0, 144));
        assertFalse(FluidDelivery.canReclaimOverfillWithInitialResidual(false, 144, 144));
        assertFalse(FluidDelivery.canReclaimOverfillWithInitialResidual(false, 200, 144));
    }

    private static PlannedStage workstations(ItemKey polymer) {
        var circuit = ItemKey.of("test:circuit");
        var machine = WorldStation.gtMachine(A, "gt.recipe.assembler", "Assembler", 1, 1, -1);
        var step = new RecipeStep("workstation", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(polymer, 36), IngredientSpec.consumed(circuit, 1)),
                null, false, ItemKey.of("test:workstation"), 1, List.of());
        return new PlannedStage(0, step, machine, 4, 4, Map.of(polymer, 144, circuit, 4), List.of(), Set.of());
    }

    @Test void ordinaryCellCanFinishTheLast52LitresWithoutCreditingAnyExtraInventory() {
        var polymer = ItemKey.fluid("molten.plastic");
        var name = polymer.getFluidName();
        var stage = workstations(polymer);
        var run = new ActiveMachineRun(stage, 0);
        run.recordInitialStandingInputFluid(name, 92);
        assertFalse(run.canKeepInput(name)); // observing a tank is not a credit
        assertEquals(52, run.creditStandingInput(polymer, 92));
        assertEquals(52, run.creditStandingInput(polymer, 92)); // reopen
        assertTrue(FluidDelivery.forInput(stage, name).accepts(52, 1000, run.canKeepInput(name), true));
        assertEquals(52, run.confirmFluidInput(A, polymer, 1000, ItemKey.of("test:empty_cell"), true));
        assertEquals(0, run.remainingFluidsToLoad.get(polymer));
        assertEquals(1000, run.getPouredInputFluidMb(name));
        assertFalse(run.hasFluidReturns());
        assertNull(run.returnCarrier);
        // 在途订单仍需保留投料证据。没有归还欠量，收齐成品后才清除这条记录。
        var balances = JobRecoveryManager.balances(List.of(run));
        assertEquals(1, balances.size());
        var inFlight = balances.get(0);
        assertEquals(92, inFlight.initial());
        assertEquals(1000, inFlight.poured());
        assertEquals(0, inFlight.due());
        assertFalse(inFlight.pending());
        run.collectedOutput = stage.expectedOutputCount;
        assertTrue(JobRecoveryManager.balances(List.of(run)).isEmpty());

        // A new order reads the live 948 L in the machine. No second cell has been poured.
        var next = new ActiveMachineRun(stage, 0);
        next.recordInitialStandingInputFluid(name, 948);
        assertEquals(0, next.creditStandingInput(polymer, 948));
        assertEquals(0, next.getPouredInputFluidMb(name));
        assertFalse(next.canKeepInput(name)); // no ownership of the other 804 L from this reading alone
        assertFalse(next.hasFluidReturns());
    }

    @Test void sharedPolymerStillOwesTheMeasuredExcessToOtherStages() {
        var polymer = ItemKey.fluid("molten.plastic");
        var name = polymer.getFluidName();
        var run = new ActiveMachineRun(workstations(polymer), 0);
        run.sharedFluidDemandMb.put(name, 100);
        run.recordInitialStandingInputFluid(name, 92);
        assertEquals(52, run.creditStandingInput(polymer, 92));
        assertFalse(run.canKeepInput(name));
        assertEquals(52, run.confirmFluidInput(A, polymer, 1000, null, true));
        assertEquals(948, run.borrowedMb);
        run.confirmReturn(948);
        assertFalse(run.hasFluidReturns());
    }

    @Test void sharedPolymerAllowsIndivisibleRemainderOnlyWhenSpareInventoryCoversSiblings() {
        var polymer = ItemKey.fluid("molten.plastic");
        var name = polymer.getFluidName();
        var diode = ItemKey.of("test:diode");
        var wire = ItemKey.of("test:fine_wire");
        var machine = WorldStation.gtMachine(A, "gt.recipe.assembler", "Assembler", 3, 1, -1);
        var step = new RecipeStep("diode", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 200,
                List.of(IngredientSpec.consumed(polymer, 144), IngredientSpec.consumed(wire, 4)),
                null, false, diode, 4, List.of());
        var diodeStage = new PlannedStage(0, step, machine, 4, 16,
                Map.of(polymer, 576, wire, 16), List.of(), Set.of());

        var run = new ActiveMachineRun(diodeStage, 0);
        run.sharedFluidDemand.add(name);
        run.sharedFluidDemandMb.put(name, 576);
        run.recordInitialStandingInputFluid(name, 524);
        assertEquals(52, run.creditStandingInput(polymer, 524));
        assertFalse(run.canKeepInput(name));
        assertTrue(run.canOwnInputRemainder(name));
        assertFalse(run.canKeepInputWithSpareSupply(name, 575));
        assertTrue(run.canKeepInputWithSpareSupply(name, 576));
        assertFalse(run.canKeepInputWithSpareSupply(name, 576, 1));
        assertFalse(run.canKeepInputWithSpareSupply(name, Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(new ActiveMachineRun.FluidCredit(52, 92),
                run.confirmFluidInput(A, polymer, 144, ItemKey.of("test:empty_cell"), true, 22L * 144));
        assertEquals(0, run.remainingFluidsToLoad.get(polymer));
        assertEquals(144, run.getPouredInputFluidMb(name));
        assertFalse(run.hasFluidReturns());
        assertNull(run.returnCarrier);
        var inFlight = JobRecoveryManager.balances(List.of(run));
        assertEquals(1, inFlight.size());
        assertEquals(0, inFlight.get(0).due());
        run.collectedOutput = diodeStage.expectedOutputCount;
        assertTrue(run.canReleaseStation());
        assertTrue(JobRecoveryManager.balances(List.of(run)).isEmpty());

        // 确认瞬间若背包剩余量已跌破后续工序需求，必须仍按借液追回，不得擅自放弃余液。
        var shortRun = new ActiveMachineRun(diodeStage, 0);
        shortRun.sharedFluidDemand.add(name);
        shortRun.sharedFluidDemandMb.put(name, 576);
        shortRun.recordInitialStandingInputFluid(name, 524);
        assertEquals(52, shortRun.creditStandingInput(polymer, 524));
        assertEquals(new ActiveMachineRun.FluidCredit(52, 0),
                shortRun.confirmFluidInput(A, polymer, 144, ItemKey.of("test:empty_cell"), true, 575L));
        assertEquals(92, shortRun.borrowedMb);
        assertFalse(shortRun.canReleaseStation());
    }

    @Test void unknownSiblingDemandOrUncreditedStandingFluidCannotKeepSpareRemainder() {
        var polymer = ItemKey.fluid("molten.plastic");
        var name = polymer.getFluidName();
        var unknown = new ActiveMachineRun(workstations(polymer), 0);
        unknown.recordInitialStandingInputFluid(name, 92);
        assertEquals(52, unknown.creditStandingInput(polymer, 92));
        unknown.sharedFluidDemand.add(name);
        assertFalse(unknown.canKeepInputWithSpareSupply(name, 100_000));

        var uncredited = new ActiveMachineRun(workstations(polymer), 0);
        uncredited.recordInitialStandingInputFluid(name, 92);
        uncredited.sharedFluidDemand.add(name);
        uncredited.sharedFluidDemandMb.put(name, 100);
        assertFalse(uncredited.canOwnInputRemainder(name));
        assertFalse(uncredited.canKeepInputWithSpareSupply(name, 100_000));

        var solidifier = new ActiveMachineRun(stage(8), 0);
        solidifier.recordInitialStandingInputFluid(RUBBER.getFluidName(), 8);
        assertEquals(136, solidifier.creditStandingInput(RUBBER, 8));
        solidifier.sharedFluidDemand.add(RUBBER.getFluidName());
        solidifier.sharedFluidDemandMb.put(RUBBER.getFluidName(), 144);
        assertFalse(solidifier.canOwnInputRemainder(RUBBER.getFluidName()));
        assertFalse(solidifier.canKeepInputWithSpareSupply(RUBBER.getFluidName(), 100_000));
    }

    @Test void repeatedFourWorkstationOrdersDeductThe92LitresOnlyOncePerOrder() {
        var polymer = ItemKey.fluid("molten.plastic");
        var name = polymer.getFluidName();
        var stage = workstations(polymer);
        int tank = 92;
        int stock = 3 * 144;
        for (int order = 0; order < 2; order++) {
            var run = new ActiveMachineRun(stage, order);
            run.recordInitialStandingInputFluid(name, tank);
            assertEquals(52, run.creditStandingInput(polymer, tank));
            assertTrue(run.canKeepInput(name));
            assertEquals(52, run.confirmFluidInput(A, polymer, 144, ItemKey.of("test:cell"), true));
            stock -= run.getPouredInputFluidMb(name);
            tank += run.getPouredInputFluidMb(name) - stage.consumedInputs.get(polymer);
            assertEquals(92, tank);
            assertEquals(0, run.creditStandingInput(polymer, tank));
            assertFalse(run.hasFluidReturns());
        }
        assertEquals(144, stock);
    }

    @Test void offlineRecoveryChecksActualPortMachineAndAmount(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var run = new ActiveMachineRun(stage(1), 0);
        run.borrowedFluid = RUBBER.getFluidName();
        run.borrowedMb = 12;
        run.recordPouredInputFluid(run.borrowedFluid, 30);
        var checkpoint = new JobRecoveryManager.RecoverySnapshot(RUBBER, 18, 0, false, List.of(A), 1L)
                .withFluidBalances(JobRecoveryManager.balances(List.of(run))).bind("active");
        var file = dir.resolve("job.properties").toFile();
        JobRecoveryManager.writeSnapshot(file,checkpoint);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertEquals(checkpoint.fluidBalances,restored.fluidBalances);
        var refund = restored.fluidBalances.get(0);
        assertTrue(refund.matches(A,run.assignedStation,run.borrowedFluid));
        assertFalse(refund.matches(B,run.assignedStation,run.borrowedFluid));
        assertTrue(refund.canReclaim(12));
        assertTrue(refund.canReclaim(13));
        assertTrue(refund.canReclaim(1));
        assertTrue(refund.received(10).canReclaim(2));
        assertEquals(18, refund.received(12).poured());
        assertFalse(refund.received(12).pending());
        assertTrue(restored.afterHarvest(0).fluidBalances.isEmpty());
    }

    @Test void handlingTargetDoesNotKeepAStandingStockOfSixteenForOneSmallPour() {
        assertEquals(1,FluidContainers.waveDemand(stage(1),0));
        assertTrue(new ActiveMachineRun(stage(1000),0).waitLimit(false) >= 20000);
    }
}
