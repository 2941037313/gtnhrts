package com.gtnhrts.production.execution;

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
