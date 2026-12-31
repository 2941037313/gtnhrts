package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class ProductionPipelineTest {
    private static final ItemKey ORE = ItemKey.of("test:ore");
    private static final ItemKey GAS = ItemKey.fluid("titaniumtetrachloride");
    private static final ItemKey MG = ItemKey.of("test:magnesium");
    private static final ItemKey SALT = ItemKey.of("test:chloride");
    private static final ItemKey HOT = ItemKey.of("test:hot");
    private static final ItemKey COLD = ItemKey.of("test:cold");
    private static final BlockPos3 HERE = new BlockPos3(0, 64, 0);

    private static PlannedStage step(int id, int batches, int ticks, Map<ItemKey, Integer> unit,
                                     ItemKey output, int count, Set<Integer> deps) {
        var machine = "gt.recipe.step" + id;
        var recipe = new RecipeStep(machine, RecipeStep.Kind.GT_MACHINE, machine, 1, -1, ticks,
                unit.entrySet().stream().map(e -> consumed(e.getKey(), e.getValue())).toList(), null, false,
                output, count, output.equals(HOT) ? List.of(new RecipeStep.ItemAmount(SALT, 6)) : List.of());
        var pos = HERE.offset(id * 6, 0, 0);
        var station = WorldStation.gtMultiblock(pos, machine, machine, 1, 1001 + id, 0, false, List.of(),
                List.of(pos.offset(0, 0, 1)), List.of(pos.offset(0, 0, 2)),
                List.of(pos.offset(0, 0, 3)), List.of(pos.offset(0, 0, 4)));
        var total = new java.util.LinkedHashMap<ItemKey, Integer>();
        unit.forEach((key, n) -> total.put(key, n * batches));
        return new PlannedStage(id, recipe, station, batches, count * batches, total, List.of(), deps);
    }

    private static ProductionPlan order(PlannedStage... steps) {
        var last = steps[steps.length - 1];
        return ProductionPlan.ok(last.recipe.primaryOutput, last.expectedOutputCount,
                List.of(steps), Map.of(), Map.of(), null);
    }

    private static ActiveMachineRun running(PlannedStage stage) {
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.clear();
        run.remainingFluidsToLoad.clear();
        run.loadedOnce = true;
        run.observeActivity(1, 0);
        run.finishVisit(0);
        run.pickup.sample(run, 20, System.currentTimeMillis());
        return run;
    }

    @Test void sixHundredFortyIngotsCanFlowWithoutReopeningTheProducerForEachSlice() {
        var original = order(step(0, 640, 80, Map.of(ORE, 3), GAS, 1000, Set.of()),
                step(1, 640, 800, Map.of(GAS, 1000, MG, 2), HOT, 1, Set.of(0)),
                step(2, 640, 144, Map.of(HOT, 1), COLD, 1, Set.of(1)));
        var pipeline = new ProductionPipeline();
        var plan = pipeline.prepare(original);
        assertEquals(3, original.stages.size());
        assertEquals(640, plan.targetCount);
        var feeds = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(GAS)).toList();
        var heat = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(HOT)).toList();
        var cool = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(COLD)).toList();
        assertEquals(1, feeds.size());
        assertTrue(heat.size() > 1 && cool.size() > 1);
        assertEquals(640000, heat.stream().mapToInt(s -> s.consumedInputs.get(GAS)).sum());
        assertEquals(1280, heat.stream().mapToInt(s -> s.consumedInputs.get(MG)).sum());
        assertEquals(3840, heat.stream().mapToInt(s -> s.actualExtraOutputs().get(0).count).sum());
        assertEquals(640, cool.stream().mapToInt(s -> s.consumedInputs.get(HOT)).sum());
        assertEquals(640, cool.stream().mapToInt(s -> s.expectedOutputCount).sum());
        var source = running(feeds.get(0));
        var completed = new boolean[plan.stages.size()];
        int cumulative = 0;
        for (var furnace : heat) {
            cumulative += furnace.consumedInputs.get(GAS);
            source.collectedOutput = cumulative - 1;
            assertFalse(pipeline.ready(furnace, completed, Map.of(0, source)));
            source.collectedOutput++;
            assertTrue(pipeline.ready(furnace, completed, Map.of(0, source)));
        }
        assertTrue(cool.get(0).dependsOn.size() < heat.size());
        assertEquals(plan.stages.size(), new ProductionJob(original).getPlan().stages.size());
    }

    @Test void manualDeliveryUnlocksOneLoadOnlyAndEstimatesNeverUnlockIt() {
        var original = order(step(0, 64, 800, Map.of(MG, 2, GAS, 1000), HOT, 1, Set.of()),
                step(1, 64, 144, Map.of(HOT, 1), COLD, 1, Set.of(0)));
        var pipeline = new ProductionPipeline();
        var plan = pipeline.prepare(original);
        var source = running(plan.stages.get(0));
        var active = Map.of(0, source);
        var completed = new boolean[plan.stages.size()];
        var first = plan.stages.get(1);
        assertEquals(10, first.batches);
        assertEquals(4, plan.stages.get(plan.stages.size() - 1).batches);
        pipeline.schedule(plan, completed, active, HERE, 20);
        assertEquals(8000, source.pickup.due());
        assertFalse(pipeline.ready(first, completed, active));
        var receipts = new PausedReceipts();
        receipts.begin(active.values(), key -> 0);
        receipts.observe(key -> key.equals(HOT) ? 10 : 0, (r, k, n) -> {});
        receipts.observe(key -> key.equals(HOT) ? 10 : 0, (r, k, n) -> fail("double counted"));
        assertEquals(10, source.collectedOutput);
        assertTrue(pipeline.ready(first, completed, active));
        assertFalse(pipeline.ready(plan.stages.get(2), completed, active));
        completed[0] = true;
        assertTrue(pipeline.ready(plan.stages.get(2), completed, Map.of()));
    }

    @Test void twoSourcesMustBothDeliverEnoughAndTripsWaitForTheSlowerOne() {
        var plan = order(step(0, 64, 50, Map.of(ORE, 1), MG, 1, Set.of()),
                step(1, 64, 100, Map.of(ORE, 1), GAS, 1000, Set.of()),
                step(2, 64, 200, Map.of(MG, 1, GAS, 1000), COLD, 1, Set.of(0, 1)));
        var pipeline = new ProductionPipeline();
        plan = pipeline.prepare(plan);
        var fast = running(plan.stages.get(0));
        var slow = running(plan.stages.get(1));
        var active = Map.of(0, fast, 1, slow);
        var completed = new boolean[plan.stages.size()];
        var first = plan.stages.get(2);
        pipeline.schedule(plan, completed, active, HERE, 20);
        assertEquals(first.batches * 100L, fast.pickup.due());
        assertEquals("DELIVERY", fast.pickup.reason());
        fast.collectedOutput = first.batches;
        slow.collectedOutput = first.batches * 1000 - 1;
        assertFalse(pipeline.ready(first, completed, active));
        slow.collectedOutput++;
        assertTrue(pipeline.ready(first, completed, active));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void oddLotsCanSupplyPairsButCannotPayForTheSamePairTwice(boolean smallFirst) {
        // Explicitly exercise both legal producer orders. Set.of has no iteration order.
        var orderOfLots = new java.util.LinkedHashSet<>(smallFirst ? List.of(0, 1) : List.of(1, 0));
        var original = order(step(0, 15, 200, Map.of(ORE, 1), MG, 1, Set.of()),
                step(1, 45, 200, Map.of(ORE, 1), MG, 1, Set.of()),
                step(2, 30, 100, Map.of(MG, 2), COLD, 1, orderOfLots));
        var pipeline = new ProductionPipeline();
        var plan = pipeline.prepare(original);
        var first = plan.stages.get(2);
        var second = plan.stages.get(3);
        var completed = new boolean[plan.stages.size()];
        var a = running(plan.stages.get(0));
        var b = running(plan.stages.get(1));
        var active = Map.of(0, a, 1, b);
        assertEquals(smallFirst ? Set.of(0, 1) : Set.of(1), first.dependsOn);
        assertEquals(smallFirst ? Set.of(1) : Set.of(0, 1), second.dependsOn);
        a.collectedOutput = smallFirst ? 15 : 0;
        b.collectedOutput = first.batches * 2 - a.collectedOutput - 1;
        assertFalse(pipeline.ready(first, completed, active));
        b.collectedOutput++;
        assertTrue(pipeline.ready(first, completed, active));
        completed[2] = true;
        assertFalse(pipeline.ready(second, completed, active));
        a.collectedOutput = 15;
        b.collectedOutput = 44;
        assertFalse(pipeline.ready(second, completed, active));
        b.collectedOutput++;
        assertTrue(pipeline.ready(second, completed, active));
        assertEquals(60, first.consumedInputs.get(MG) + second.consumedInputs.get(MG));
    }

    @Test void chancedProducerKeepsItsCatalystAndOnlyReceiptsReleaseTheNextStage() {
        var first = step(0, 128, 50, Map.of(ORE, 1), MG, 1, Set.of());
        var recipe = new RecipeStep("test:spin", RecipeStep.Kind.GT_MACHINE, first.recipe.machineId,
                1, -1, 0, false, false, 5000, 50,
                List.of(consumed(ORE, 1), com.gtnhrts.production.recipe.IngredientSpec.nonConsumedCatalyst(SALT)),
                null, false, MG, 1, List.of());
        var spin = new PlannedStage(0, recipe, first.station, 128, 64, first.consumedInputs, List.of(SALT));
        var pipeline = new ProductionPipeline();
        var plan = pipeline.prepare(order(spin, step(1, 64, 100, Map.of(MG, 1), COLD, 1, Set.of(0))));
        assertTrue(plan.stages.size() > 2);
        assertEquals(1, plan.stages.stream().filter(s -> s.requiredTools.contains(SALT)).count());
        var run = running(plan.stages.get(0));
        var next = plan.stages.get(1);
        int needed = next.consumedInputs.get(MG);
        var completed = new boolean[plan.stages.size()];
        assertEquals(Long.MAX_VALUE, run.pickup.readyAt(run, needed, 20));
        run.collectedOutput = needed - 1;
        assertFalse(pipeline.ready(next, completed, Map.of(0, run)));
        run.collectedOutput++;
        assertTrue(pipeline.ready(next, completed, Map.of(0, run)));
        assertFalse(pipeline.ready(plan.stages.get(2), completed, Map.of(0, run)));
    }

    @Test void shortOrdersAndSharedLotsStayIntact() {
        var small = order(step(0, 4, 200, Map.of(ORE, 1), MG, 1, Set.of()),
                step(1, 4, 100, Map.of(MG, 1), COLD, 1, Set.of(0)));
        assertSame(small, new ProductionPipeline().prepare(small));
        var shared = order(step(0, 128, 200, Map.of(ORE, 1), MG, 1, Set.of()),
                step(1, 64, 100, Map.of(MG, 1), HOT, 1, Set.of(0)),
                step(2, 64, 100, Map.of(MG, 1), COLD, 1, Set.of(0)));
        assertSame(shared, new ProductionPipeline().prepare(shared));
    }
}
