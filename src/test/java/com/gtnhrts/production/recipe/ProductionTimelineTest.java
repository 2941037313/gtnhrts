package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ProductionTimelineTest {
    private final ItemKey part = ItemKey.of("test:part");
    private final WorldStation first = machine(1, 1), second = machine(2, 1);

    private WorldStation machine(int x, int tier) {
        return WorldStation.gtMachine(new BlockPos3(x, 64, 0), "gt.recipe.macerator", "Mill", tier, 1, -1);
    }

    private ProductionPlan.PlannedStage step(int i, WorldStation station, int ticks, Integer... deps) {
        var recipe = new RecipeStep("part" + i, station == null ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.GT_MACHINE,
                station == null ? "workbench" : station.machineId, 1, -1, ticks,
                List.of(), List.of(), false, part, 10, List.of());
        return new ProductionPlan.PlannedStage(i, recipe, station, 1, 10, Map.of(), List.of(), Set.of(deps));
    }

    private ProductionPlan order(ProductionPlan.PlannedStage... stages) {
        return ProductionPlan.ok(part, 10, List.of(stages), Map.of(), Map.of(), null);
    }

    @Test void choosesTheLimitingStepOnTheLongestChainRatherThanAnUnrelatedSlowerStep() {
        var plan = order(step(0, first, 120), step(1, second, 180), step(2, first, 100, 0),
                step(3, null, 10, 1, 2));
        assertSame(plan.timeline(), plan.timeline());
        assertEquals(230, plan.timeline().remainingTicks());
        assertEquals(0, plan.timeline().bottleneck());
        assertEquals(ProductionTimeline.State.PENDING, plan.timeline().step(0).state());
        var busy = new ProductionTimeline(plan, i -> switch (i) {
            case 0 -> new ProductionTimeline.Observation(true, 125, 105, 10, first, 1);
            case 1 -> new ProductionTimeline.Observation(false, 98, 90, 3, second, 1);
            default -> null;
        });
        assertEquals(110, busy.remainingTicks());
        assertEquals(2, busy.bottleneck());
        assertEquals(50, busy.step(1).percent());
        assertTrue(busy.step(1).estimated());
        assertEquals(98, busy.step(1).elapsed());
        assertEquals(100, busy.step(0).percent());
        assertEquals(230, plan.timeline().remainingTicks());
    }

    @Test void onePhysicalMachineAndOnePlayerEachProcessSerially() {
        var plan = order(step(0, first, 400), step(1, machine(1, 1), 200),
                step(2, null, 70, 0, 1), step(3, null, 10, 0, 1));
        assertEquals(680, plan.timeline().remainingTicks());
        var reassigned = new ProductionTimeline(plan, i -> i != 1 ? null :
                new ProductionTimeline.Observation(false, 120, 25, 5, machine(3, 2), 1));
        assertEquals(480, reassigned.remainingTicks());
        assertEquals(100, reassigned.step(1).duration());
        assertEquals(50, reassigned.step(1).remaining());
        assertFalse(reassigned.step(1).estimated());
    }

    @Test void aFullWorkbenchGridCountsAsOneFillAndPickupForTheBottleneck() {
        var item = ItemKey.of("test:input");
        var unit = new IngredientSpec(List.of(item), 1, false, false, -1, "");
        var grid = java.util.Collections.nCopies(9, unit);
        var recipe = new RecipeStep("craft:grid", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, grid, grid, true, part, 1, List.of());
        var full = new ProductionPlan.PlannedStage(1, recipe, null, 64, 64, Map.of(item, 576),
                List.of(), Set.of(0));
        var last = new ProductionPlan.PlannedStage(2, recipe, null, 1, 1, Map.of(item, 9),
                List.of(), Set.of(0));
        var schedule = order(step(0, first, 50), full, last).timeline();
        assertEquals(110, schedule.remainingTicks());
        assertEquals(30, schedule.step(1).duration());
        assertEquals(schedule.step(1).duration(), schedule.step(2).duration());
        assertEquals(0, schedule.bottleneck());
    }

    @Test void anIdleMachineCanWorkWhileAnEarlierJobStillNeedsMaterials() {
        var plan = order(step(0, first, 140), step(1, second, 90, 0), step(2, second, 120));
        assertEquals(230, plan.timeline().remainingTicks());
        assertEquals(0, plan.timeline().bottleneck());
    }

    @Test void evenOverdueWorkNeverReportsCompletionBeforeAReceipt() {
        var plan = order(step(0, first, 20));
        var pending = new ProductionTimeline(plan, i -> new ProductionTimeline.Observation(false, 400, 340, 9, first, 1));
        assertEquals(ProductionTimeline.State.ACTIVE, pending.step(0).state());
        assertEquals(99, pending.step(0).percent());
        assertTrue(pending.overdue());
        assertTrue(pending.remainingTicks() > 0);
        var done = new ProductionTimeline(plan, i -> new ProductionTimeline.Observation(true, 501, 340, 10, first, 1));
        assertEquals(0, done.remainingTicks());
        assertEquals(-1, done.bottleneck());
        assertEquals(-1, order().timeline().bottleneck());
    }

    @Test void veryLargeOrdersDoNotWrapOrCollapseToTheIntegerTickLimit() {
        assertEquals(3L * Integer.MAX_VALUE, order(step(0, first, Integer.MAX_VALUE),
                step(1, first, Integer.MAX_VALUE), step(2, first, Integer.MAX_VALUE)).timeline().remainingTicks());
        assertEquals(Long.MAX_VALUE, ProductionTimeline.add(Long.MAX_VALUE - 42, 65));
    }
}
