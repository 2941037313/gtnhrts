package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.PendingStageView;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.RunningMachineView;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.WorkshopTiming.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkshopTimingTest {
    private static final ItemKey MG = ItemKey.of("test:magnesium");
    private static final ItemKey HOT = ItemKey.of("test:hot");
    private static final ItemKey COLD = ItemKey.of("test:titanium");
    private static final RecipeStep HEAT = machine("blastfurnace", MG, HOT);
    private static final RecipeStep COOL = machine("vacuumfreezer", HOT, COLD);
    private static final BlockPos3 HERE = new BlockPos3(0, 64, 0);
    private static final long NOW = 500;

    @BeforeEach @AfterEach void reset() { WorkshopTiming.clear(); }

    private static RecipeStep machine(String id, ItemKey from, ItemKey to) {
        return new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, "gt.recipe." + id, 2, -1, 600,
                List.of(IngredientSpec.consumed(from, 1)), List.of(), false, to, 1, List.of());
    }

    private static PlannedStage stage(int index, RecipeStep recipe, int distance, int count, Set<Integer> deps) {
        var pos = new BlockPos3(distance, 64, 0);
        var station = new WorldStation(pos, StationType.GT_MULTIBLOCK, recipe.machineId, recipe.recipeId, 2, 0, -1);
        return new PlannedStage(index, recipe, station, count, count, Map.of(recipe == HEAT ? MG : HOT, count),
                List.of(), deps);
    }

    private static ActiveMachineRun start(PlannedStage s) {
        var run = new ActiveMachineRun(s, 0);
        run.remainingItemsToLoad.clear();
        run.loadedOnce = true;
        return run;
    }

    private static void signal(ActiveMachineRun run, int first, int duration) {
        for (int t = first; t < first + duration; t++) run.observeActivity(1, t);
        run.observeActivity(0, first + duration);
    }

    private static MachineReading progress(long at, int done, int amount, boolean blocked) {
        return new MachineReading(MachineReading.Source.WAILA, at,
                new MachineReading.Work(true, !blocked, done, 1200, false, false, false),
                new MachineReading.Power(null, null, null), new MachineReading.Structure(false, false, 64, 100f),
                List.of(), List.of(), List.of(new MachineReading.Content(HOT, amount, null)));
    }

    @Test void splitOutputsCanTriggerAVisitButNeverCountAsReceipts() {
        var run = start(stage(0, HEAT, 0, 128, Set.of()));
        long now = System.currentTimeMillis();
        run.observeActivity(1, 40);
        var work = progress(now, 30, 128, false);
        run.observeReading(new MachineReading.Sample(work, null, false), now);
        assertFalse(run.idleSignal(null, 40).ready(), "控制器预告的产量不算现货");
        var actual = new MachineReading(work.source(), now, work.work(), work.power(), work.structure(),
                List.of(), List.of(new MachineReading.Content(HOT, 28, null),
                new MachineReading.Content(HOT, 36, null)), work.expected());
        run.observeReading(new MachineReading.Sample(actual, null, false), now);
        assertTrue(run.idleSignal(null, 40).ready());
        assertEquals(0, run.collectedOutput);
    }

    @Test void aLateActivityFlagDoesNotTurnAnEmptyFirstVisitIntoAStallOrAReceipt() {
        var run = start(stage(0, HEAT, 0, 64, Set.of()));
        run.observeActivity(0, 10);
        run.observeActivity(0, 35);
        assertTrue(run.waitingForFirstOutput());
        assertFalse(run.countEmptyMultiblockVisit());
        assertEquals(0, run.emptyCollectVisits);
        assertEquals(0, run.collectedOutput);
        var sample = new MachineReading.Sample(progress(1500, 200, 64, false), progress(1250, 100, 64, false), true);
        assertTrue(sample.progressing(1500));
        assertEquals(-1, sample.remainingTicks(1500));
        assertFalse(sample.progressing(3200));
        run.observeActivity(0, 2000);
        assertTrue(run.countEmptyMultiblockVisit());
        assertFalse(run.hasUntouchedInputs());
        assertEquals(0, run.collectedOutput);
    }

    @Test void partialDeliveryAndDwindlingInputsGiveOneObservedCycleWithoutReplayingWork() {
        var machine = new WorldStation(new BlockPos3(0, 64, 0), StationType.GT_SINGLEBLOCK,
                HEAT.machineId, HEAT.recipeId, 2, 0, -1);
        var run = start(new PlannedStage(0, HEAT, machine, 16, 16, Map.of(MG, 16), List.of(), Set.of()));
        run.observeActivity(0, 1);
        run.observeReading(new MachineReading.Sample(progress(1500, 10, 1, false), null, false), 1500);
        run.collectedOutput = 6;
        assertTrue(run.waitingForSingleBatch(10));
        run.observeActivity(0, 901);
        assertTrue(run.waitingForSingleBatch(10));
        run.observeActivity(0, 1301);
        assertFalse(run.waitingForSingleBatch(10));
        assertTrue(run.waitingForSingleBatch(9));
        assertEquals(6, run.collectedOutput);
        assertFalse(run.hasRemainingInputsToLoad());
    }

    @Test void firstWaveWaitsForOneCompleteRecipeIncludingLiquidButDoesNotWaitForTheWholeOrder() {
        var water = ItemKey.fluid("water");
        var furnace = stage(0, HEAT, 0, 640, Set.of()).station;
        var recipe = new RecipeStep("wet", RecipeStep.Kind.GT_MACHINE, HEAT.machineId, 2, -1, 60,
                List.of(IngredientSpec.consumed(MG, 1), IngredientSpec.consumed(water, 18)),
                List.of(), false, HOT, 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, furnace, 640, 640,
                Map.of(MG, 640, water, 640 * 18), List.of()), 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(MG, 576);
        run.remainingFluidsToLoad.put(water, 640 * 18 - 17);
        run.observeActivity(0, 1);
        assertFalse(run.waitingForFirstOutput());
        run.remainingFluidsToLoad.put(water, 640 * 18 - 18);
        run.observeActivity(0, 200);
        assertTrue(run.waitingForFirstOutput());
        assertFalse(run.requestBusSupply(false, false));
        assertFalse(run.countEmptyMultiblockVisit());
        assertEquals(576, run.getRemainingTopUpDeficits().get(MG));
        run.remainingItemsToLoad.put(MG, 512);
        run.observeActivity(0, 240);
        run.observeActivity(0, 265);
        assertFalse(run.waitingForFirstOutput());
        assertTrue(run.requestBusSupply(false, false));
        assertEquals(512, run.getRemainingTopUpDeficits().get(MG));
    }

    @Test void ticksAdvancingWithTheLampOffPreventAFalseStallWithoutPredictingDelivery() {
        var before = progress(1000, 10, 64, false);
        var after = new MachineReading(before.source(), 1250,
                new MachineReading.Work(false, true, 20, 1200, false, false, false),
                before.power(), before.structure(), List.of(), List.of(), before.expected());
        var sample = new MachineReading.Sample(after, before, false);
        assertTrue(sample.progressing(1250));
        assertEquals(-1, sample.remainingTicks(1250));
        assertFalse(sample.progressing(3000));
    }

    @Test void liveCycleTimesOnlyTheOutstandingDeliveryAndNeverBecomesAReceipt() {
        var run = start(stage(0, HEAT, 0, 64, Set.of()));
        run.observeActivity(1, 5);
        run.observeReading(null, 1000);
        var first = progress(1000, 150, 64, false);
        var fast = progress(1250, 250, 64, false);
        run.observeReading(new MachineReading.Sample(fast, first, false), 1250);
        assertEquals(48, run.observedRemaining(1250));
        var slow = progress(1500, 255, 64, false);
        run.observeReading(new MachineReading.Sample(slow, fast, false), 1500);
        assertEquals(945, run.observedRemaining(1500));
        assertEquals(-1, run.observedRemaining(3100));
        for (var rejected : List.of(
                new MachineReading.Sample(progress(1750, 0, 64, false), slow, false),
                new MachineReading.Sample(progress(1750, 255, 64, false), slow, false),
                new MachineReading.Sample(progress(1750, 260, 64, true), slow, false),
                new MachineReading.Sample(progress(1750, 260, 64, false), slow, true),
                new MachineReading.Sample(progress(1750, 260, 1, false), progress(1500, 255, 1, false), false),
                new MachineReading.Sample(progress(1750, 260, 64, false), progress(950, 255, 64, false), false))) {
            run.observeReading(rejected, 1750);
            assertEquals(-1, run.observedRemaining(1750));
        }
        assertEquals(0, run.collectedOutput);
        assertFalse(run.isComplete());
    }

    @Test void learnOnlyAfterReceiptAndForgetAccelerationWhenLate() {
        var s = stage(0, HEAT, 0, 64, Set.of());
        var run = start(s);
        signal(run, 100, 200);
        assertFalse(run.isComplete());
        assertEquals(64 * 600, WorkshopTiming.duration(s, s.station, 1));
        run.collectedOutput = 63;
        run.cycle.confirm(run);
        assertEquals(64 * 600, WorkshopTiming.duration(s, s.station, 1));
        run.collectedOutput = 64;
        run.cycle.confirm(run);
        assertEquals(200, WorkshopTiming.duration(s, s.station, 1));
        assertEquals(100, WorkshopTiming.duration(stage(4, HEAT, 0, 32, Set.of()), s.station, 1));
        assertEquals(64 * 600, WorkshopTiming.duration(s, stage(4, HEAT, 1, 64, Set.of()).station, 1));
        assertEquals(64 * 600, WorkshopTiming.duration(stage(4, COOL, 0, 64, Set.of()), s.station, 1));
        assertEquals(32 * 600, WorkshopTiming.duration(s, s.station, 2));
        var next = start(s);
        next.observeActivity(1, 900);
        assertEquals(200, next.scheduledRemaining(900), "loading and walking do not consume processing time");
        for (int t = 901; t <= 1151; t++) next.observeActivity(1, t);
        assertTrue(next.scheduledRemaining(1151) > 1000);
        assertFalse(next.isComplete());
        assertEquals(64 * 600, WorkshopTiming.duration(s, s.station, 1));
    }

    @Test void blockedInterruptedAndPartlyLoadedMachinesCannotTeachSpeed() {
        var s = stage(0, HEAT, 0, 1, Set.of());
        for (int mode = 0; mode < 5; mode++) {
            var run = start(s);
            if (mode == 0) run.outputBlockedByInventory = true;
            if (mode == 1) run.remainingItemsToLoad.put(MG, 1);
            if (mode == 2) run.cycle.invalidate();
            if (mode == 3) run.waitingForCellsVisits = 1;
            if (mode == 4) signal(run, 1, 10);
            signal(run, 60, 20);
            run.outputBlockedByInventory = false;
            run.remainingItemsToLoad.clear();
            run.waitingForCellsVisits = 0;
            run.collectedOutput = 1;
            run.cycle.confirm(run);
            assertEquals(600, WorkshopTiming.duration(s, s.station, 1));
        }
    }

    @Test void measuredVisitSeparatesWalkOpenHandleSyncAndSkipsUnconfirmedTransfers() {
        var clock = new WorkshopTiming.VisitClock();
        var dest = new BlockPos3(12, 64, 0);
        clock.start(FETCH, dest);
        for (int i = 0; i < 100; i++) clock.tick(HERE, true, false, false);
        clock.tick(dest, false, false, false);
        clock.tick(dest, false, true, false);
        clock.tick(dest, false, true, true);
        clock.tick(dest, false, false, true);
        assertEquals(new WorkshopTiming.Visit(100, 1, 1, 2, 12), clock.finish(dest, true));
        assertEquals(4, WorkshopTiming.service(FETCH, dest));
        assertTrue(WorkshopTiming.walk(HERE, dest, FETCH) > WorkshopTiming.walk(HERE, dest, LOAD));
        clock.start(FETCH, dest);
        clock.tick(dest, false, true, false);
        clock.finish(dest, false);
        assertEquals(4, WorkshopTiming.service(FETCH, dest));
        WorkshopTiming.clear();
        assertNotEquals(4, WorkshopTiming.service(FETCH, dest));
    }

    private static PendingStageView pending(PlannedStage s, long duration) {
        return new PendingStageView(s.stageIndex, s, true, true, s.station, 1,
                true, false, true, false, "", Map.of(), duration, duration, duration, 0, 0, false, 0, 0, false);
    }

    private static SchedulingSnapshot snapshot(int distance, int processingTicks, boolean urgent, boolean other) {
        var furnace = stage(0, HEAT, 0, 64, Set.of());
        var stock = stage(1, COOL, distance, 128, Set.of());
        var later = stage(2, COOL, distance, 64, Set.of(0));
        var third = stage(3, machine("compress", HOT, MG), 5, 1, Set.of());
        var plan = ProductionPlan.ok(COLD, 192, other ? List.of(furnace, stock, later, third)
                : List.of(furnace, stock, later), Map.of(), Map.of(), null);
        var run = new RunningMachineView(0, furnace, furnace.station, HERE, true, false,
                urgent, urgent, urgent, urgent, false, false, 1, NOW + 100, NOW + 200,
                0, false, false, 0, 0);
        var ready = pending(stock, processingTicks);
        return new SchedulingSnapshot(plan, NOW, HERE, 25, 1, 10, false, false, 64, 1, null, -1, -1,
                null, false, Map.of(HOT, 128), Map.of(HOT, 128), Map.of(), List.of(run),
                other ? List.of(ready, pending(third, 1)) : List.of(ready), null, 0);
    }

    private static DispatchIntent decide(SchedulingSnapshot snapshot, boolean space) {
        return DeliveryDispatch.reconsider(snapshot, new HeuristicJobScheduler().decide(snapshot), (a,b) -> space);
    }

    @Test void fastFarFreezerWaitsBrieflyButNearOrSlowOneStartsRightAway() {
        assertTrue(DeliveryDispatch.compare(200, 140, 160, 34, 120, 26).waitHere());
        var wait = assertInstanceOf(DispatchIntent.WaitIdle.class, decide(snapshot(44, 26, false, false), true));
        assertEquals("BATCH_WAIT", wait.trace().selectedRule());
        assertEquals(NOW + 5, wait.wakeUpJobTick());
        assertEquals(HERE, wait.standbyPos());
        for (var s : List.of(snapshot(2, 26, false, false), snapshot(44, 600, false, false),
                snapshot(44, 26, false, true)))
            assertEquals(DispatchIntent.VisitMode.LOAD,
                    assertInstanceOf(DispatchIntent.VisitMachine.class, decide(s, true)).mode());
        assertEquals(DispatchIntent.VisitMode.LOAD,
                assertInstanceOf(DispatchIntent.VisitMachine.class, decide(snapshot(44, 26, false, false), false)).mode());
        assertEquals(DispatchIntent.VisitMode.PRE_EMPTY,
                assertInstanceOf(DispatchIntent.VisitMachine.class, decide(snapshot(44, 26, true, false), true)).mode());
    }

    @Test void combineTheTripOnlyWithEnoughConfirmedStockAndRoomLeavingBothReceiptsIndependent() {
        var s = snapshot(44, 26, false, false);
        var selected = new DeliveryDispatch.Pair[1];
        var outcome = DeliveryDispatch.reconsider(s, new HeuristicJobScheduler().decide(s), (run, pair) -> {
            selected[0] = pair;
            return true;
        });
        assertInstanceOf(DispatchIntent.WaitIdle.class, outcome);
        var pair = selected[0];
        var trip = new TripCapacity(key -> new SchedulingSnapshot.BagSpace(64, 0));
        var carried = Map.of(HOT, 64);
        var available = Map.of(HOT, 192);
        for (var stage : List.of(pair.ready(), pair.following())) {
            var single = stage.consumedInputs;
            assertEquals(available, pair.pickup(stage, single, carried, available, trip, 7));
            assertEquals(Map.of(HOT, 128), StageSupplies.deficits(carried,
                    pair.pickup(stage, single, carried, available, trip, 7), stage));
            assertEquals(single, pair.pickup(stage, single, carried, Map.of(HOT, 191), trip, 7));
            assertEquals(single, pair.pickup(stage, single, carried, available, trip, 6));
        }
        assertEquals(128, pair.ready().expectedOutputCount);
        assertEquals(64, pair.following().expectedOutputCount);
        assertEquals(Set.of(0), pair.following().dependsOn);
    }

    @Test void downstreamGetsBacklogBeforeAnotherUpstreamLoad() {
        var s = snapshot(44, 26, false, false);
        var furnace = s.plan().stages.get(0);
        var stock = s.plan().stages.get(1);
        var snapshot = new SchedulingSnapshot(s.plan(), NOW, HERE, 25, 0, 10, false, false, 64, 1, null,
                -1, -1, null, false, Map.of(HOT, 128, MG, 64), Map.of(HOT, 128, MG, 64), Map.of(), List.of(),
                List.of(pending(furnace, 250), pending(stock, 240)), null, 0);
        assertEquals(1, new HeuristicJobScheduler().decide(snapshot).trace().selectedStageIndex());
    }
}
