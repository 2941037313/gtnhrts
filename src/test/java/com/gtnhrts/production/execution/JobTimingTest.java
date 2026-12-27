package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JobTimingTest {
    @Test void aReceiptAfterActivityRefreshesTheSameTickWithoutAdvancingAStoppedMachine() {
        var part = ItemKey.of("test:glass");
        var recipe = new RecipeStep("melt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(), List.of(), false, part, 1, List.of());
        var furnace = WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0));
        var stage = new ProductionPlan.PlannedStage(0, recipe, furnace, 4, 4, Map.of(), List.of());
        var plan = ProductionPlan.ok(part, 4, List.of(stage), Map.of(), Map.of(), null);
        var clock = new JobTiming(1);
        clock.observe(0, 10, furnace, 1, 1, 0);
        var before = clock.snapshot(plan, 10);
        assertEquals(799, before.remainingTicks());
        clock.received(0, 1);
        var receipt = clock.snapshot(plan, 10);
        assertEquals(1, receipt.step(0).received());
        assertEquals(25, receipt.step(0).percent());
        assertEquals(600, receipt.remainingTicks());
        assertSame(receipt, clock.snapshot(plan, 10));
        clock.observe(0, 11, furnace, 0, 1, 1);
        assertEquals(600, clock.snapshot(plan, 11).remainingTicks());
        clock.received(0, 4);
        assertEquals(99, clock.snapshot(plan, 11).step(0).percent());
        clock.finish(0, 11);
        assertEquals(100, clock.snapshot(plan, 11).step(0).percent());
    }

    @Test void noProgressOnPauseOrDuringFetchAndPartialCraftReceiptsApplyToAnyStep() {
        var part = ItemKey.of("test:part");
        var recipe = new RecipeStep("craft", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 2,
                List.of(), List.of(), false, part, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 16, 16, Map.of(), List.of());
        var plan = ProductionPlan.ok(part, 16, List.of(stage), Map.of(), Map.of(), null);
        var clock = new JobTiming(1);
        clock.begin(-1, 2);
        assertEquals(ProductionTimeline.State.PENDING, clock.snapshot(plan, 10).step(0).state());
        clock.begin(0, 10);
        clock.begin(0, 42);
        var paused = clock.snapshot(plan, 64);
        assertEquals(54, paused.step(0).elapsed());
        assertEquals(0, paused.step(0).percent());
        assertSame(paused, clock.snapshot(plan, 64));
        clock.received(0, 8);
        clock.received(0, 2);
        var next = clock.snapshot(plan, 64);
        assertEquals(50, next.step(0).percent());
        assertEquals(16, next.remainingTicks());
        assertEquals(0, paused.step(0).percent());
        clock.finish(0, 78);
        assertEquals(68, clock.snapshot(plan, 100).step(0).elapsed());
        assertEquals(0, clock.snapshot(plan, 100).remainingTicks());
    }
}
