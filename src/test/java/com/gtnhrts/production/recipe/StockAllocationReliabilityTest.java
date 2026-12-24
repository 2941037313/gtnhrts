package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StockAllocationReliabilityTest {
    private static final ItemKey FILE = ItemKey.of("test:file");
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final ItemKey ALT = ItemKey.of("test:alternative");
    private static final ItemKey MOLTEN = ItemKey.smelteryFluid("iron");
    private static final BlockPos3 LEFT = new BlockPos3(1, 64, 0);
    private static final BlockPos3 RIGHT = new BlockPos3(8, 64, 0);

    private static RecipeStep craft(IngredientSpec... inputs) {
        return new RecipeStep("part", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(inputs), List.of(), false, PART, 1, List.of());
    }

    private static List<?> cacheKey(ItemKey tool) {
        return QueuePlanCache.orderKey(List.of(), PART, 4, Map.of(), Map.of(tool, 1));
    }

    @Test void previewSeparatesToolWearAndUnknownDurabilityFromEqualStackCounts() {
        var key = cacheKey(FILE.withCraftUses(4));
        assertNotEquals(key, cacheKey(FILE.withCraftUses(3)));
        assertNotEquals(key, cacheKey(FILE));
        assertEquals(key, cacheKey(FILE.withCraftUses(4)));
    }

    @Test void combiningAnUnratedAndAKnownToolIsIndependentOfScanOrder() {
        var first = new LinkedHashMap<ItemKey, Integer>();
        var second = new LinkedHashMap<ItemKey, Integer>();
        ItemKey.mergeStock(first, FILE.withCraftUses(5), 1);
        ItemKey.mergeStock(first, FILE, 1);
        ItemKey.mergeStock(second, FILE, 1);
        ItemKey.mergeStock(second, FILE.withCraftUses(5), 1);
        assertTrue(ItemKey.sameObservedStock(first, second));
        assertEquals(-1, first.keySet().iterator().next().remainingCraftUses);
        assertEquals(2, first.get(FILE));
    }

    @Test void repeatingAnAlternativeSlotRaisesTheOrderThresholdExactlyOncePerSlot() {
        var slot = IngredientSpec.consumedAny(List.of(PLATE, ALT, ALT), 1, "plate");
        var root = new RecipeTreeNode(PART, 1, 0, 1, craft(slot, slot), null, 1, false, true, "",
                List.of(RecipeTreeNode.missingLeaf(PLATE, 2, 0, false, "missing")));
        var one = Map.of(ALT, 1);
        var missing = ProductionPlan.fail(PART, 1, one,
                List.of(new ProductionPlan.MissingRequirement(PLATE, 2, "missing")), root, "missing");
        var watch = new PlanStock(List.of(missing), null);
        assertFalse(watch.same(one, Map.of(ALT, 2)));
        assertTrue(watch.crossedThreshold(one, Map.of(ALT, 2)));
        assertTrue(watch.same(Map.of(ALT, 2), Map.of(ALT, 3)));
    }

    @Test void twoIdenticalToolsShareOneWearBudgetAndMachineUseDoesNotSpendIt() {
        var spec = IngredientSpec.nonConsumedCatalyst(FILE);
        var trial = new ShortageInventory(Map.of(FILE.withCraftUses(3), 2), Map.of(), null);
        assertEquals(1, trial.takeTool(spec, 2).fromStockCount);
        assertEquals(1, trial.takeTool(spec, 0).fromEarlierStages);
        assertNull(trial.takeTool(spec, 2));
        assertEquals(1, trial.takeTool(spec, 1).fromEarlierStages);
        assertNull(trial.takeTool(spec, 1));
        assertEquals(1, trial.available.get(FILE));
        trial.reserveProducedTool(FILE);
        assertEquals(1, trial.takeTool(spec, 1).fromEarlierStages);
    }

    @Test void aWornToolCanBeReplacedByAnActualAlternative() {
        var second = ItemKey.of("test:other_file");
        var spec = IngredientSpec.tool(List.of(FILE, second), "file");
        var trial = new ShortageInventory(Map.of(FILE.withCraftUses(1), 1, second.withCraftUses(2), 1),
                Map.of(), null);
        assertEquals(FILE, trial.takeTool(spec, 1).item);
        assertEquals(second, trial.takeTool(spec, 2).item);
        assertNull(trial.takeTool(spec, 1));
        assertEquals(0, trial.available.get(FILE));
        assertEquals(0, trial.available.get(second));
    }

    @Test void shortfallForWornToolAndRawMaterialIncludesTheReplacementRecipe() {
        var product = ItemKey.of("test:final");
        var tool = IngredientSpec.nonConsumedCatalyst(FILE);
        var assemble = new RecipeStep("finish", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(tool, IngredientSpec.consumed(PART, 1)), List.of(), false, product, 1, List.of());
        var file = new RecipeStep("file", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(PLATE, 1)), List.of(), false, FILE, 1, List.of());
        var panel = craft(tool, IngredientSpec.consumed(PLATE, 1));
        var recipes = Map.of(product, List.of(assemble), FILE, List.of(file), PART, List.of(panel));
        IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
        var stock = Map.of(FILE.withCraftUses(3), 1, PLATE, 1);
        var plan = ProductionPlanner.plan(product, 2, true, stock, List.of(), source, Map.of());
        assertFalse(plan.success);
        assertEquals(1, plan.missing.size(), plan.summary);
        assertEquals(PLATE, plan.missing.get(0).item);
        assertEquals(2, plan.missing.get(0).missingCount, plan.summary);
        assertTrue(ProductionPlanner.plan(product, 2, true, Map.of(FILE.withCraftUses(3), 1, PLATE, 3),
                List.of(), source, Map.of()).success);
    }

    private static ShortageInventory.Portion take(ShortageInventory inventory, BlockPos3 furnace, int amount) {
        return inventory.take(List.of(MOLTEN), amount, 1, Set.of(), furnace, new LinkedHashMap<>());
    }

    @Test void newMeltIsBoundToItsControllerEvenWhenInitialContentsAreUnknown() {
        var trial = new ShortageInventory(Map.of(MOLTEN, 20), Map.of(), null);
        trial.credit(MOLTEN, 144, WorldStation.ticSmeltery(LEFT));
        var right = take(trial, RIGHT, 144);
        assertEquals(20, right.taken);
        assertEquals(0, right.fromEarlier);
        var left = take(trial, LEFT, 144);
        assertEquals(144, left.taken);
        assertEquals(144, left.fromEarlier);
    }

    @Test void tankCreditsDoNotHideCostsOrMutateAnotherTrialsSnapshot() {
        var tanks = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        tanks.put(RIGHT, new LinkedHashMap<>(Map.of(MOLTEN, 144)));
        var trial = new ShortageInventory(Map.of(MOLTEN, 144), Map.of(), tanks);
        trial.credit(MOLTEN, 144, WorldStation.ticSmeltery(LEFT));
        assertEquals(0, take(trial, RIGHT, 144).fromEarlier);
        assertEquals(1.0, trial.stockCost());
        assertEquals(144, take(trial, LEFT, 144).fromEarlier);
        assertEquals(Map.of(RIGHT, Map.of(MOLTEN, 144)), tanks);
    }

    @Test void unrestrictedWithdrawalDebitsTheSamePhysicalTankAsTheOrder() {
        var tanks = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        tanks.put(LEFT, new LinkedHashMap<>(Map.of(MOLTEN, 144)));
        tanks.put(RIGHT, new LinkedHashMap<>(Map.of(MOLTEN, 144)));
        var trial = new ShortageInventory(Map.of(MOLTEN, 288), Map.of(), tanks);
        assertEquals(144, take(trial, null, 144).taken);
        assertEquals(0, take(trial, LEFT, 144).taken);
        assertEquals(144, take(trial, RIGHT, 144).taken);
    }

    @Test void fluidWithdrawalDoesNotConsumeItsAncestorOrReuseTheReleasedContainer() {
        var bucket = ItemKey.of("minecraft:water_bucket");
        var cell = ItemKey.of("IC2:itemCellEmpty#fluid=water");
        var water = ItemKey.fluid("water");
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(bucket, 1);
        stock.put(cell, 1);
        stock.put(water, 2000);
        var mirrors = ProductionPlanner.FluidContainerStockMirrorPolicy.initMirroredContainerCounts(stock);
        var trial = new ShortageInventory(stock, mirrors, null);
        var used = new LinkedHashMap<ItemKey, Integer>();
        assertEquals(1000, trial.take(List.of(water), 2000, 1, Set.of(bucket), null, used).taken);
        assertEquals(0, trial.take(List.of(cell), 1, 1, Set.of(), null, used).taken);
        assertEquals(1, trial.take(List.of(bucket), 1, 1, Set.of(), null, used).taken);
        assertEquals(0, trial.available.get(water));
        assertEquals(Map.of(water, 1000, bucket, 1), used);
    }
}
