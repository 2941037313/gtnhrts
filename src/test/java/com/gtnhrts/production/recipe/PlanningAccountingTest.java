package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class PlanningAccountingTest {
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");
    private static final ItemKey HAMMER = ItemKey.of("test:hammer");
    private static final ItemKey FILE = ItemKey.of("test:file");

    private static RecipeStep craft(IngredientSpec... inputs) {
        return new RecipeStep("test:plate_recipe", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(inputs), List.of(), false, PLATE, 1, List.of());
    }

    @Test void missingRawMaterialsAlsoCoverAnEarlierSlotSuppliedByALaterByproduct() {
        var scrap = ItemKey.of("test:scrap");
        var core = ItemKey.of("test:core");
        var step = craft(consumed(scrap, 3), consumed(core, 1));
        var producer = new RecipeStep("core", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(INGOT, 2)), List.of(), false, core, 1,
                List.of(new RecipeStep.ItemAmount(scrap, 2)));
        IRecipeSource source = item -> item.equals(PLATE) ? List.of(step) : item.equals(core) ? List.of(producer) : List.of();
        var stock = Map.of(scrap, 1);
        var preview = new java.util.ArrayList<ProductionPlan>();
        var result = ProductionPlanner.planWithPreview(PLATE, 1, true, stock, List.of(), source,
                Map.of(), null, null, preview::add, () -> false);
        for (var plan : List.of(preview.get(0), result)) {
            assertFalse(plan.success);
            assertEquals(1, plan.missing.size(), plan.summary);
            assertEquals(INGOT, plan.missing.get(0).item);
            assertEquals(2, plan.missing.get(0).missingCount);
            assertFalse(plan.rootTree.hasUnverifiedBranch);
            var recovered = plan.rootTree.children.stream().filter(n -> n.item.equals(scrap)).findFirst().orElseThrow();
            assertEquals(1, recovered.fromStockCount);
            assertEquals(2, recovered.fromEarlierStages);
        }
        assertTrue(ProductionPlanner.plan(PLATE, 1, Map.of(scrap, 1, INGOT, 2), List.of(), source).success);
    }

    @Test void aSplitAlternativeOnlyAsksForTheUncoveredRemainder() {
        var left = ItemKey.of("test:left");
        var right = ItemKey.of("test:right");
        var tin = ItemKey.of("test:tin");
        var step = craft(IngredientSpec.consumedAny(List.of(left, right), 5, "metal"));
        var recipes = Map.of(PLATE, List.of(step),
                left, List.of(new RecipeStep("left", step.kind, step.machineId, 0, -1, 1,
                        List.of(consumed(INGOT, 1)), List.of(), false, left, 1, List.of())),
                right, List.of(new RecipeStep("right", step.kind, step.machineId, 0, -1, 1,
                        List.of(consumed(tin, 1)), List.of(), false, right, 1, List.of())));
        IRecipeSource source = item -> recipes.getOrDefault(item, List.of());
        for (int i = 1; i <= 3; i++) {
            var stock = new LinkedHashMap<>(Map.of(INGOT, i, tin, 4 - i));
            var result = ProductionPlanner.plan(PLATE, 1, stock, List.of(), source);
            assertFalse(result.success);
            assertEquals(1, result.missing.size());
            assertEquals(1, result.missing.get(0).missingCount, result.summary);
            assertFalse(result.rootTree.hasUnverifiedBranch);
            stock.merge(result.missing.get(0).item, 1, Integer::sum);
            var pins = new LinkedHashMap<String, String>();
            PlanDiagnostics.collectDiagnosticGuidedPins(result.rootTree, pins);
            assertTrue(ProductionPlanner.plan(PLATE, 1, true, stock, List.of(), source, pins).success);
        }
    }

    @Test void deschedulingCannotUseTheRouteOrReplayBudgetButWallTimeRemainsBounded() {
        var wall = new AtomicLong();
        var cpu = new AtomicLong();
        var clock = new ShortageClock(600, wall::get, cpu::get);
        wall.set(95_000_000);
        cpu.set(5_000_000);
        assertEquals(5, clock.elapsedMillis());
        long deadline = clock.replayDeadline(40);
        wall.addAndGet(130_000_000);
        assertTrue(clock.elapsedMillis() < deadline);
        cpu.addAndGet(40_000_000);
        assertEquals(deadline, clock.elapsedMillis());
        wall.set(600_000_000);
        assertEquals(600, clock.elapsedMillis());
        assertEquals(600, clock.replayDeadline(40));
    }

    @Test void unavailableThreadCountersUseTheMonotonicWallClock() {
        var wall = new AtomicLong(1_000_000);
        var clock = new ShortageClock(600, wall::get, () -> -1L);
        wall.addAndGet(120_000_000);
        assertEquals(120, clock.elapsedMillis());
    }

    @Test void obsoletePinsInSeveralBranchesCannotHideARouteThatOnlyNeedsMaterials() {
        var options = new java.util.ArrayList<RecipeStep>();
        var pins = new LinkedHashMap<String, String>();
        for (int i = 0; i < 5; i++) {
            ItemKey part = ItemKey.of("test:removed_part", i);
            options.add(new RecipeStep("branch-" + i, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                    0, -1, 1, List.of(consumed(part, 1)), List.of(), false, PLATE, 1, List.of()));
            pins.put(part.canonicalKey(), "unavailable-" + i);
        }
        var viable = craft(consumed(INGOT, 4));
        options.add(viable);
        IRecipeSource source = item -> item.equals(PLATE) ? options : List.of();
        var blocked = ProductionPlanner.plan(PLATE, 1, true, Map.of(), List.of(), source, pins);
        assertSame(viable, blocked.rootTree.recipe);
        assertFalse(blocked.rootTree.hasUnverifiedBranch);
        assertEquals(4, blocked.missing.get(0).missingCount);
        assertTrue(ProductionPlanner.plan(PLATE, 1, true, Map.of(INGOT, 4), List.of(), source, pins).success);
    }

    @Test void wildcardCountsCannotOverflowAndTurnFullStockIntoAShortage() {
        var any = ItemKey.of("test:chip", ItemKey.WILDCARD_META);
        var stock = Map.of(ItemKey.of("test:chip", 0), 1_000_000_000,
                ItemKey.of("test:chip", 1), 1_000_000_000, ItemKey.of("test:chip", 2), 1_000_000_000);
        var result = ProductionPlanner.plan(any, 100, false, stock, List.of(), item -> List.of());
        assertTrue(result.success, result.summary);
        assertTrue(result.stages.isEmpty());
    }

    @Test void oneUsableGtToolDoesNotNeedItsOwnRecipeOnReplan() {
        for (int meta : new int[]{12, 18, 24}) {
            var tool = ItemKey.of("gregtech:gt.metatool.01", meta);
            var step = craft(IngredientSpec.tool(List.of(tool), "tool"), consumed(INGOT, 1));
            var result = ProductionPlanner.plan(PLATE, 1, true, Map.of(INGOT, 1, tool.withCraftUses(1), 1),
                    List.of(), item -> PLATE.equals(item) ? List.of(step) : List.of());
            assertTrue(result.success, result.summary);
            assertEquals(1, result.stages.size());
            assertTrue(result.stages.get(0).requiredTools.contains(tool));
        }
    }

    @Test void queueSharesToolUsesAcrossSuccessfulOrdersOnly() {
        var step = craft(IngredientSpec.tool(List.of(HAMMER), "hammer"), consumed(INGOT, 1));
        IRecipeSource source = item -> PLATE.equals(item) ? List.of(step) : List.of();
        var queue = new ProductionQueue();
        for (int count : new int[]{2, 2, 1}) queue.addNewEntryWithPinnedRecipe(PLATE, null, count, null);
        var stock = Map.of(HAMMER.withCraftUses(3), 1, INGOT, 5);
        queue.replanAll(stock, List.of(), source);
        var rows = queue.getEntries();
        assertTrue(rows.get(0).getLastPlan().success);
        assertFalse(rows.get(1).getLastPlan().success);
        assertTrue(rows.get(2).getLastPlan().success);
        assertEquals(3, rows.get(2).getLastPlan().initialStockSnapshot.get(INGOT));
        assertTrue(ItemKey.sameObservedStock(stock, Map.of(HAMMER.withCraftUses(3), 1, INGOT, 5)));
        queue.replanAll(Map.of(HAMMER.withCraftUses(5), 1, INGOT, 5), List.of(), source);
        assertTrue(rows.stream().allMatch(row -> row.getLastPlan().success));
    }

    @Test void reservingLiquidFirstCannotSpendTheOnlyNamedContainerTwice() {
        var bucket = ItemKey.of("minecraft:water_bucket");
        var cell = ItemKey.of("IC2:itemCellEmpty#fluid=water");
        var water = ItemKey.fluid("water");
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(bucket, 1);
        stock.put(cell, 1);
        stock.put(water, 2000);
        var demand = new LinkedHashMap<ItemKey, Integer>();
        demand.put(water, 1000);
        demand.put(bucket, 1);
        ProductionQueue.deductBaseResources(stock, demand);
        assertTrue(stock.isEmpty(), stock::toString);
    }

    @Test void toolChoicesAndNarrowedSlotsSurviveConsolidation() {
        var tool = IngredientSpec.tool(List.of(HAMMER, FILE), "tool");
        var metal = IngredientSpec.consumedAny(List.of(INGOT, PLATE), 1, "metal");
        var recipe = craft(tool, metal);
        var left = new PlannedStage(0, recipe, null, 1, 1, Map.of(INGOT, 1), List.of(HAMMER));
        var right = new PlannedStage(1, recipe, null, 1, 1, Map.of(INGOT, 1), List.of(FILE));
        assertEquals(2, StageMerger.merge(List.of(left, right), 0, null, null).size());
        var first = recipe.withPinnedInputs(List.of(tool, consumed(INGOT, 1)), List.of());
        var second = recipe.withPinnedInputs(List.of(tool, consumed(PLATE, 1)), List.of());
        left = new PlannedStage(0, first, null, 1, 1, Map.of(INGOT, 1), List.of(HAMMER));
        right = new PlannedStage(1, second, null, 1, 1, Map.of(PLATE, 1), List.of(HAMMER));
        assertEquals(2, StageMerger.merge(List.of(left, right), 0, null, null).size());
        var equal = new PlannedStage(1, first, null, 1, 1, Map.of(INGOT, 1), List.of(HAMMER));
        assertEquals(1, StageMerger.merge(List.of(left, equal), 0, null, null).size());
    }
}
