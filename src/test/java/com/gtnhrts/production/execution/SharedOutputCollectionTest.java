package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.StorageDepositAction.TabbedDepositPolicy;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SharedOutputCollectionTest {
    @Test void identicalOutputsDoNotRequireFractionalPoursIntoPrivateHatches() {
        var oxygen = ItemKey.fluid("oxygen");
        var first = withHatch(0, FEED);
        var other = withHatch(2, OTHER);
        var common = withHatch(2, FEED);
        for (int amount : new int[]{144, 500, 1000, 1500, 2000}) {
            var stage = new PlannedStage(0, pair(2, other).stage.recipe, first, 2, 2,
                    Map.of(DUST, 2, oxygen, amount * 2), List.of(), Set.of());
            var split = new MultiblockBatch(stage, List.of(first, other));
            assertEquals(amount, split.portion(oxygen));
            assertEquals(amount % 1000 != 0, split.needsSingleFeed(stage));
            assertFalse(new MultiblockBatch(stage, List.of(first, common)).needsSingleFeed(stage));
        }
    }

    private static WorldStation withHatch(int x, BlockPos3 hatch) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), EBF, "EBF", 3, 1000, 2801, false,
                List.of(), List.of(FEED.offset(x, 0, 1)), List.of(SHARED), List.of(hatch), List.of());
    }

    @Test void fluidOrderCollectsOnlySolidExtrasAndLimitsThemToTheOrder() {
        var output = ItemKey.fluid("creosote");
        var recipe = new RecipeStep("pyro", RecipeStep.Kind.GT_MACHINE, "gt.recipe.pyro", 1, -1, 100,
                List.of(IngredientSpec.consumed(DUST, 1)), null, false, output, 500,
                List.of(new RecipeStep.ItemAmount(INGOT, 2), new RecipeStep.ItemAmount(ItemKey.fluid("gas"), 50)));
        var stage = new PlannedStage(0, recipe, furnace(0, SHARED), 3, 1500, Map.of(DUST, 3), List.of(), Set.of());
        assertEquals(Map.of(INGOT, 6), new ActiveMachineRun(stage, 0).expectedSolidByproducts());
    }

    private static final String EBF = "gt.recipe.blastfurnace";
    private static final BlockPos3 FEED = new BlockPos3(1, 64, 1);
    private static final BlockPos3 SHARED = new BlockPos3(1, 64, 2);
    private static final BlockPos3 OTHER = new BlockPos3(3, 64, 2);
    private static final ItemKey DUST = ItemKey.of("test:stainless_dust");
    private static final ItemKey INGOT = ItemKey.of("test:stainless_ingot");

    private static WorldStation furnace(int x, BlockPos3... outputs) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), EBF, "EBF", 3, 1000, 2801, false,
                List.of(), List.of(FEED), List.of(outputs), List.of(), List.of());
    }

    private static ActiveMachineRun pair(int count, WorldStation second) {
        var first = furnace(0, SHARED);
        var recipe = new RecipeStep("stainless", RecipeStep.Kind.GT_MACHINE, EBF, 1, -1, 1200,
                List.of(IngredientSpec.consumed(DUST, 1)), null, false, INGOT, 1, List.of());
        var stage = new PlannedStage(0, recipe, first, count, count, Map.of(DUST, count), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        run.parallel = new MultiblockBatch(stage, List.of(first, second));
        return run;
    }

    @Test void bothExitBusesShareOneFedQuantityAcrossReloadAndASecondOrderStartsFresh() {
        var run = pair(64, furnace(2, SHARED, OTHER));
        run.remainingItemsToLoad.put(DUST, 48);
        run.collectedOutput = 3;
        var first = new OrderTransfers();
        first.track(run);
        assertEquals(13, first.remaining(SHARED, INGOT));
        assertEquals(5, first.receive(OTHER, INGOT, 5, false));
        var saved = new java.util.Properties();
        first.write(saved);
        var restored = OrderTransfers.read(saved);
        assertTrue(first.same(restored));
        assertEquals(8, restored.remaining(SHARED, INGOT));
        assertEquals(8, restored.receive(SHARED, INGOT, 21, true));
        assertEquals(0, restored.remaining(OTHER, INGOT));
        restored.write(saved);
        assertEquals(0, OrderTransfers.read(saved).receive(SHARED, INGOT, 4, true));
        var next = new OrderTransfers();
        next.merge(restored);
        assertEquals(Integer.MAX_VALUE, next.remaining(SHARED, INGOT));
        assertEquals(4, next.receive(SHARED, INGOT, 4, true));
    }

    @Test void playerSuppliedIngotsDoNotCreateByproductsForUnfedBatches() {
        var salt = ItemKey.of("test:chloride");
        var recipe = new RecipeStep("hot", RecipeStep.Kind.GT_MACHINE, EBF, 3, -1, 800,
                List.of(IngredientSpec.consumed(DUST, 2)), null, false, INGOT, 1,
                List.of(new RecipeStep.ItemAmount(salt, 6)));
        var stage = new PlannedStage(0, recipe, furnace(0, SHARED), 64, 64, Map.of(DUST, 128), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        assertTrue(run.manualInput(FEED, DUST, 32, 32));
        var pause = new PausedReceipts();
        pause.begin(List.of(run), key -> 0);
        pause.watchPlanned(INGOT, key -> 0);
        assertTrue(pause.observe(key -> key.equals(INGOT) ? 56 : 0, (r, k, n) -> assertEquals(48, n)));
        assertEquals(16, run.uncollectedFedOutput());
        assertEquals(Map.of(salt, 96), run.expectedSolidByproducts());
        assertEquals(Map.of(INGOT, 8), pause.additions(k -> 56, Map.of()));
        assertEquals(Map.of(INGOT, 4), pause.additions(k -> 56, Map.of(INGOT, 52)));
        assertTrue(pause.observe(key -> key.equals(INGOT) ? 56 : 384, (r, k, n) -> assertEquals(96, n)));
        assertEquals(96, run.receivedByproducts.get(salt));
        assertFalse(pause.observe(key -> key.equals(INGOT) ? 56 : 384, (r, k, n) -> fail()));
    }

    @Test void partialPlayerHelpReducesBothPowderAndOxygenExactlyOnce() {
        var oxygen = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("hot", RecipeStep.Kind.GT_MACHINE, EBF, 3, -1, 800,
                List.of(IngredientSpec.consumed(DUST, 2), IngredientSpec.consumed(oxygen, 1000)), null,
                false, INGOT, 1, List.of());
        var stage = new PlannedStage(0, recipe, withHatch(0, FEED), 64, 64,
                Map.of(DUST, 128, oxygen, 64000), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        run.collectedOutput = 20;
        run.remainingItemsToLoad.put(DUST, 88);
        run.remainingFluidsToLoad.put(oxygen, 44000);
        var receipts = new PausedReceipts();
        var deltas = new java.util.ArrayList<Integer>();
        PausedReceipts.Receipt add = (machine, key, n) -> deltas.add(n);
        receipts.begin(List.of(run), key -> 20);
        assertTrue(receipts.observe(key -> 50, add));
        assertEquals(28, run.remainingItemsToLoad.get(DUST));
        assertEquals(14000, run.remainingFluidsToLoad.get(oxygen));
        assertFalse(receipts.observe(key -> 50, add));
        receipts.begin(List.of(run), key -> 50);
        assertFalse(receipts.observe(key -> 50, add));
        assertTrue(receipts.observe(key -> 64, add));
        assertEquals(List.of(30, 14), deltas);
        assertTrue(run.canReleaseStation());
        assertTrue(run.getRemainingTopUpDeficits().isEmpty());
    }

    @Test void twoBatchesForwardedToTheNextMachineCountOnceEachWhilePaused() {
        var run = pair(8, furnace(2, OTHER));
        var pause = new PausedReceipts();
        pause.begin(List.of(run), k -> 0);
        PausedReceipts.Receipt add = (r, k, n) -> assertEquals(4, n);
        assertTrue(pause.observe(k -> 4, add));
        assertFalse(pause.observe(k -> 0, add));
        assertFalse(pause.observe(k -> 4, add));
        pause.forwarded(INGOT, 4);
        assertFalse(pause.observe(k -> 0, add));
        assertTrue(pause.observe(k -> 4, add));
        assertEquals(8, run.playerSupply());
        assertTrue(run.isComplete());
    }

    @Test void disputedPickupCannotSatisfyAnotherMachineOrBecomeAPlannedIntermediate() {
        var run = pair(8, furnace(2, OTHER));
        var pause = new PausedReceipts();
        pause.begin(List.of(run), k -> 0);
        pause.exclude(INGOT);
        pause.watchPlanned(INGOT, k -> 0);
        pause.watchPlanned(DUST, k -> 0);
        assertFalse(pause.observe(k -> 8, (r, k, n) -> fail()));
        assertEquals(DUST, pause.supplied(k -> 8));
        assertEquals(0, run.collectedOutput);
    }

    @Test void confirmedOtherPickupDoesNotBecomePausedProductionOrMaskLaterHelp() {
        var recipe = new RecipeStep("paused", RecipeStep.Kind.GT_MACHINE, EBF, 3, -1, 800,
                List.of(IngredientSpec.consumed(DUST, 1)), null, false, INGOT, 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, withHatch(0, FEED), 10, 10,
                Map.of(DUST, 10), List.of(), Set.of()), 0);
        var pause = new PausedReceipts();
        pause.begin(List.of(run), key -> 3);
        ItemMovements.move(ItemMovements.Action.FETCH, INGOT, 4, "chest", "bag");
        PausedReceipts.Receipt add = (r, k, n) -> ItemMovements.move(ItemMovements.Action.RECEIVE, k, n, "manual", "bag");
        assertFalse(pause.observe(key -> 7, add));
        assertTrue(pause.observe(key -> 15, add));
        assertEquals(8, run.collectedOutput);
        assertFalse(pause.observe(key -> 15, add));
        assertTrue(pause.observe(key -> 17, add));
        assertEquals(10, run.collectedOutput);
    }

    @Test void pauseAcceptsThePlayersRemainingHotIngotsWithoutFetchingOldFluidShortage() {
        var fluid = ItemKey.fluid("titaniumtetrachloride");
        var powder = ItemKey.of("test:magnesium_chloride");
        var recipe = new RecipeStep("hot_titanium", RecipeStep.Kind.GT_MACHINE, EBF, 3, -1, 800,
                List.of(IngredientSpec.consumed(DUST, 2), IngredientSpec.consumed(fluid, 1000)), null, false,
                INGOT, 1, List.of(new RecipeStep.ItemAmount(powder, 6)));
        var stage = new PlannedStage(0, recipe, withHatch(0, FEED), 64, 64,
                Map.of(DUST, 128, fluid, 64000), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.put(DUST, 0);
        run.remainingFluidsToLoad.put(fluid, 10000);
        run.missingCarriedInput = fluid;
        run.collectedOutput = 30;
        run.receivedByproducts.put(powder, 180);
        var bag = new java.util.HashMap<>(Map.of(INGOT, 30, powder, 180));
        var received = new java.util.HashMap<ItemKey, Integer>();
        var pause = new PausedReceipts();
        PausedReceipts.Receipt record = (r, key, n) -> received.merge(key, n, Integer::sum);
        pause.begin(List.of(run), bag::get);
        assertFalse(pause.observe(bag::get, record));
        // Eight taken from a visible bus have already been accounted for.
        run.collectedOutput += 8;
        bag.put(INGOT, 38);
        assertFalse(pause.observe(bag::get, record));
        bag.put(INGOT, 58);
        assertTrue(pause.observe(bag::get, record));
        assertEquals(6000, run.remainingFluidsToLoad.get(fluid));
        bag.put(INGOT, 64);
        assertTrue(pause.observe(bag::get, record));
        assertFalse(run.hasRemainingInputsToLoad());
        assertFalse(run.canReleaseStation(), "byproduct pickup still outstanding");
        bag.put(powder, 384);
        assertTrue(pause.observe(bag::get, record));
        assertEquals(64, run.collectedOutput);
        assertEquals(384, run.receivedByproducts.get(powder));
        assertEquals(Map.of(INGOT, 26, powder, 204), received);
        assertFalse(pause.observe(bag::get, record));
        assertTrue(run.canReleaseStation());
        assertNull(run.missingCarriedInput);
        assertEquals(0, run.getPouredInputFluidMb(fluid.getFluidName()));
    }

    @Test void sharedFeedAndFinalReceiptDoNotRequireTwoMoreTripsAroundTheFurnaces() {
        var run = pair(12, furnace(2, OTHER));
        assertFalse(run.parallel.feedAlreadyVerified(0, run.stage));
        assertTrue(run.parallel.feedAlreadyVerified(1, run.stage));
        run.loadedOnce = true;
        run.collectedOutput = 5;
        run.confirmCollectedBuses(Set.of(SHARED));
        run.collectedOutput = 12;
        assertEquals(Set.of(SHARED, OTHER), run.pendingOutputBuses().keySet());
        run.confirmCollectedBuses(Set.of(SHARED, OTHER));
        assertTrue(run.pendingOutputBuses().isEmpty());
    }

    @Test void initiallyEmptyBusDoesNotAuthorizeMoreThanThePhysicalBatchYield() {
        var run = pair(16, furnace(2, OTHER));
        assertFalse(run.canCollectWholeStack(SHARED, 36));
        run.recordEmptyBeforeLoad(SHARED);
        run.loadedOnce = true;
        run.recordEmptyBeforeLoad(OTHER);
        assertFalse(run.canCollectWholeStack(SHARED, 36));
        assertFalse(run.canCollectWholeStack(OTHER, 36));
        assertTrue(run.canCollectWholeStack(OTHER, 16));
    }

    @Test void fourControllersDoNotReleaseUntilTheLastPhysicalBusIsEmpty() {
        var run = pair(16, furnace(2, OTHER));
        var side = SHARED.offset(4, 0, 0);
        var last = SHARED.offset(6, 0, 0);
        run.parallel = new MultiblockBatch(run.stage, List.of(run.assignedStation, furnace(2, OTHER),
                furnace(4, SHARED, side), furnace(6, side, last)));
        run.loadedOnce = true;
        run.collectedOutput = 16;
        assertEquals(Set.of(SHARED, OTHER, side, last), run.pendingOutputBuses().keySet());
        run.confirmOutputBusEmpty(SHARED);
        run.confirmOutputBusEmpty(OTHER);
        run.confirmOutputBusEmpty(side);
        run.outputBlockedByInventory = true;
        assertFalse(run.canReleaseStation());
        run.outputBlockedByInventory = false;
        assertEquals(Set.of(last), run.pendingOutputBuses().keySet());
        assertFalse(run.canReleaseStation());
        run.confirmOutputBusEmpty(last);
        assertTrue(run.canReleaseStation());
    }

    @Test void treeFarmRequiresReturnedToolAndActualHarvestBeforeNextCycle() {
        var saw = ItemKey.of("test:saw");
        var wood = ItemKey.of("test:wood");
        var recipe = new RecipeStep("tree_growth:LOG", RecipeStep.Kind.GT_MACHINE, "gt.recipe.treefarm",
                1, -1, 100, List.of(IngredientSpec.tool(List.of(saw), "Saw")), List.of(), false, wood, 5, List.of());
        var stage = new PlannedStage(0, recipe, furnace(0, SHARED), 2, 10, Map.of(), List.of(saw), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        run.catalystsToLoad.clear();
        run.catalystsLoaded.add(saw);
        run.treeToolInserted();
        assertFalse(run.requestNextTreeCycle());
        run.catalystsLoaded.clear();
        assertFalse(run.requestNextTreeCycle());
        run.collectedOutput = 5;
        assertTrue(run.requestNextTreeCycle());
        assertFalse(run.requestNextTreeCycle());
        assertEquals(List.of(saw), run.catalystsToLoad);
        run.catalystsToLoad.clear();
        run.treeToolInserted();
        run.collectedOutput = 17;
        assertFalse(run.requestNextTreeCycle());
        assertFalse(run.canReleaseStation());
        run.confirmOutputBusEmpty(SHARED);
        assertTrue(run.canReleaseStation());
    }

    @Test void fullySharedPairFeedsSixteenOnceAndCollectsAtOnePhysicalBus() {
        var run = pair(16, furnace(2, SHARED));
        assertEquals(2, run.controllerCount());
        assertEquals(List.of(FEED), run.parallel.buses);
        assertEquals(16, run.parallel.limit(FEED, DUST, 16));
        run.parallel.accepted(FEED, DUST, 16);
        assertEquals(0, run.parallel.limit(FEED, DUST, 16));
        assertEquals(List.of(SHARED), run.parallel.outputBuses);
        assertSame(run.assignedStation, run.parallel.owner(SHARED));
    }

    @Test void sharedAndPrivateOutputsBothCountEvenWithOnlyOneBatch() {
        var second = furnace(2, SHARED, OTHER);
        var run = pair(1, second);
        assertEquals(List.of(SHARED, OTHER), run.parallel.outputBuses);
        assertNull(ManualBusPickup.owner(run, SHARED));
        run.loadedOnce = true;
        assertSame(second, ManualBusPickup.owner(run, OTHER));
        assertNull(ManualBusPickup.owner(run, FEED));
        assertNull(ManualBusPickup.owner(run, OTHER.offset(1, 0, 0)));
    }

    @Test void indivisibleInputsStayTogetherButAllCommonFeedControllersAreTracked() {
        var first = furnace(0, SHARED);
        var second = furnace(2, OTHER);
        var recipe = pair(11, second).stage.recipe;
        var stage = new PlannedStage(0, recipe, first, 11, 11, Map.of(DUST, 13), List.of(), Set.of());
        assertFalse(MultiblockBatch.canSplitInputs(stage));
        assertTrue(MultiblockBatch.sameFeeds(first, second));
        var independent = WorldStation.gtMultiblock(new BlockPos3(4, 64, 0), EBF, "EBF", 3, 1000, 2801,
                false, List.of(), List.of(FEED.offset(2, 0, 0)), List.of(OTHER), List.of(), List.of());
        assertFalse(MultiblockBatch.sameFeeds(first, independent));
        var group = new MultiblockBatch(stage, List.of(first, second));
        assertEquals(13, group.limit(FEED, DUST, 64));
        group.accepted(FEED, DUST, 11);
        assertEquals(2, group.limit(FEED, DUST, 64));
        assertEquals(List.of(SHARED, OTHER), group.outputBuses);
    }

    @Test void completedOutputIsNotReleasedUntilEveryPhysicalBusIsCleared() {
        var run = pair(16, furnace(2, SHARED, OTHER));
        run.loadedOnce = true;
        run.confirmOutputBusEmpty(SHARED); // preflight cannot satisfy postflight
        run.collectedOutput = 16;
        assertEquals(Set.of(SHARED, OTHER), run.pendingOutputBuses().keySet());
        run.confirmOutputBusEmpty(SHARED);
        run.confirmOutputBusEmpty(FEED);
        assertEquals(Set.of(OTHER), run.pendingOutputBuses().keySet());
        assertFalse(run.canReleaseStation());
        run.outputBlockedByInventory = true;
        run.confirmOutputBusEmpty(OTHER);
        assertFalse(run.canReleaseStation());
        run.outputBlockedByInventory = false;
        assertTrue(run.canReleaseStation());
    }

    @Test void cleanupIncludesLinkedFurnacePortsButNeverAdjacentStorage() {
        var run = pair(1, furnace(2, OTHER));
        run.parallel = null;
        run.sharedFurnaceBuses.put(OTHER, new BlockPos3(2, 64, 0));
        run.outputBoxes.put(FEED, new ActiveMachineRun.OutputBox(SHARED, null, 12));
        run.collectedOutput = 1;
        assertEquals(Set.of(SHARED, OTHER), run.pendingOutputBuses().keySet());
        run.confirmOutputBusEmpty(OTHER);
        run.confirmOutputBusEmpty(SHARED);
        assertTrue(run.canReleaseStation());
    }

    @Test void handoffAfterManualCollectionStillWaitsForCatalysts() {
        var run = pair(16, furnace(2, SHARED));
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.catalystsLoaded.add(ItemKey.of("test:mold"));
        run.collectedOutput = ManualBusPickup.confirmed(16, 16, 16);
        assertTrue(run.isReadyForVisit(null, 1));
        assertFalse(run.canReleaseStation());
        run.catalystsLoaded.clear();
        assertFalse(run.canReleaseStation());
        run.confirmOutputBusEmpty(SHARED);
        assertTrue(run.canReleaseStation());
    }

    @Test void partialShutdownAndStaleActiveFlagsCannotHideASmallOrder() {
        assertEquals(105, ActiveMachineRun.nextOutputCheck(20, 100, 12000, 2));
        assertEquals(406, ActiveMachineRun.nextOutputCheck(106, 100, 12000, 2));
        assertEquals(120, ActiveMachineRun.nextOutputCheck(20, -1, 20, 1));
    }

    @Test void aSingleMachineStillChecksItsOutputIfTheRunningSignalNeverTurnsOff() {
        var lathe = WorldStation.gtMachine(new BlockPos3(18, 65, 73), "gt.recipe.lathe", "车床", 2, 101, 3);
        var recipe = new RecipeStep("turn", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", 1, -1, 2000,
                List.of(IngredientSpec.consumed(DUST, 1)), null, false, INGOT, 1, List.of());
        var stage = new PlannedStage(0, recipe, lathe, 16, 16, Map.of(DUST, 16), List.of());
        var run = new ActiveMachineRun(stage, 0);
        assertEquals(-1, run.ticksToOutputCheck(1));
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(1, 1);
        assertEquals(260, run.ticksToOutputCheck(40));
        assertTrue(run.outputWaitText(40).contains("0/16"));
        assertTrue(run.outputWaitText(40).contains("13"));
        assertFalse(run.prioritizeOutputVisit(299));
        assertTrue(run.prioritizeOutputVisit(300));
        assertFalse(run.canReleaseStation());
        run.collectedOutput = 12;
        run.lastVisitTick = 320;
        run.observeActivity(0, 322);
        assertEquals(3, run.ticksToOutputCheck(322));
        assertTrue(run.outputWaitText(322).contains("12/16"));
        assertTrue(run.prioritizeOutputVisit(325));
        assertFalse(run.isComplete());
    }

    @Test void twoSharedControllersCollectPartialOutputThenHandTheBusToTheNextRecipe() {
        var second = furnace(2, SHARED);
        var run = pair(16, second);
        var silicon = ItemKey.of("test:solar_silicon");
        var nextRecipe = new RecipeStep("solar", RecipeStep.Kind.GT_MACHINE, EBF, 1, -1, 1200,
                List.of(IngredientSpec.consumed(DUST, 1)), null, false, silicon, 1, List.of());
        var next = new PlannedStage(1, nextRecipe, second, 16, 16, Map.of(DUST, 16), List.of(), Set.of(0));
        var plan = com.gtnhrts.production.recipe.ProductionPlan.ok(silicon, 16, List.of(run.stage, next),
                Map.of(), Map.of(), null);
        var running = new java.util.LinkedHashMap<Integer, ActiveMachineRun>();
        var dispatch = new MachineDispatch(plan, new boolean[2], running);
        running.put(0, run);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(2, 10);
        run.observeActivity(1, 100);
        assertFalse(run.prioritizeOutputVisit(104));
        assertTrue(run.prioritizeOutputVisit(105));
        run.collectedOutput = 8;
        run.lastVisitTick = 106;
        assertFalse(run.prioritizeOutputVisit(107));
        assertFalse(run.canReleaseStation());
        assertTrue(dispatch.isOccupied(second.pos));
        assertTrue(MachineDispatch.usesOccupiedPort(next.station, dispatch.reservedRunPorts()));
        run.observeActivity(0, 140);
        assertTrue(run.prioritizeOutputVisit(141));
        run.collectedOutput += 8;
        assertFalse(run.canReleaseStation());
        assertTrue(dispatch.isOccupied(second.pos));
        run.confirmOutputBusEmpty(SHARED);
        assertTrue(run.canReleaseStation());
        running.remove(0);
        assertFalse(dispatch.isOccupied(second.pos));
        assertFalse(MachineDispatch.usesOccupiedPort(next.station, dispatch.reservedRunPorts()));
        var nextRun = new ActiveMachineRun(next, 150);
        assertEquals(0, nextRun.collectedOutput);
        assertFalse(nextRun.prioritizeOutputVisit(151));
    }

    @Test void periodicOutputCheckIsNotProofThatTheMachineFinished() {
        var run = pair(16, furnace(2, SHARED));
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(2, 1);
        assertFalse(run.prioritizeOutputVisit(299));
        assertTrue(run.prioritizeOutputVisit(300));
        assertFalse(run.isComplete());
        assertFalse(run.canReleaseStation());
        run.lastVisitTick = 300;
        assertFalse(run.prioritizeOutputVisit(301));
        assertTrue(run.prioritizeOutputVisit(600));
        run.waitingForCellsVisits = 1;
        assertFalse(run.prioritizeOutputVisit(610));
    }

    @Test void cokeOvenReopensForOneStackWithoutAStopSignalAndCollectsOnlyTheConfirmedQuantity() {
        var wood = ItemKey.of("minecraft:log");
        var charcoal = ItemKey.of("minecraft:coal", 1, "木炭");
        for (var oven : List.of(WorldStation.gtMachine(new BlockPos3(10, 66, 38),
                "gt.recipe.cokeoven", "焦炉", 0, 236, -1), WorldStation.railcraftCokeOven(FEED, OTHER))) {
            var recipe = new RecipeStep("charcoal", RecipeStep.Kind.GT_MACHINE, oven.machineId, 0, -1, 300,
                    List.of(IngredientSpec.consumed(wood, 1)), null, false, charcoal, 1, List.of());
            var stage = new PlannedStage(0, recipe, oven, 64, 64, Map.of(wood, 64), List.of());
            var run = new ActiveMachineRun(stage, 0);
            run.loadedOnce = true;
            run.remainingItemsToLoad.clear();
            run.observeActivity(1, 5);
            assertTrue(run.outputWaitText(5).contains("0/64"));
            assertFalse(run.prioritizeOutputVisit(299));
            assertTrue(run.prioritizeOutputVisit(300));
            assertFalse(run.canReleaseStation());
            run.lastVisitTick = 315;
            run.collectedOutput = 32;
            assertFalse(run.prioritizeOutputVisit(316));
            assertTrue(run.prioritizeOutputVisit(615));
            assertFalse(run.canReleaseStation());
            run.collectedOutput = 64;
            assertTrue(run.canReleaseStation());
        }
    }

    @Test void oversizedManualPickupCannotHideBehindTheRemainingOrderCount() {
        var run = pair(11, furnace(2, SHARED));
        run.recordEmptyBeforeLoad(SHARED);
        run.loadedOnce = true;
        var transfer = new ManualBusPickup.Transfer(32, 0);
        assertEquals(0, transfer.sampleForRun(run, SHARED, 0, 32));
        assertEquals(0, transfer.sampleForRun(run, SHARED, 11, 32));
        assertEquals(5, transfer.sampleForRun(run, SHARED, 6, 37));
        run.collectedOutput = 5;
        assertEquals(6, transfer.sampleForRun(run, SHARED, 0, 43));
    }

    @Test void manualPickupRequiresBothSidesAndCapsCreditAtRemainder() {
        assertEquals(0, ManualBusPickup.confirmed(0, 11, 11));
        assertEquals(0, ManualBusPickup.confirmed(11, 0, 11));
        assertEquals(0, ManualBusPickup.confirmed(8, 11, 11));
        assertEquals(3, ManualBusPickup.confirmed(11, 11, 3));
        var run = pair(11, furnace(2, SHARED));
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.collectedOutput = ManualBusPickup.confirmed(5, 5, 11);
        assertFalse(run.canReleaseStation());
        run.collectedOutput += ManualBusPickup.confirmed(6, 6, 6);
        assertFalse(run.canReleaseStation());
        run.confirmOutputBusEmpty(SHARED);
        assertTrue(run.canReleaseStation());
        assertNull(ManualBusPickup.owner(run, SHARED));
        assertEquals(0, ManualBusPickup.confirmed(11, 11, 0));
    }

    @Test void eightPageCompartmentWaitsForAllSlotsAndInventorySync() {
        assertEquals(0, TabbedDepositPolicy.registeredTicks(36, 50, 400, 8));
        assertEquals(1, TabbedDepositPolicy.registeredTicks(36, 400, 400, 0));
        assertEquals(0, TabbedDepositPolicy.registeredTicks(0, 400, 400, 10));
        assertEquals(5, TabbedDepositPolicy.registeredTicks(36, 400, 400, 4));
    }

    @Test void asynchronousBusAndInventoryUpdatesAreCreditedOnceInEitherOrder() {
        var transfer = new ManualBusPickup.Transfer(11, 32);
        assertEquals(0, transfer.sample(11, 37, 11));
        assertEquals(5, transfer.sample(6, 37, 11));
        assertEquals(0, transfer.sample(6, 37, 6));
        assertEquals(0, transfer.sample(0, 37, 6));
        assertEquals(6, transfer.sample(0, 43, 6));
        assertEquals(0, transfer.sample(0, 43, 0));
    }

    @Test void unrelatedLaterInventoryChangesDoNotReconcileAnOldBusDecrease() {
        var transfer = new ManualBusPickup.Transfer(16, 0);
        for (int tick = 0; tick < 10; tick++) assertEquals(0, transfer.sample(5, 0, 16));
        assertEquals(0, transfer.sample(5, 11, 16));
    }

    @Test void returningToAnotherPlayerSlotOrServerRollbackIsNotADeposit() {
        assertFalse(TabbedDepositPolicy.confirmed(0, 0, 16));
        assertFalse(TabbedDepositPolicy.confirmed(16, 0, 16));
        assertFalse(TabbedDepositPolicy.confirmed(0, 16, 16));
        assertFalse(TabbedDepositPolicy.confirmed(16, 16, 8));
        assertTrue(TabbedDepositPolicy.confirmed(8, 8, 16));
        assertTrue(TabbedDepositPolicy.confirmed(16, 16, 16));
    }
}
