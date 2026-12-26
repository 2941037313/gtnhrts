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

    private StagePriority rank(ProductionPlan plan, int index, boolean carried, int bucket, boolean supply) {
        var step = plan.stages.get(index);
        return StagePriority.pending(plan, step, step.estimatedDurationTicks(), carried, bucket, supply,
                plan.dependencyLayer(index), index * 10000);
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
        assertEquals(18000, StagePriority.remainingTicks(48000, 2, 240, 60));
        assertEquals(0, StagePriority.remainingTicks(48000, 1, 240, 240));
        assertEquals(Integer.MAX_VALUE, StagePriority.remainingTicks(Integer.MAX_VALUE, 1, Integer.MAX_VALUE, 0));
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
