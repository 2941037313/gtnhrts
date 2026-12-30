package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.RecipeStep;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderTimingTest {
    @Test void queueShowsHopperMachineEvenIfBoxIsAssembledFirst() {
        var box = ItemKey.of("minecraft:chest");
        var hopper = ItemKey.of("minecraft:hopper");
        var first = new RecipeStep("box", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler", 1, -1,
                16, List.of(), List.of(), false, box, 1, List.of());
        var last = new RecipeStep("hopper", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1,
                1, List.of(), List.of(), false, hopper, 1, List.of());
        var stages = List.of(new ProductionPlan.PlannedStage(0, first, null, 1, 1, Map.of(), List.of()),
                new ProductionPlan.PlannedStage(1, last, null, 1, 1, Map.of(box, 1), List.of()));
        var plan = ProductionPlan.ok(hopper, 1, stages, Map.of(), Map.of(), null);
        assertEquals(OrderTiming.machine(stages.get(1)), OrderTiming.productMachine(plan));
        assertNotEquals(OrderTiming.machine(stages.get(0)), OrderTiming.productMachine(plan));
    }

    @Test void groupByLiveStateWithoutLosingTheOriginalStepNumbers() {
        var part = new ItemKey("demo:oxygen", 0, "Oxygen", Set.of());
        var recipe = new RecipeStep("air", RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer", 1, -1,
                48000, List.of(), List.of(), false, part, 100, List.of());
        var stages = java.util.stream.IntStream.range(0, 5).mapToObj(i ->
                new ProductionPlan.PlannedStage(i, recipe, null, 1, 100, Map.of(), List.of())).toList();
        var plan = ProductionPlan.ok(part, 500, stages, Map.of(), Map.of(), null);
        var time = new ProductionTimeline(plan, i -> switch (i) {
            case 0 -> new ProductionTimeline.Observation(true, 48050, 48000, 100, null, 1);
            case 2, 4 -> new ProductionTimeline.Observation(false, 200, 120, 30, null, 1);
            default -> null;
        });
        assertEquals(2, time.activeCount());
        assertEquals(2, time.pendingCount());
        assertEquals(1, time.doneCount());
        assertArrayEquals(new int[]{2, 4, 1, 3, 0}, OrderTiming.displayOrder(time));
        assertEquals(32, time.workPercent());
        assertTrue(OrderTiming.summary(plan, time, true).contains("32%"));
        assertTrue(OrderTiming.bottleneck(plan, time).contains("Oxygen"));
        assertTrue(OrderTiming.bottleneck(plan, time).contains("40:00"));
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, OrderTiming.displayOrder(plan.timeline()));
    }

    @Test void noFalseZeroSecondEstimateForAnUnverifiedOrOverduePlan() {
        var part = ItemKey.of("test:part");
        var missing = new ProductionPlan.MissingRequirement(part, 3, "Out of stock");
        var plan = ProductionPlan.fail(part, 3, Map.of(), List.of(missing), null, "");
        assertFalse(OrderTiming.awaitingEstimate(plan).contains("0:00"));
        assertNotEquals(OrderTiming.awaitingEstimate(plan), OrderTiming.awaitingEstimate(null));
        assertNotEquals(OrderTiming.awaitingEstimate(plan), OrderTiming.awaitingEstimate(
                ProductionPlan.fail(part, 3, Map.of(), List.of(), null, "")));
        var step = new RecipeStep("air", RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer", 1, -1,
                120, List.of(), List.of(), false, part, 20, List.of());
        var stage = new ProductionPlan.PlannedStage(0, step, null, 1, 20, Map.of(), List.of());
        var ready = ProductionPlan.ok(part, 20, List.of(stage), Map.of(), Map.of(), null);
        assertEquals("≈0:06", OrderTiming.compact(ready.timeline()));
        var late = new ProductionTimeline(ready, i -> new ProductionTimeline.Observation(false, 150, 140, 0, null, 1));
        assertEquals(OrderTiming.estimate(late, true), OrderTiming.compact(late));
        assertEquals(99, late.workPercent());
    }

    @Test void clockRoundsRemainingUpAndElapsedDown() {
        assertEquals("0:00", OrderTiming.duration(0));
        assertEquals("0:01", OrderTiming.duration(1));
        assertEquals("1:00", OrderTiming.duration(1199));
        assertEquals("1:01:01", OrderTiming.duration(73220));
        assertFalse(OrderTiming.duration(Long.MAX_VALUE).contains("-"));
        var step = new ProductionTimeline.Step(ProductionTimeline.State.ACTIVE, 21, 1201, 1180, 1, true, 0);
        assertEquals("0:01 / 1:01", OrderTiming.times(step));
        assertTrue(OrderTiming.status(step).contains("~1%"));
        assertEquals("≥0:08", OrderTiming.queue(160, true, true));
        assertFalse(OrderTiming.queue(0, true, false).contains("0:00"));
    }
}
