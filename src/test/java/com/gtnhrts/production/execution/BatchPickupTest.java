package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.WorkshopObservations;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BatchPickupTest {
    private static final ItemKey RAW = ItemKey.of("test:raw");
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey PRODUCT = ItemKey.of("test:product");
    private static final BlockPos3 HERE = new BlockPos3(0, 64, 0);

    private static ActiveMachineRun machine(ItemKey input, ItemKey output, int ticks, int loaded) {
        String id = "gt.recipe.lathe";
        var station = WorldStation.gtMachine(HERE, id, "Lathe", 1, 101, 3);
        var recipe = new RecipeStep(output.registryId, RecipeStep.Kind.GT_MACHINE, id, 1, -1, ticks,
                List.of(IngredientSpec.consumed(input, 1)), null, false, output, 1, List.of());
        var stage = new PlannedStage(input == RAW ? 0 : 1, recipe, station, 640, 640, Map.of(input, 640), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(input, 640 - loaded);
        run.observeActivity(1, 0);
        run.finishVisit(0);
        return run;
    }

    private static long dispatch(ActiveMachineRun source, ActiveMachineRun dest, BlockPos3 feet, long tick) {
        long now = System.currentTimeMillis();
        source.pickup.sample(source, tick, now);
        dest.pickup.sample(dest, tick, now);
        source.pickup.supply(source, List.of(source, dest), feet, tick);
        return source.pickup.due();
    }

    @Test void magnesiumCollectionFollowsOxygenSpaceAndLastPartialLoad() {
        String id = "gt.recipe.electrolyzer";
        var station = WorldStation.gtMachine(HERE, id, "Electrolyzer", 2, 101, 3);
        var recipe = new RecipeStep("magnesium", RecipeStep.Kind.GT_MACHINE, id, 2, -1, 180,
                List.of(IngredientSpec.consumed(RAW, 10)), null, false, PART, 1,
                List.of(new RecipeStep.ItemAmount(PRODUCT, 2), new RecipeStep.ItemAmount(ItemKey.fluid("oxygen"), 6000)));
        var stage = new PlannedStage(0, recipe, station, 92, 92, Map.of(RAW, 920), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(1, 0);
        run.observeOutputTank(32000, 0);
        run.finishVisit(0);
        run.pickup.sample(run, 360, System.currentTimeMillis());
        assertEquals(900, run.pickup.due());
        run.collectedOutput = 2;
        run.observeOutputTank(32000, 12000);
        run.finishVisit(360);
        run.pickup.sample(run, 361, System.currentTimeMillis());
        assertEquals(900, run.pickup.due());
        run.collectedOutput = 90;
        run.observeOutputTank(32000, 0);
        run.finishVisit(16200);
        run.pickup.sample(run, 16201, System.currentTimeMillis());
        assertEquals(16560, run.pickup.due());
    }

    @Test void waitsUntilTheLastOfTenLoadedRunsAndLeavesEarlierForLongTrips() {
        var source = machine(RAW, PART, 50, 64);
        var dest = machine(PART, PRODUCT, 200, 10);
        assertEquals(1800, dispatch(source, dest, HERE, 0));
        assertEquals(1800, dispatch(source, dest, HERE, 1600));
        assertEquals(1800, dispatch(source, dest, HERE, 1800));
        assertTrue(dispatch(source, dest, HERE.offset(100, 0, 0), 0) < 1800);
        assertEquals(0, source.collectedOutput);
    }

    @Test void firstDeliveryWaitsForOneRealCycleAndFinalDeliveryUsesOnlyFedAmount() {
        var source = machine(RAW, PART, 800, 3);
        var dest = machine(PART, PRODUCT, 200, 0);
        assertEquals(800, dispatch(source, dest, HERE, 300));
        assertEquals(500, source.ticksToOutputCheck(300));
        source.pickup.sample(source, 800, System.currentTimeMillis());
        assertEquals(2400, source.pickup.due());
        source.observeActivity(0, 810);
        source.pickup.sample(source, 810, System.currentTimeMillis());
        assertEquals(5, source.ticksToOutputCheck(810));
        assertEquals(0, source.ticksToOutputCheck(815));
    }

    @Test void aBriefLightFlickerDoesNotCallThePlayerBack() {
        var source = machine(RAW, PART, 800, 8);
        source.observeActivity(0, 801);
        source.pickup.sample(source, 801, System.currentTimeMillis());
        assertEquals(5, source.ticksToOutputCheck(801));
        source.observeActivity(1, 803);
        source.pickup.sample(source, 803, System.currentTimeMillis());
        assertEquals(6400 - 803, source.ticksToOutputCheck(803));
    }

    @Test void consumerInputReadingBringsDeliveryForwardButDoesNotChangeTheLoad() {
        var source = machine(RAW, PART, 50, 64);
        var dest = machine(PART, PRODUCT, 200, 10);
        long now = System.currentTimeMillis();
        var input = new MachineReading.Content(PART, 1, 64);
        var reading = new MachineReading(MachineReading.Source.WAILA, now,
                new MachineReading.Work(true, true, 100, 200, false, false, false),
                new MachineReading.Power(null, null, null), new MachineReading.Structure(false, false, 1, null),
                List.of(input), List.of(), List.of());
        dest.observeReading(new MachineReading.Sample(reading, null, false), now);
        assertEquals(400, dispatch(source, dest, HERE, 300), 2);
        assertEquals(630, dest.remainingItemsToLoad.get(PART));
    }

    @Test void blastFurnaceDoesNotPatrolAtFifteenSecondsAndCollectsBeforeTheByproductOverflows() {
        String id = "gt.recipe.blastfurnace";
        var station = WorldStation.gtMultiblock(HERE, id, "EBF", 3, 1000, 2801, false,
                List.of(), List.of(HERE.offset(1, 0, 0)), List.of(HERE.offset(2, 0, 0)), List.of(), List.of());
        var recipe = new RecipeStep("test:hot", RecipeStep.Kind.GT_MACHINE, id, 3, -1, 800,
                List.of(IngredientSpec.consumed(RAW, 1)), null, false, PART, 1,
                List.of(new RecipeStep.ItemAmount(ItemKey.of("test:powder"), 6)));
        var stage = new PlannedStage(0, recipe, station, 640, 640, Map.of(RAW, 640), List.of());
        var source = new ActiveMachineRun(stage, 0);
        source.loadedOnce = true;
        source.remainingItemsToLoad.put(RAW, 576);
        source.observeActivity(1, 0);
        source.finishVisit(0);
        source.pickup.sample(source, 300, System.currentTimeMillis());
        assertFalse(source.idleSignal(null, 300).ready());
        assertEquals(8000, source.pickup.due());
        assertEquals("OUTPUT_SPACE", source.pickup.reason());
        assertTrue(source.idleSignal(null, 8000).ready());
        assertEquals(0, source.collectedOutput);
    }

    private static final ItemKey POWDER = ItemKey.of("test:powder");
    private static final BlockPos3 BUS = HERE.offset(0, 0, 1);

    private static ActiveMachineRun furnaces(int count) {
        String id = "gt.recipe.blastfurnace";
        var members = new java.util.ArrayList<WorldStation>();
        for (int i = 0; i < count; i++) members.add(WorldStation.gtMultiblock(HERE.offset(i, 0, 0),
                id, "EBF", 3, 1000, 2801, false, List.of(), List.of(HERE.offset(0, 0, 2)),
                List.of(BUS), List.of(), List.of()));
        var recipe = new RecipeStep("test:hot", RecipeStep.Kind.GT_MACHINE, id, 3, -1, 800,
                List.of(IngredientSpec.consumed(RAW, 1)), null, false, PART, 1,
                List.of(new RecipeStep.ItemAmount(POWDER, 6)));
        var stage = new PlannedStage(0, recipe, members.get(0), 640, 640, Map.of(RAW, 640), List.of());
        var run = new ActiveMachineRun(stage, 0);
        if (count > 1) run.parallel = new MultiblockBatch(stage, members);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.observeActivity(count, 0);
        run.finishVisit(0);
        return run;
    }

    private static WorkshopObservations.Bay bus(int slots, MachineReading.Content... stacks) {
        return new WorkshopObservations.Bay(BUS, false, new WorkshopObservations.PortSize(slots, 64, 0, 0),
                new WorkshopObservations.Contents("WAILA", System.currentTimeMillis(), List.of(stacks), true, null));
    }

    @Test void fourFurnacesShareOneLargeBusAndAllProductsCompeteForItsSlots() {
        var run = furnaces(4);
        assertEquals(List.of(BUS), run.parallel.outputBuses);
        assertEquals(1, run.parallel.buses.size());
        long now = System.currentTimeMillis();
        var input = new WorkshopObservations.Bay(run.parallel.buses.get(0), false, WorkshopObservations.PortSize.UNKNOWN,
                new WorkshopObservations.Contents("WAILA", now, List.of(new MachineReading.Content(RAW, 18, null)), false, null));
        run.observePorts(List.of(input), List.of(bus(16, new MachineReading.Content(PART, 64, null))), now);
        assertEquals(18, run.visibleInput(RAW, now));
        assertEquals(64, run.visibleOutput(now));
        assertEquals(138, run.outputSpace(now).batches()); // 3 stacks of ingots and 13 of powder
        run.pickup.sample(run, 12800, now);
        assertFalse(run.idleSignal(null, 12800).ready());
        assertTrue(run.pickup.due() > 12800);
        assertEquals(0, run.visibleOutput(now + 501));
        assertEquals(0, run.collectedOutput);
        run.observePorts(List.of(), List.of(bus(2, new MachineReading.Content(PART, 10, null),
                new MachineReading.Content(POWDER, 60, null))), now);
        run.pickup.sample(run, 12800, now);
        assertEquals(12800, run.pickup.due());
        assertTrue(run.idleSignal(null, 12800).ready());
        assertEquals(0, run.collectedOutput);
    }

    @Test void staggeredFurnacesCanBeCheckedRemotelyWithoutAssumingAllFinishTogether() {
        var run = furnaces(4);
        long now = System.currentTimeMillis();
        for (int progress : List.of(700, 500, 300, 100))
            run.memberClocks().add(new MachineReading.Sample(reading(now, progress, 0), null, false));
        run.observePorts(List.of(), List.of(bus(16)), now);
        run.pickup.sample(run, 800, now);
        assertEquals(900, run.pickup.readyAt(run, 1, 800));
        assertEquals(1500, run.pickup.readyAt(run, 4, 800));
        assertEquals(1700, run.pickup.readyAt(run, 5, 800));
        run.memberClocks().subList(1, 4).clear();
        run.pickup.sample(run, 200, now);
        assertEquals(300, run.pickup.readyAt(run, 1, 200));
        assertEquals(800, run.pickup.readyAt(run, 4, 200));
        assertEquals(0, run.collectedOutput);
    }

    @Test void measuredFluidAndOversizedBusReplaceTheFallbackWithoutCreditingGoods() {
        var run = machine(RAW, PART, 50, 640);
        var big = new WorkshopObservations.Bay(BUS, false, new WorkshopObservations.PortSize(1, 64, 0, 1024), null);
        assertEquals(1024, OutputSpace.estimate(run.stage.recipe, 1, List.of(big)).batches());
        var liquid = ItemKey.fluid("oxygen");
        var tank = new WorkshopObservations.Bay(BUS, true, new WorkshopObservations.PortSize(0, 0, 64000, 0),
                new WorkshopObservations.Contents("WAILA", 1000,
                        List.of(new MachineReading.Content(liquid, 63000, 64000)), false, null));
        var space = OutputSpace.estimate(machine(RAW, liquid, 50, 640).stage.recipe, 1000, List.of(tank));
        assertEquals(64, space.batches());
        assertEquals(1, space.freeBatches());
    }

    @Test void checkingAnEmptyOutputDoesNotStartAnotherFullStackWait() {
        var source = machine(RAW, PART, 100, 64);
        source.pickup.sample(source, 6400, System.currentTimeMillis());
        source.finishVisit(6400);
        source.pickup.sample(source, 6410, System.currentTimeMillis());
        assertEquals(6500, source.pickup.due());
        assertEquals("RECHECK", source.pickup.reason());
    }

    @Test void fullStackOrLastPartialWaveDoesNotWaitForTheConsumer() {
        var source = machine(RAW, PART, 20, 120);
        var dest = machine(PART, PRODUCT, 200, 10);
        assertEquals(1280, dispatch(source, dest, HERE, 0));
        source.collectedOutput = 64;
        source.finishVisit(1280);
        source.pickup.sample(source, 1300, System.currentTimeMillis());
        assertEquals(2400, source.pickup.due());
    }

    private static MachineReading reading(long time, int progress, int stored) {
        var part = new MachineReading.Content(PART, 1, null);
        return new MachineReading(MachineReading.Source.WAILA, time,
                new MachineReading.Work(true, true, progress, 800, false, false, false),
                new MachineReading.Power(null, null, null), new MachineReading.Structure(false, false, 1, null),
                List.of(), stored == 0 ? List.of() : List.of(new MachineReading.Content(PART, stored, 64)), List.of(part));
    }

    @Test void slowFirstCycleUsesMeasuredProgressInsteadOfTravellingOnTheNominalDeadline() {
        var source = machine(RAW, PART, 800, 16);
        var dest = machine(PART, PRODUCT, 200, 0);
        long now = System.currentTimeMillis();
        source.observeReading(null, now - 1000);
        source.observeReading(new MachineReading.Sample(reading(now, 600, 0), reading(now - 500, 595, 0), false), now);
        assertEquals(1200, dispatch(source, dest, HERE, 800), 2);
        assertEquals(1200, dispatch(source, dest, HERE, 801), 2);
    }

    @Test void measuredTimeAndRealOutputOverrideTheClockWithoutCreditingInventory() {
        var source = machine(RAW, PART, 100, 16);
        var dest = machine(PART, PRODUCT, 200, 0);
        long now = System.currentTimeMillis();
        source.observeReading(null, now - 1000);
        source.observeReading(new MachineReading.Sample(reading(now, 600, 0), reading(now - 500, 590, 0), false), now);
        assertEquals(800, dispatch(source, dest, HERE, 600), 2);
        source.observeReading(new MachineReading.Sample(reading(now, 0, 1), null, false), now);
        assertEquals(601, dispatch(source, dest, HERE, 601));
        assertEquals(0, source.collectedOutput);
    }
}
