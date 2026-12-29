package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class RecipeCostGraphTest {
    private static final ItemKey ORE = ItemKey.of("minecraft:iron_ore");
    private static final ItemKey INGOT = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey PRODUCT = ItemKey.of("test:product");
    private static final BlockPos3 POS = new BlockPos3(0, 64, 0);
    private static final String MAP = "gt.recipe.bender";
    private static final WorldStation MACHINE = WorldStation.gtMachine(POS, MAP, "Bender", 1, 11, -1);
    private final List<WorldStation> stations = new ArrayList<>(List.of(MACHINE));
    private final List<RecipeStep> recipes = new ArrayList<>();
    private RecipeCostGraph graph;
    private final IRecipeSource source = new IRecipeSource() {
        public List<RecipeStep> findRecipesProducing(ItemKey item) {
            return recipes.stream().filter(r -> item.equals(r.primaryOutput)).toList();
        }

        public RecipeCostGraph costGraph(List<WorldStation> stations) { return graph; }
    };

    private RecipeStep step(String id, ItemKey input, int count, ItemKey output, int yield, int ticks) {
        var recipe = new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, ticks,
                List.of(consumed(input, count)), null, false, output, yield, List.of());
        recipes.add(recipe);
        return recipe;
    }

    private ProductionPlan plan(ItemKey target, Map<ItemKey, Integer> stock, Map<String, String> pins) {
        return ProductionPlanner.plan(target, 1, true, stock, stations, source, pins);
    }

    @Test void wholeChainOutranksCheapFinalStepAndLiveStockDoesNotPollutePrices() {
        var slag = ORE;
        for (int i = 0; i < 5; i++) {
            var next = ItemKey.of("test:slag", i);
            step("slag" + i, slag, 1, next, 1, 240);
            slag = next;
        }
        var shortStep = step("tempting", slag, 1, PRODUCT, 1, 1);
        step("ore", ORE, 1, INGOT, 1, 20);
        var cheap = step("shape", INGOT, 1, PRODUCT, 1, 20);
        graph = RecipeCostGraph.build(recipes, stations);
        assertSame(cheap, graph.bestRecipe(PRODUCT));
        assertEquals(5, graph.minCost(PRODUCT), 1e-9);
        assertSame(cheap, plan(PRODUCT, Map.of(ORE, 1), Map.of()).rootTree.recipe);
        assertSame(shortStep, plan(PRODUCT, Map.of(ORE, 1, slag, 1), Map.of()).rootTree.recipe);
        assertEquals(5, graph.minCost(PRODUCT), 1e-9);
    }

    @Test void onePassGapFillUsesTheLiveStockQuoteForAllChancedBatches() {
        var small = ItemKey.of("test:small");
        var full = ItemKey.of("test:full");
        for (var dust : List.of(small, full)) {
            recipes.add(new RecipeStep(dust.registryId, RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 0, false,
                    false, 200, 20, List.of(consumed(dust, 1)), List.of(), false, PRODUCT, 1, List.of()));
        }
        graph = RecipeCostGraph.build(recipes, stations);
        var queue = new ProductionQueue();
        queue.setRequirePatterns(true);
        var row = new ProductionQueue.QueueEntry(PRODUCT, null, 1);
        var stock = Map.of(small, 6, full, 200);
        var pins = queue.recipeSearchPins(row);
        var choices = ProductionQueue.missingChoices(plan(PRODUCT, stock, pins), pins);
        assertTrue(row.applyRecommendations(row.editVersion(), choices));
        var replay = plan(PRODUCT, stock, queue.getEffectivePinnedRecipes(row));
        assertTrue(replay.success, replay::availabilitySummary);
        assertEquals(Map.of(full, 79), replay.stages.get(0).consumedInputs);
        assertTrue(queue.patterns().isEmpty());
    }

    @Test void choicesShareOneSlotAndLaterBulkOutputImprovesAnAlreadyPricedVertex() {
        var bulk = ItemKey.of("test:bulk");
        var part = ItemKey.of("test:part");
        step("direct", ORE, 1, INGOT, 1, 20);
        step("slow", ORE, 1, bulk, 1, 200);
        step("bulk", bulk, 1, part, 100, 20);
        recipes.add(new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "", 0, -1, 20,
                List.of(IngredientSpec.consumedAny(List.of(INGOT, part), 2, "either"),
                        consumed(ORE, 1), IngredientSpec.nonConsumedCatalyst(ItemKey.of("test:die"))),
                List.of(), false, PRODUCT, 2, List.of()));
        graph = RecipeCostGraph.build(recipes, stations);
        assertEquals((2 + 1 + 2 * 0.14) / 2, graph.minCost(PRODUCT), 1e-9);
    }

    @Test void machineRecoveryAndGenericCircuitStampingAreNotAutomaticSources() {
        var hull = ItemKey.of("test:advanced_hull");
        var generic = ItemKey.of("dreamcraft:CircuitLV");
        var board = new ItemKey("test:board", 0, "board", Set.of("circuitBasic"));
        var dismantle = step("break", hull, 1, INGOT, 16, 1);
        step("hull", ORE, 1, hull, 1, 1);
        var normal = step("normal", ORE, 1, INGOT, 1, 50);
        var stamp = step("stamp", board, 1, generic, 1, 1);
        var reverse = step("unstamp", generic, 1, board, 1, 1);
        step("makeBoard", ORE, 1, board, 1, 20);
        graph = RecipeCostGraph.build(recipes, stations);
        assertFalse(RecipeDirection.automatic(dismantle));
        assertFalse(RecipeDirection.automatic(reverse));
        assertSame(normal, graph.bestRecipe(INGOT));
        assertSame(normal, plan(INGOT, Map.of(hull, 1, ORE, 1), Map.of()).rootTree.recipe);
        assertNull(graph.bestRecipe(generic));
        assertSame(stamp, plan(generic, Map.of(board, 1),
                Map.of(generic.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(stamp))).rootTree.recipe);
    }

    @Test void equivalentFormsNeedAnIndependentSeedAndCannotLowerItByRoundTripping() {
        var nugget = ItemKey.of("test:iron_nugget");
        var block = ItemKey.of("test:iron_block");
        step("pack", nugget, 9, INGOT, 1, 1);
        step("split", INGOT, 1, nugget, 9, 1);
        step("compress", INGOT, 9, block, 1, 1);
        step("unpack", block, 1, INGOT, 9, 1);
        assertTrue(Double.isInfinite(RecipeCostGraph.build(recipes, stations).minCost(block)));
        var smelt = step("smelt", ORE, 1, INGOT, 1, 20);
        var dust = ItemKey.of("test:dust");
        var grind = step("grind", ORE, 1, dust, 1, 20);
        for (int ratio : List.of(4, 9)) {
            var small = ItemKey.of("test:small", ratio);
            step("divide" + ratio, dust, 1, small, ratio, 1);
            step("join" + ratio, small, ratio, dust, 1, 1);
        }
        graph = assertTimeout(Duration.ofSeconds(2), () -> RecipeCostGraph.build(recipes, stations));
        assertSame(smelt, graph.bestRecipe(INGOT));
        assertSame(grind, graph.bestRecipe(dust));
        assertEquals(3, graph.minCost(INGOT));
        assertTrue(Double.isFinite(graph.minCost(nugget)));
        assertTrue(Double.isInfinite(graph.quote(recipes.get(0), Map.of(), 1)));
        assertTrue(Double.isFinite(graph.quote(recipes.get(0), Map.of(nugget, 9), 1)));
    }

    @Test void orderPinThenPatternThenPassiveThenPrice() {
        var queue = new ProductionQueue();
        var row = new ProductionQueue.QueueEntry(PRODUCT, null, 1);
        var pinned = step("pinned", ORE, 3, PRODUCT, 1, 100);
        var pattern = step("pattern", ORE, 2, PRODUCT, 1, 80);
        var cheap = step("cheap", ORE, 1, PRODUCT, 1, 20);
        var stock = Map.of(ORE, 5);
        graph = RecipeCostGraph.build(recipes, stations);
        assertSame(cheap, plan(PRODUCT, stock, Map.of()).rootTree.recipe);
        var passive = new RecipeStep("passive:test", RecipeStep.Kind.PASSIVE_LINE, "gtnhrts:passive:test",
                0, -1, 600, List.of(), List.of(), false, PRODUCT, 1, List.of());
        recipes.add(passive);
        stations.add(new WorldStation(POS, StationType.PRODUCTION_LINE, passive.machineId, "line", 0, -1, -1));
        graph = RecipeCostGraph.build(recipes, stations);
        assertSame(passive, graph.bestRecipe(PRODUCT));
        assertSame(passive, plan(PRODUCT, stock, Map.of()).rootTree.recipe);
        assertTrue(row.applyRecommendations(row.editVersion(),
                Map.of(PRODUCT.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(cheap))));
        queue.pinRecipe(PRODUCT, PinnedRecipeSpec.encodeIndexedChoice(pattern));
        assertSame(pattern, plan(PRODUCT, stock, queue.getEffectivePinnedRecipes(row)).rootTree.recipe);
        row.setRoutePin(PRODUCT, PinnedRecipeSpec.encodeIndexedChoice(pinned));
        assertSame(pinned, plan(PRODUCT, stock, queue.getEffectivePinnedRecipes(row)).rootTree.recipe);
    }

    @Test void missingMachineOrVoltageDoesNotHideDiagnostics() {
        var high = new RecipeStep("high", RecipeStep.Kind.GT_MACHINE, MAP, 4, -1, 20,
                List.of(consumed(ORE, 1)), null, false, PRODUCT, 1, List.of());
        recipes.add(high);
        for (int i = 0; i < 2; i++) {
            graph = RecipeCostGraph.build(recipes, stations);
            assertTrue(Double.isInfinite(graph.minCost(PRODUCT)));
            var plan = plan(PRODUCT, Map.of(ORE, 1), Map.of());
            assertFalse(plan.success);
            assertTrue(plan.rootTree.isStationMissing());
            assertSame(high, plan.rootTree.recipe);
            stations.clear();
        }
    }

    @Test void cacheReturnsImmediatelyAndDiscardsAnOldWorld() throws Exception {
        var cache = new RecipeCostCache();
        var old = new RecipeCostCache.Key(1, "LV");
        var next = new RecipeCostCache.Key(2, "HV");
        var started = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var result = RecipeCostGraph.build(List.of(), stations);
        assertNull(cache.request(old, () -> {
            started.countDown();
            try { finished.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException ignored) {}
            return result;
        }));
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertNull(cache.request(old, () -> fail("duplicate build")));
        cache.clear();
        assertNull(cache.request(next, () -> {
            finished.countDown();
            return result;
        }));
        assertTrue(finished.await(2, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (cache.request(next, () -> fail("duplicate build")) == null && System.nanoTime() < deadline)
            Thread.sleep(1);
        assertSame(result, cache.request(next, () -> fail("duplicate build")));
        cache.clear();
    }

    @Test void quarterMillionEdgesWithCompetingBatches() {
        var builder = new RecipeCostGraph.Builder(stations);
        var inputs = List.of(consumed(ORE, 2));
        long start = System.nanoTime();
        for (int i = 0; i < 250000; i++) {
            builder.add(new RecipeStep("choice" + i, RecipeStep.Kind.GT_MACHINE, MAP, 1, -1,
                    20 + i / 12500, inputs, null, false, ItemKey.of("test:batch", i % 12500), 2, List.of()));
        }
        graph = builder.finish();
        long built = System.nanoTime();
        double sum = 0;
        for (int i = 0; i < 12500; i++) sum += graph.minCost(ItemKey.of("test:batch", i));
        long end = System.nanoTime();
        assertEquals(25000, sum);
        System.out.printf("250000 recipes build %.3f ms, 12500 lookups %.3f ms%n",
                (built - start) / 1e6, (end - built) / 1e6);
    }

    @Test void benchmarkDeepGraphAndIndexedQueries() {
        var input = ORE;
        for (int i = 1; i <= 12000; i++) {
            var output = ItemKey.of("test:chain", i);
            step("stage" + i, input, 1, output, 1, 20);
            input = output;
        }
        long start = System.nanoTime();
        graph = RecipeCostGraph.build(recipes, stations);
        long built = System.nanoTime();
        double sum = 0;
        for (var step : recipes) sum += graph.minCost(step.primaryOutput);
        long end = System.nanoTime();
        assertEquals(12000L * 12002, sum);
        assertSame(recipes.get(11999), graph.bestRecipe(input));
        System.out.printf("12000 recipes build %.3f ms, 12000 lookups %.3f ms%n",
                (built - start) / 1e6, (end - built) / 1e6);
        assertTrue(end - start < TimeUnit.SECONDS.toNanos(10));
    }
}
