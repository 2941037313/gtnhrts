package com.gtnhrts.production.execution;

import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.DispatchIntent;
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

class SteamMachineWaitTest {
    private static final String MILL = "gt.recipe.macerator", PRESS = "gt.recipe.compressor";
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");

    private static ActiveMachineRun machine(String map, String power, int batches) {
        boolean press = PRESS.equals(map);
        int input = press ? 9 : 1;
        var recipe = new RecipeStep(map, RecipeStep.Kind.GT_MACHINE, map, 1, -1, press ? 112 : 56,
                List.of(IngredientSpec.consumed(IRON, input)), List.of(), false,
                ItemKey.of(press ? "minecraft:iron_block" : "test:iron_dust"), 1, List.of());
        var station = WorldStation.gtMachine(new BlockPos3(5, 65, 0), map, "Machine", 1, 106, -1);
        if (power != null) station = station.withExtraTag(power);
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, batches, batches,
                Map.of(IRON, input * batches), List.of());
        return new ActiveMachineRun(stage, 0);
    }

    private static void start(ActiveMachineRun run, int itemsRemaining, long tick) {
        run.remainingItemsToLoad.put(IRON, itemsRemaining);
        run.loadedOnce = true;
        run.finishVisit(tick);
        run.observeActivity(1, tick);
    }

    @Test void bronzeMillsAndPressesWaitForTheActualBatchAndHaveAStaleSignalDeadline() {
        for (var map : List.of(MILL, PRESS)) {
            var run = machine(map, "gt:steam_bronze", map.equals(MILL) ? 4 : 2);
            assertTrue(run.isSteamProcess());
            assertEquals(448, run.estimatedAssignedDurationTicks());
            start(run, 0, 200);
            assertEquals(448, run.estimateRemainingTicks(200));
            assertFalse(run.prioritizeOutputVisit(501));
            assertFalse(run.prioritizeOutputVisit(648));
            assertTrue(run.prioritizeOutputVisit(708));
            run.observeActivity(0, 610);
            assertEquals(5, run.ticksToOutputCheck(610));
            run.observeActivity(1, 612);
            assertFalse(run.prioritizeOutputVisit(615));
            run.observeActivity(0, 620);
            assertFalse(run.prioritizeOutputVisit(624));
            assertTrue(run.prioritizeOutputVisit(625));
        }
    }

    @Test void pressureSteelUsesBaseTimeAndElectricMachinesKeepTheirPeriodicChecks() {
        var steel = machine(MILL, "gt:steam_hp", 10);
        var electric = machine(MILL, null, 10);
        start(steel, 0, 1);
        start(electric, 0, 1);
        assertTrue(steel.isSteamProcess());
        assertEquals(560, steel.estimateRemainingTicks(1));
        assertFalse(steel.prioritizeOutputVisit(301));
        assertFalse(electric.isSteamProcess());
        assertTrue(electric.prioritizeOutputVisit(301));
    }

    @Test void onlyTheLoadedWaveCountsAndCollectedItemsDoNotRunTwice() {
        var run = machine(PRESS, "gt:steam_bronze", 9);
        start(run, 18, 100);
        assertEquals(7 * 224, run.estimateRemainingTicks(100));
        run.collectedOutput = 7;
        start(run, 0, 1800);
        assertEquals(2 * 224, run.estimateRemainingTicks(1800));
        assertEquals(0, run.estimateRemainingTicks(2248));
        assertTrue(run.prioritizeOutputVisit(2308));
    }

    @Test void liveSchedulerRanksDueCompressorRefillAgainstAnotherReadyMachine() {
        var run = machine(PRESS, "gt:steam_bronze", 12);
        start(run, 45, 100);
        long due = 100 + 7 * 224 - 80;
        var mill = machine(MILL, "gt:steam_bronze", 1);
        var otherStation = WorldStation.gtMachine(new BlockPos3(6, 65, 0), MILL, "Mill", 1, 106, -1);
        var other = new ProductionPlan.PlannedStage(1, mill.stage.recipe, otherStation, 1, 1, Map.of(IRON, 1), List.of());
        var plan = ProductionPlan.ok(run.stage.recipe.primaryOutput, 12, List.of(run.stage, other), Map.of(), Map.of(), null);
        long refill = StagePriority.refillTicks(plan, run, true, due);
        var visit = new SchedulingSnapshot.RunningMachineView(0, run.stage, run.assignedStation, run.assignedStation.pos,
                true, false, true, false, false, false, false, run.refillWaveDue(due),
                run.observedActiveControllers(), due, due + 80, refill, false, true, 0, 0);
        for (long critical : new long[] {240, 4000}) {
            var pending = new SchedulingSnapshot.PendingStageView(1, other, true, true, otherStation,
                    1, true, false, true, false, "", Map.of(), 112, critical, 112, 0, 0, false, 0, 0, false);
            var snapshot = new SchedulingSnapshot(plan, due, new BlockPos3(4, 65, 0), 20, 1, 8, false, false,
                    0, 0, null, -1, -1, null, false, Map.of(IRON, 46), Map.of(IRON, 46), Map.of(),
                    List.of(visit), List.of(pending));
            var intent = assertInstanceOf(DispatchIntent.VisitMachine.class, new HeuristicJobScheduler().decide(snapshot));
            assertEquals(critical < refill ? DispatchIntent.VisitMode.REFILL : DispatchIntent.VisitMode.LOAD, intent.mode());
            assertEquals(critical < refill ? 0 : 1, intent.stageIndex());
        }
    }

    @Test void bringTheNextStackWhileTheLastCompressorRoundIsRunning() {
        var run = machine(PRESS, "gt:steam_bronze", 12);
        start(run, 45, 100);
        long pickup = 100 + 7 * 224 - 80;
        var stage = run.stage;
        var plan = ProductionPlan.ok(stage.recipe.primaryOutput, 12, List.of(stage), Map.of(), Map.of(), null);
        assertFalse(run.solidRefillDue(pickup - 1));
        assertTrue(run.solidRefillDue(pickup));
        assertEquals(0, StagePriority.refillTicks(plan, run, true, pickup - 1));
        long priority = StagePriority.refillTicks(plan, run, true, pickup);
        assertEquals(12 * 224, priority);
        assertFalse(ProductionJob.hasTopUpPayload(Map.of(), run));
        assertTrue(ProductionJob.hasTopUpPayload(Map.of(IRON, 45), run));
        var choice = new ProductionJob.ReadyVisit(run, priority, false);
        var other = new ProductionJob.PendingWork();
        other.consider(stage, StagePriority.pending(plan, stage, 240, true, 0, false, 0, 0));
        assertTrue(choice.refillBefore(other, pickup));
        other.consider(stage, StagePriority.pending(plan, stage, 4000, true, 0, false, 0, 0));
        assertFalse(choice.refillBefore(other, pickup));
        run.outputBlockedByInventory = true;
        assertFalse(run.solidRefillDue(pickup));
        run.outputBlockedByInventory = false;
        run.finishVisit(pickup + 10);
        assertFalse(run.solidRefillDue(10000), "A failed refill must not cause repeated visits");
        run.collectedOutput = 7;
        start(run, 0, 2100);
        assertEquals(5 * 224, run.estimateRemainingTicks(2100));
        assertFalse(run.solidRefillDue(10000));
    }

    @Test void runningTopUpsKeepProgressAcrossThreeStacksWithoutMovingTheDeadlineLater() {
        var run = machine(PRESS, "gt:steam_bronze", 18);
        long firstEnd = 100 + 7 * 224;
        start(run, 98, 100);
        run.collectedOutput = 6;
        start(run, 35, firstEnd - 60);
        long nextEnd = firstEnd + 7 * 224;
        assertEquals(60 + 7 * 224, run.estimateRemainingTicks(firstEnd - 60));
        assertFalse(run.solidRefillDue(nextEnd - 81));
        assertTrue(run.solidRefillDue(nextEnd - 80));
        run.collectedOutput = 13;
        start(run, 0, nextEnd - 60);
        assertEquals(60 + 4 * 224, run.estimateRemainingTicks(nextEnd - 60));
        assertFalse(run.solidRefillDue(Long.MAX_VALUE));
    }

    @Test void aStoppedControllerOrAnUnexpectedOutputCountGetsAFreshEstimate() {
        for (boolean stopped : new boolean[]{false, true}) {
            var run = machine(PRESS, "gt:steam_bronze", 18);
            start(run, 98, 100);
            run.collectedOutput = stopped ? 6 : 4;
            if (stopped) run.observeActivity(0, 1500);
            start(run, 35, 1600);
            assertEquals((14 - run.collectedOutput) * 224, run.estimateRemainingTicks(1600));
        }
    }

    @Test void anEarlierInspectionKeepsTheOriginalDeliveryTimeButAFailedDeliveryDisarmsIt() {
        var run = machine(PRESS, null, 12);
        start(run, 45, 10);
        long pickup = 10 + 7 * 112 - 80;
        run.collectedOutput = 2;
        run.finishVisit(310);
        assertFalse(run.solidRefillDue(pickup - 1));
        assertTrue(run.solidRefillDue(pickup));
        run.finishVisit(pickup);
        assertFalse(run.solidRefillDue(10000));
    }

    @Test void onlyAConfirmedLongSolidWaveRequestsAnEarlyDelivery() {
        var small = machine(MILL, "gt:steam_hp", 80);
        start(small, 79, 10);
        assertFalse(small.solidRefillDue(9999));
        var electric = machine(PRESS, null, 12);
        start(electric, 45, 10);
        assertTrue(electric.solidRefillDue(10 + 7 * 112 - 80));
        electric.emptyCollectVisits++;
        assertFalse(electric.solidRefillDue(10000));
        var complete = machine(PRESS, "gt:steam_bronze", 2);
        start(complete, 0, 0);
        assertFalse(complete.solidRefillDue(10000));
    }

    @Test void steamForgeHammerAvoids15SecondPollingAndPreEmptiesBefore64OutputSlotSaturates() {
        var recipe = new RecipeStep("gt.recipe.hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 16,
                List.of(IngredientSpec.consumed(IRON, 3)), List.of(), false,
                ItemKey.of("test:wrought_ingot"), 2, List.of());
        var station = WorldStation.gtMachine(new BlockPos3(5, 65, 0), "gt.recipe.hammer",
                "Bronze Forge Hammer", 1, 102, -1).withExtraTag("gt:steam_bronze");
        // 128 批 * 2 = 256 个产出 > 64 单槽上限；青铜蒸汽每批耗时 16 * 2 = 32 tick；32 批 (64 个) 耗时 1024 tick
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 128, 256,
                Map.of(IRON, 384), List.of());
        var run = new ActiveMachineRun(stage, 0);

        assertTrue(run.isSteamProcess());
        start(run, 0, 100);
        assertTrue(run.willSaturateOutputSlot());
        // 15 秒 (300 tick) 时绝不盲目重开 GUI 轮询
        assertFalse(run.prioritizeOutputVisit(400));
        // 满 64 格时刻为 100 + 1024 = 1124，提前 12 tick（1112）准时触发预掏空
        assertFalse(run.prioritizeOutputVisit(1111));
        assertTrue(run.prioritizeOutputVisit(1112));
    }
}
