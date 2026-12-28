package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StagePriorityTest {
    private final ItemKey sand = ItemKey.of("minecraft:sand");
    private final ItemKey glass = ItemKey.of("minecraft:glass");

    private ProductionPlan.PlannedStage stage(int index, int count, boolean furnace, Integer... dependencies) {
        var recipe = new RecipeStep("test:" + index,
                furnace ? RecipeStep.Kind.SMELTING : RecipeStep.Kind.CRAFTING_2X2,
                furnace ? "vanilla:furnace" : "crafting", 0, -1, furnace ? 200 : 1,
                List.of(IngredientSpec.consumed(sand, 1)), List.of(), false, glass, 1, List.of());
        return new ProductionPlan.PlannedStage(index, recipe,
                furnace ? WorldStation.vanillaFurnace(new BlockPos3(3, 64, index)) : null,
                count, count, Map.of(sand, count), List.of(), Set.of(dependencies));
    }

    @Test void emptyBusVisitsAreSpacedAndActivityRestartsTheIdleWindow() {
        var run = new ActiveMachineRun(stage(0, 1, true), 0);
        for (int tick : List.of(10, 12, 20, 35, 41, 50, 60)) {
            run.observeActivity(0, tick);
            run.countEmptyMultiblockVisit();
        }
        assertEquals(2, run.emptyCollectVisits);
        run.observeActivity(1, 65);
        run.observeActivity(0, 120);
        assertFalse(run.countEmptyMultiblockVisit());
        assertEquals(0, run.emptyCollectVisits);
        for (int tick = 125; tick <= 285; tick += 40) {
            run.observeActivity(0, tick);
            assertTrue(run.countEmptyMultiblockVisit());
        }
        assertEquals(5, run.emptyCollectVisits);
    }

    private StagePriority rank(ProductionPlan plan, int index, boolean carried, int bucket, boolean supply) {
        var step = plan.stages.get(index);
        return StagePriority.pending(plan, step, ProductionTimeline.duration(step, step.station, 1), carried, bucket, supply,
                plan.dependencyLayer(index), index * 10000);
    }

    private ProductionJob.PendingWork pending(ProductionPlan plan, boolean[] done, Set<Integer> running) {
        var pending = new ProductionJob.PendingWork();
        for (var step : plan.stages) {
            if (ProductionJob.isPending(step, done, running, Set.of())) {
                pending.consider(step, rank(plan, step.stageIndex, true, 0, false));
            }
        }
        return pending;
    }

    @Test void laterIndependentBranchRunsBeforeTheEarlierJoinIsReady() {
        // 1 + 2 -> 3, 3 + 4 -> 7. Stage 4 follows the blocked join in the plan.
        var one = stage(0, 120, true);
        var two = stage(1, 240, true);
        var three = stage(2, 1, false, 0, 1);
        var four = stage(3, 30, true);
        var seven = stage(4, 1, false, 2, 3);
        var plan = ProductionPlan.ok(glass, 1, List.of(one, two, three, four, seven), Map.of(), Map.of(), null);
        boolean[] done = new boolean[5];
        assertSame(two, pending(plan, done, Set.of()).first);
        assertSame(one, pending(plan, done, Set.of(1)).first);
        assertSame(four, pending(plan, done, Set.of(0, 1)).first);
        assertNull(pending(plan, done, Set.of(0, 1, 3)).first);
        done[0] = true;
        assertNull(pending(plan, done, Set.of(1, 3)).first);
        done[1] = true;
        assertSame(three, pending(plan, done, Set.of(3)).first);
        done[2] = true;
        assertNull(pending(plan, done, Set.of(3)).first);
        done[3] = true;
        assertSame(seven, pending(plan, done, Set.of()).first);
        assertFalse(ProductionJob.isPending(seven, done, Set.of(), Set.of(4)));
    }

    private RecipeStep recipe(WorldStation station, int ticks, ItemKey result, ItemKey... inputs) {
        return new RecipeStep("fixture:" + result.registryId, RecipeStep.Kind.GT_MACHINE, station.machineId,
                1, -1, ticks, Arrays.stream(inputs).map(k -> IngredientSpec.consumed(k, 1)).toList(),
                List.of(), false, result, 1, List.of());
    }

    @Test void actualPlanKeepsTheSecondMachineFreeToStartWhileTwoStepsShareTheFirst(@TempDir Path dir) {
        var feet = new BlockPos3(0, 64, 0);
        var grinder = WorldStation.gtMachine(feet.offset(1, 0, 0), "gt.recipe.macerator", "LV", 1, 1, -1);
        var press = WorldStation.gtMachine(feet.offset(2, 0, 0), "gt.recipe.compressor", "LV", 1, 2, -1);
        var assembly = WorldStation.gtMachine(feet.offset(3, 0, 0), "gt.recipe.assembler", "LV", 1, 3, -1);
        var stations = List.of(grinder, press, assembly);
        var one = ItemKey.of("fixture:one");
        var two = ItemKey.of("fixture:two");
        var three = ItemKey.of("fixture:three");
        var four = ItemKey.of("fixture:four");
        var recipes = List.of(recipe(grinder, 200, one, sand), recipe(grinder, 48000, two, sand),
                recipe(assembly, 200, three, one, two), recipe(press, 200, four, sand),
                recipe(assembly, 200, glass, three, four));
        var plan = ProductionPlanner.plan(glass, 1, true, Map.of(sand, 3), stations,
                key -> recipes.stream().filter(r -> r.primaryOutput.equals(key)).toList(), Map.of(), null, feet);
        assertTrue(plan.success, plan.summary);
        assertEquals(5, plan.stages.size());
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var running = new HashMap<Integer, ActiveMachineRun>();
        var done = new boolean[5];
        var dispatch = new MachineDispatch(plan, done, running);
        var slow = pending(plan, done, running.keySet()).first;
        assertEquals(two, slow.recipe.primaryOutput);
        running.put(slow.stageIndex, new ActiveMachineRun(slow, grinder, 0));
        var peer = new ProductionJob.PendingWork();
        for (var stage : plan.stages) {
            if (!ProductionJob.isPending(stage, done, running.keySet(), Set.of())) continue;
            if (dispatch.findMachine(stage, feet, null, stations, access) != null)
                peer.consider(stage, rank(plan, stage.stageIndex, true, 0, false));
        }
        assertEquals(four, peer.first.recipe.primaryOutput);
        running.put(peer.first.stageIndex, new ActiveMachineRun(peer.first, press, 1));
        var waiting = pending(plan, done, running.keySet()).first;
        assertEquals(one, waiting.recipe.primaryOutput);
        assertNull(dispatch.findMachine(waiting, feet, null, stations, access));
        var spare = WorldStation.gtMachine(feet.offset(4, 0, 0), grinder.machineId, "LV", 1, 1, -1);
        assertSame(spare, dispatch.findMachine(waiting, feet, null, List.of(grinder, press, assembly, spare), access));
        running.remove(slow.stageIndex);
        done[slow.stageIndex] = true;
        assertSame(grinder, dispatch.findMachine(waiting, feet, null, stations, access));
        done[waiting.stageIndex] = true;
        assertEquals(three, pending(plan, done, running.keySet()).first.recipe.primaryOutput);
    }

    @Test void workbenchPrerequisiteCompetesWithDirectMachineStarts() {
        var shorter = stage(0, 120, true);
        var prepare = stage(1, 1, false);
        var slow = stage(2, 240, true, 1);
        var plan = ProductionPlan.ok(glass, 1, List.of(shorter, prepare, slow), Map.of(), Map.of(), null);
        var choices = pending(plan, new boolean[3], Set.of());
        assertSame(prepare, choices.first);
        assertSame(shorter, choices.machine);
        assertEquals(48001, choices.criticalTicks());
        assertSame(slow, pending(plan, new boolean[] {false, true, false}, Set.of()).first);
    }

    @Test void combinedChainOutranksAnIndividuallyLongerOperationAndUsesAssignedSpeed() {
        var isolated = stage(0, 180, true);
        var start = stage(1, 120, true);
        var finish = stage(2, 120, true, 1);
        var plan = ProductionPlan.ok(glass, 1, List.of(isolated, start, finish), Map.of(), Map.of(), null);
        var choices = pending(plan, new boolean[3], Set.of());
        assertSame(start, choices.first);
        assertEquals(48000, choices.criticalTicks());
        var reassigned = StagePriority.pending(plan, start, 6000, true, 0, false, 0, 0);
        assertEquals(30000, reassigned.readyTicks());
        assertTrue(rank(plan, 0, true, 0, false).before(reassigned));
    }

    @Test void refillsIncludeTheDownstreamChainAndRespectActualStockAndBackoff() {
        var first = stage(0, 80, true);
        var plan = ProductionPlan.ok(glass, 1, List.of(first, stage(1, 240, true, 0)), Map.of(), Map.of(), null);
        var run = new ActiveMachineRun(first, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(sand, 16);
        assertFalse(ProductionJob.hasTopUpPayload(Map.of(glass, 1), run));
        assertTrue(ProductionJob.hasTopUpPayload(Map.of(sand, 16), run));
        assertEquals(0, StagePriority.refillTicks(plan, run, true, 64 * 200 - 1));
        assertEquals(64000, StagePriority.refillTicks(plan, run, true, 64 * 200));
        run.collectedOutput = 64;
        assertEquals(51200, StagePriority.refillTicks(plan, run, false, 64 * 200));
        run.finishVisit(64 * 200);
        run.emptyCollectVisits++;
        assertTrue(StagePriority.retryingProbe(run, 64 * 200));
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 64 * 200));
        assertEquals(51200, StagePriority.refillTicks(plan, run, false, 64 * 200 + 300));
        run.emptyCollectVisits = 0;
        run.outputBlockedByInventory = true;
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 64 * 200));
        run.outputBlockedByInventory = false;
        run.waitingForCellsVisits++;
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 64 * 200));
        run.waitingForCellsVisits = 0;
        run.remainingItemsToLoad.clear();
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 64 * 200));
    }

    @Test void electrolysisPreparesTheLastRoundWithoutStarvingAReadyPeerOrDrainingReservedCells() {
        var water = ItemKey.fluid("water");
        var oxygen = ItemKey.fluid("oxygen");
        var cell = ItemKey.of("IC2:itemCellEmpty", 1);
        var station = WorldStation.gtMachine(new BlockPos3(0, 64, 0), "gt.recipe.electrolyzer", "LV", 1, 1, -1);
        var recipe = new RecipeStep("electrolysis", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 960,
                List.of(IngredientSpec.consumed(water, 3000)), List.of(), false, oxygen, 1000, List.of());
        var slow = new ProductionPlan.PlannedStage(0, recipe, station, 50, 50000, Map.of(water, 150000), List.of());
        var other = stage(1, 120, true);
        var plan = ProductionPlan.ok(glass, 1, List.of(slow, other), Map.of(), Map.of(), null);
        var run = new ActiveMachineRun(slow, 0);
        run.loadedOnce = true;
        run.confirmFluidInput(station.pos, water, 3000, null);
        run.observeActivity(1, 10);
        var ready = pending(plan, new boolean[2], Set.of(0));
        long priority = StagePriority.refillTicks(plan, run, true, 10);
        assertEquals(48000, priority);
        var visit = new ProductionJob.ReadyVisit(run, priority, false);
        assertFalse(visit.refillBefore(ready, 10), "Start the other machine while oxygen is being made");
        var shortJob = new ProductionJob.PendingWork();
        shortJob.consider(other, StagePriority.pending(plan, other, 60, true, 0, false, 0, 0));
        assertEquals(0, shortJob.criticalTicks());
        assertFalse(visit.refillBefore(shortJob, 10), "A ready short step must not wait for every water delivery");
        assertTrue(visit.refillBefore(new ProductionJob.PendingWork(), 10));
        var reserved = ProductionJob.FluidContainerReservationPolicy.adjustStockFluidForReservedContainers(
                Map.of(cell, 1, water, 1000), Map.of(cell, 1));
        assertFalse(ProductionJob.hasTopUpPayload(reserved, run));
        assertTrue(ProductionJob.hasTopUpPayload(Map.of(water, 3000), run));
        // A full input tank or sufficient confirmed loading should end urgent trips.
        run.lastFluidLoadStoppedByTankFull = true;
        assertEquals(0, StagePriority.refillTicks(plan, run, true, 20));
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 20));
        assertTrue(StagePriority.retryingProbe(run, 20));
        assertFalse(StagePriority.retryingProbe(run, 300));
        run.confirmFluidInput(station.pos, water, 3000, null);
        assertFalse(StagePriority.retryingProbe(run, 30));
        assertEquals(0, StagePriority.refillTicks(plan, run, true, 30));
        run.observeActivity(0, 1920);
        run.collectedOutput = 2000;
        var stopped = new ProductionJob.ReadyVisit(run, StagePriority.refillTicks(plan, run, false, 1920), false);
        assertTrue(stopped.refillBefore(ready, 1920));
        assertEquals(46080, stopped.refillTicks());
        assertEquals(144000, run.remainingFluidsToLoad.get(water));
        assertEquals(2000, run.collectedOutput);
        run.finishVisit(1920);
        assertFalse(run.isReadyForVisit(null, 1924), "Do not immediately reopen the stopped machine");
        assertTrue(run.isReadyForVisit(null, 1925));
        run.emptyCollectVisits++;
        assertEquals(0, StagePriority.refillTicks(plan, run, false, 1925));
        assertTrue(StagePriority.retryingProbe(run, 1925));
        assertEquals(46080, StagePriority.refillTicks(plan, run, false, 2220));
    }

    @Test void aSlowFirstOutputDoesNotPreemptTheNextReadyMachineAtEveryCheck() {
        var station = WorldStation.gtMachine(new BlockPos3(2, 64, 1), "gt.recipe.compressor", "LV", 1, 1, -1);
        var recipe = new RecipeStep("solid", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 600,
                List.of(IngredientSpec.consumed(sand, 1)), List.of(), false, glass, 1, List.of());
        var work = new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(sand, 1), List.of());
        var run = new ActiveMachineRun(work, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.finishVisit(10);
        run.observeActivity(0, 10);
        assertTrue(run.prioritizeOutputVisit(100));
        assertTrue(StagePriority.retryingProbe(run, 100));
        assertFalse(StagePriority.retryingProbe(run, 310));
        run.observeActivity(0, 610);
        assertFalse(StagePriority.retryingProbe(run, 610));
        run.finishVisit(610);
        run.emptyCollectVisits = 1;
        assertTrue(StagePriority.retryingProbe(run, 610));
        run.collectedOutput = 1;
        assertFalse(StagePriority.retryingProbe(run, 610), "Once received, release the station and its ports promptly");
    }

    @Test void fortyMinutesOfReadyWorkBeatsAnEarlierShallowerTwentyMinuteStage() {
        var plan = ProductionPlan.ok(glass, 240, List.of(stage(0, 120, true),
                stage(1, 1, false), stage(2, 240, true, 1)), Map.of(), Map.of(), null);
        var first = rank(plan, 0, true, 0, false);
        var longest = rank(plan, 2, true, 0, false);
        assertEquals(48000, longest.readyTicks());
        assertTrue(longest.before(first));
        assertFalse(first.before(longest));
        assertTrue(first.before(rank(plan, 2, false, 0, false)), "Load the ready machine while waiting for stock");
        assertFalse(longest.before(rank(plan, 0, true, -1, false)), "Return buckets without overflowing the bag");
        assertFalse(longest.before(rank(plan, 0, true, 0, true)), "Retain required fluid cell bootstrap");
    }

    @Test void beforeTheSlowMachineCanStartPrepareItsInputsFirst() {
        var plan = ProductionPlan.ok(glass, 1, List.of(stage(0, 1, false), stage(1, 1, false),
                stage(2, 1, false, 1), stage(3, 240, true, 2), stage(4, 1, false, 3, 0)), Map.of(), Map.of(), null);
        assertEquals(48000, plan.downstreamMachineTicks(1));
        assertEquals(48000, plan.downstreamMachineTicks(2));
        assertEquals(0, plan.downstreamMachineTicks(0));
        assertTrue(rank(plan, 1, true, 0, false).before(rank(plan, 0, true, 0, false)));
    }

    @Test void refillPriorityDiscountsFinishedWorkAndParallelControllersWithoutOverflow() {
        var step = stage(0, 240, true);
        assertEquals(18000, StagePriority.remainingTicks(ProductionTimeline.duration(step, step.station, 2), 240, 60));
        var odd = stage(0, 3, true);
        assertEquals(400, StagePriority.remainingTicks(ProductionTimeline.duration(odd, odd.station, 2), 3, 0));
        assertEquals(0, StagePriority.remainingTicks(48000, 240, 240));
        assertEquals(Integer.MAX_VALUE, StagePriority.remainingTicks(Integer.MAX_VALUE, Integer.MAX_VALUE, 0));
        assertEquals(Long.MAX_VALUE, StagePriority.remainingTicks(Long.MAX_VALUE, Integer.MAX_VALUE, 0));
        assertEquals(1L << 62, StagePriority.remainingTicks(Long.MAX_VALUE, 2, 1));
        assertEquals(1, StagePriority.remainingTicks(2, 7, 6));
    }

    @Test void checkTheLoadedStackBeforeTheFullOrderEvenWhileFuelContinuesBurning() {
        var run = new ActiveMachineRun(stage(0, 240, true), 0);
        assertFalse(run.furnaceWaveDue(48000));
        run.loadedOnce = true;
        run.lastVisitTick = 30;
        run.remainingItemsToLoad.put(sand, 176);
        assertFalse(run.furnaceWaveDue(30 + 64 * 200 - 1));
        assertTrue(run.furnaceWaveDue(30 + 64 * 200));
        assertEquals(0, run.collectedOutput, "A due visit is never a production receipt");
        run.collectedOutput = 192;
        run.remainingItemsToLoad.clear();
        run.lastVisitTick = 40000;
        assertFalse(run.furnaceWaveDue(40000 + 48 * 200 - 1));
        assertTrue(run.furnaceWaveDue(40000 + 48 * 200));
        run.collectedOutput = 240;
        assertFalse(run.furnaceWaveDue(80000));
    }
}
