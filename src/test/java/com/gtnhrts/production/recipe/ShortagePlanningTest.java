package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class ShortagePlanningTest {
    private static final ItemKey TARGET = ItemKey.of("test:device");
    private static final ItemKey CORE = ItemKey.of("test:core");
    private static final ItemKey CASE = ItemKey.of("test:case");
    private static final ItemKey WIRE = ItemKey.of("test:wire");
    private static final ItemKey COPPER = ItemKey.of("test:copper");
    private static final ItemKey TIN = ItemKey.of("test:tin");
    private static final ItemKey IRON = ItemKey.of("test:iron");
    private static final String PRESS = "gt.recipe.bender";
    private static final WorldStation LV = WorldStation.gtMachine(
            new BlockPos3(0, 64, 0), PRESS, "LV", 1, 2, 4);

    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final IRecipeSource source = key -> recipes.getOrDefault(key, List.of());

    private RecipeStep add(RecipeStep step) {
        recipes.computeIfAbsent(step.primaryOutput, ignored -> new ArrayList<>()).add(step);
        return step;
    }

    private RecipeStep craft(String id, ItemKey output, int amount, IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Arrays.asList(inputs), List.of(), false, output, amount, List.of()));
    }

    private RecipeStep press(String id, ItemKey output, int tier, boolean recycle, int chance,
                              IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, PRESS, tier, -1,
                0, false, recycle, chance, 20, Arrays.asList(inputs), List.of(), false, output, 1, List.of()));
    }

    private ProductionPlan order(int count, Map<ItemKey, Integer> stock) {
        return ProductionPlanner.plan(TARGET, count, true, stock, List.of(LV), source, Map.of(), null, null);
    }

    private void assertTopUp(ProductionPlan blocked, Map<ItemKey, Integer> stock, Map<ItemKey, Integer> expected) {
        assertFalse(blocked.success);
        assertTrue(blocked.stages.isEmpty());
        assertFalse(blocked.rootTree.hasUnverifiedBranch);
        Map<ItemKey, Integer> gaps = new LinkedHashMap<>();
        for (ProductionPlan.MissingRequirement gap : blocked.missing) {
            assertFalse(gap.stationMissing, gap.reason);
            gaps.merge(gap.item, gap.missingCount, Integer::sum);
        }
        assertEquals(expected, gaps, blocked.summary);
        Map<ItemKey, Integer> replenished = new LinkedHashMap<>(stock);
        gaps.forEach((key, count) -> replenished.merge(key, count, Integer::sum));
        Map<String, String> pins = new LinkedHashMap<>();
        PlanDiagnostics.collectDiagnosticGuidedPins(blocked.rootTree, pins);
        ProductionPlan ready = ProductionPlanner.plan(TARGET, blocked.targetCount, true,
                replenished, List.of(LV), source, pins, null, null);
        assertTrue(ready.success, ready.summary);
        assertEquals(blocked.rootTree.recipe.recipeId, ready.rootTree.recipe.recipeId);
    }

    @Test
    void comparesShortfallsOfTheWholeOrderAndKeepsPreviewConsistent() {
        craft("deceptive", TARGET, 1, consumed(CORE, 1), consumed(WIRE, 1));
        craft("costly-core", CORE, 1, consumed(TIN, 32));
        craft("affordable", TARGET, 1, consumed(IRON, 2));
        Map<ItemKey, Integer> stock = Map.of(WIRE, 2);
        List<ProductionPlan> preview = new ArrayList<>();
        ProductionPlan blocked = ProductionPlanner.planWithPreview(TARGET, 2, true, stock, List.of(LV),
                source, Map.of(), null, null, preview::add, () -> false);

        assertEquals("affordable", blocked.rootTree.recipe.recipeId);
        assertEquals(1, preview.size());
        assertEquals(blocked.rootTree.recipe.recipeId, preview.get(0).rootTree.recipe.recipeId);
        assertEquals(4, preview.get(0).missing.get(0).missingCount);
        assertTopUp(blocked, stock, Map.of(IRON, 4));
    }

    @Test
    void checksMachineTierOnIntermediateStepsEvenIfTheRootUsesNoMachine() {
        craft("advanced", TARGET, 1, consumed(CORE, 1));
        press("requires-hv", CORE, 3, false, 10000, consumed(COPPER, 1));
        press("on-lv", TARGET, 1, false, 10000, consumed(IRON, 3));
        Map<ItemKey, Integer> stock = Map.of(COPPER, 1);
        ProductionPlan blocked = order(1, stock);

        assertEquals("on-lv", blocked.rootTree.recipe.recipeId);
        assertTopUp(blocked, stock, Map.of(IRON, 3));
    }

    @Test
    void siblingBranchesShareOneStockAndCanReconsiderAnEarlierRecipe() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1), consumed(WIRE, 1));
        craft("core-copper", CORE, 1, consumed(COPPER, 1));
        craft("core-tin", CORE, 1, consumed(TIN, 1));
        craft("case", CASE, 1, consumed(COPPER, 1));
        Map<ItemKey, Integer> stock = Map.of(COPPER, 1, TIN, 1);
        ProductionPlan blocked = order(1, stock);

        assertEquals("core-tin", blocked.rootTree.children.get(0).recipe.recipeId);
        assertTopUp(blocked, stock, Map.of(WIRE, 1));
    }

    @Test
    void plannedBatchSurplusCanSupplyAnotherBranchAfterReplenishment() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1));
        craft("core", CORE, 1, consumed(WIRE, 1));
        craft("case", CASE, 1, consumed(WIRE, 1));
        craft("wire-pair", WIRE, 2, consumed(COPPER, 1));
        ProductionPlan blocked = order(1, Map.of());

        RecipeTreeNode surplus = blocked.rootTree.children.get(1).children.get(0);
        assertEquals(0, surplus.fromStockCount);
        assertEquals(1, surplus.fromEarlierStages);
        assertTopUp(blocked, Map.of(), Map.of(COPPER, 1));
    }

    @Test
    void rawMaterialsAreNotSpentTwiceToMakeAReusableTool() {
        ItemKey hammer = ItemKey.of("test:hammer");
        IngredientSpec tool = IngredientSpec.tool(List.of(hammer), "Hammer");
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1));
        craft("core", CORE, 1, tool, consumed(TIN, 1));
        craft("case", CASE, 1, tool, consumed(COPPER, 1));
        craft("hammer", hammer, 1, consumed(IRON, 2));
        Map<ItemKey, Integer> stock = Map.of(TIN, 1, COPPER, 1);
        assertTopUp(order(1, stock), stock, Map.of(IRON, 2));
    }

    @Test
    void comparesDifferentIngredientSubstitutesByTheirCompleteRoutes() {
        craft("assembly", TARGET, 1, IngredientSpec.consumedAny(List.of(CORE, CASE), 1, "Housing"));
        craft("expensive", CORE, 1, consumed(COPPER, 10));
        craft("cheap", CASE, 1, consumed(TIN, 2));
        assertTopUp(order(1, Map.of()), Map.of(), Map.of(TIN, 2));
    }

    @Test
    void avoidsReverseSalvageAndLongCyclesEvenWithAStaleSalvagePin() {
        RecipeStep recycled = press("salvage", TARGET, 1, true, 10000, consumed(WIRE, 1));
        craft("reverse", TARGET, 1, consumed(CASE, 1));
        craft("case", CASE, 1, consumed(CORE, 1));
        craft("core", CORE, 1, consumed(TIN, 1));
        craft("tin", TIN, 1, consumed(TARGET, 1));
        craft("forward", TARGET, 1, consumed(IRON, 3));
        ProductionPlan automatic = order(1, Map.of());

        assertEquals("forward", automatic.rootTree.recipe.recipeId);
        assertTopUp(automatic, Map.of(), Map.of(IRON, 3));
        ProductionPlan manual = ProductionPlanner.plan(TARGET, 1, true, Map.of(), List.of(LV),
                source, Map.of(TARGET.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(recycled)), null, null);
        assertFalse(manual.success);
        assertNull(manual.rootTree.recipe);
        assertTrue(manual.stages.isEmpty());
    }

    @Test
    void comparesActualBatchCountsAndAvoidsUnreliableByproducts() {
        press("lucky", TARGET, 1, false, 1000, consumed(IRON, 1));
        craft("reliable", TARGET, 3, consumed(COPPER, 2));
        Map<ItemKey, Integer> stock = Map.of(IRON, 1, COPPER, 1);
        ProductionPlan blocked = order(5, stock);

        assertEquals("reliable", blocked.rootTree.recipe.recipeId);
        assertEquals(2, blocked.rootTree.batches);
        assertTopUp(blocked, stock, Map.of(COPPER, 3));
    }

    @Test
    void doesNotPretendAnUncraftableAliasIsCheaperThanMakingAPlate() {
        ItemKey imported = ItemKey.of("other:brass_plate");
        ItemKey local = ItemKey.of("test:brass_plate");
        ItemKey brass = ItemKey.of("test:brass_ingot");
        craft("assembly", TARGET, 1, IngredientSpec.consumedAny(List.of(imported, local), 5, "Plate"));
        craft("press-plate", local, 1, consumed(brass, 2));
        assertTopUp(order(1, Map.of()), Map.of(), Map.of(brass, 10));
    }

    @Test
    void plateWithARecipeRemainsTheSourceWhenThePressIsMissing() {
        var ic2 = new ItemKey("IC2:itemPlates", 4, "IC2 Iron", java.util.Set.of("plateIron"));
        var gt = new ItemKey("gregtech:gt.metaitem.01", 17032, "GT Iron", java.util.Set.of("plateIron"));
        var step = craft("assembly", TARGET, 1, IngredientSpec.consumedAny(List.of(ic2, gt), 1, "Iron plate"));
        press("bender", gt, 1, false, 10000, consumed(IRON, 2));
        var pin = Map.of(TARGET.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(step));
        var blocked = ProductionPlanner.plan(TARGET, 1, true, Map.of(), List.of(), source, pin);
        assertFalse(blocked.success);
        assertEquals(gt, blocked.rootTree.children.get(0).item, blocked.summary);
        var available = ProductionPlanner.plan(TARGET, 1, true, Map.of(IRON, 2), List.of(LV), source, pin);
        assertTrue(available.success, available.summary);
        assertEquals(gt, available.rootTree.children.get(0).item);
        var fromStock = ProductionPlanner.plan(TARGET, 1, true, Map.of(ic2, 1), List.of(), source, pin);
        assertTrue(fromStock.success, fromStock.summary);
        assertEquals(Map.of(ic2, 1), fromStock.stages.get(0).consumedInputs);
    }

    @Test
    void keepsCompatibleRemaindersForTheLastMachineBatch() {
        press("circuit", TARGET, 1, false, 10000, IngredientSpec.consumedAny(List.of(COPPER, TIN), 4, "Pin"));
        Map<ItemKey, Integer> stock = Map.of(COPPER, 3, TIN, 2);
        assertTopUp(order(1, stock), stock, Map.of(COPPER, 1));
    }

    @Test
    void leavesTheOnlyCopperForTheLaterFixedInput() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1), consumed(WIRE, 1));
        craft("core", CORE, 1, IngredientSpec.consumedAny(List.of(COPPER, TIN), 1, "Metal"));
        craft("case", CASE, 1, consumed(COPPER, 1));
        Map<ItemKey, Integer> stock = Map.of(COPPER, 1, TIN, 1);
        assertTopUp(order(1, stock), stock, Map.of(WIRE, 1));
    }

    @Test
    void soleRecyclingRecipeDoesNotBecomeAShoppingList() {
        press("salvage", TARGET, 1, true, 10000, consumed(CORE, 1));
        ProductionPlan result = order(1, Map.of());
        assertFalse(result.success);
        assertNull(result.rootTree.recipe);
        assertTrue(result.missing.isEmpty());
        assertTrue(result.rootTree.hasUnverifiedBranch);
    }

    @Test
    void anUnstockedLaterProductIsNotTheSourceOfAnEarlierMaterial() {
        craft("recover", TARGET, 1, consumed(CORE, 1));
        craft("forward", TARGET, 1, consumed(IRON, 3));
        IRecipeSource indexed = new IRecipeSource() {
            @Override public List<RecipeStep> findRecipesProducing(ItemKey key) {
                return source.findRecipesProducing(key);
            }

            @Override public ReachabilityMap computeReachability(Map<ItemKey, Integer> stock, List<WorldStation> stations) {
                return new ReachabilityMap(Map.of(), Map.of(), Map.of(IRON.canonicalKey(), 0,
                        TARGET.canonicalKey(), 1, CORE.canonicalKey(), 6), Map.of());
            }
        };
        ProductionPlan result = ProductionPlanner.plan(TARGET, 1, Map.of(), List.of(), indexed);
        assertEquals("forward", result.rootTree.recipe.recipeId);
        assertTopUp(result, Map.of(), Map.of(IRON, 3));
    }

    @Test
    void economicalOptionIsConsideredEvenAfterManyNearlyStockedRecipes() {
        for (int index = 0; index < 40; index++) {
            craft("large-" + index, TARGET, 1, consumed(WIRE, 1), consumed(COPPER, 32 + index));
        }
        craft("small", TARGET, 1, consumed(TIN, 2));
        Map<ItemKey, Integer> stock = Map.of(WIRE, 1, COPPER, 12);
        ProductionPlan result = order(1, stock);
        assertEquals("small", result.rootTree.recipe.recipeId);
        assertTopUp(result, stock, Map.of(TIN, 2));
    }

    @Test
    void noMachineStillShowsAUsefulStationRequirement() {
        press("higher", TARGET, 3, false, 10000, consumed(COPPER, 1));
        press("next", TARGET, 2, false, 10000, consumed(TIN, 2));
        ProductionPlan result = order(1, Map.of(COPPER, 1));
        assertFalse(result.success);
        assertEquals("next", result.rootTree.recipe.recipeId);
        assertTrue(result.missing.stream().anyMatch(gap -> gap.stationMissing));
        assertTrue(result.missing.stream().anyMatch(gap -> gap.item.equals(TIN) && gap.missingCount == 2));
    }

    @Test
    void sameMissingQuantityPrefersFewerKindsAndThenBetterYield() {
        craft("two-kinds", TARGET, 1, consumed(TIN, 1), consumed(IRON, 1));
        craft("low-yield", TARGET, 1, consumed(COPPER, 2));
        craft("high-yield", TARGET, 2, consumed(COPPER, 2));
        ProductionPlan result = order(1, Map.of());
        assertEquals("high-yield", result.rootTree.recipe.recipeId);
        assertTopUp(result, Map.of(), Map.of(COPPER, 2));
    }

    @Test
    void guaranteedByproductIsAvailableToALaterStepAfterRestock() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1));
        add(new RecipeStep("press-pair", RecipeStep.Kind.GT_MACHINE, PRESS, 1, -1, 20,
                List.of(consumed(COPPER, 2)), List.of(), false, CORE, 1, List.of(new RecipeStep.ItemAmount(CASE, 1))));
        assertTopUp(order(1, Map.of()), Map.of(), Map.of(COPPER, 2));
    }

    @Test
    void smallSharedStockOrdersAgreeWithExhaustiveEnumeration() {
        List<ItemKey> metals = List.of(COPPER, TIN, IRON);
        int[] coreCost = {2, 4, 7};
        int[] caseCost = {2, 6, 3};
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1), consumed(WIRE, 1));
        for (int metal = 0; metal < metals.size(); metal++) {
            craft("core-" + metal, CORE, 1, consumed(metals.get(metal), coreCost[metal]));
            craft("case-" + metal, CASE, 1, consumed(metals.get(metal), caseCost[metal]));
        }

        for (int copper = 0; copper <= 6; copper++) {
            for (int tin = 0; tin <= 6; tin++) {
                for (int iron = 0; iron <= 6; iron++) {
                    Map<ItemKey, Integer> stock = Map.of(COPPER, copper, TIN, tin, IRON, iron);
                    int minimum = Integer.MAX_VALUE;
                    for (int core = 0; core < metals.size(); core++) {
                        for (int casing = 0; casing < metals.size(); casing++) {
                            int missing = 1; // 每笔订单都缺一根线，保证比较的是缺料路线。
                            for (int item = 0; item < metals.size(); item++) {
                                int required = (item == core ? coreCost[core] : 0) + (item == casing ? caseCost[casing] : 0);
                                missing += Math.max(0, required - stock.get(metals.get(item)));
                            }
                            minimum = Math.min(minimum, missing);
                        }
                    }
                    ProductionPlan result = order(1, stock);
                    assertEquals(minimum, result.missing.stream().mapToInt(gap -> gap.missingCount).sum(),
                            () -> stock + " -> " + result.summary);
                }
            }
        }
    }

    @Test
    void partialSurplusDoesNotHideTheUncoveredMaterial() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(WIRE, 3));
        add(new RecipeStep("with-wire", RecipeStep.Kind.GT_MACHINE, PRESS, 1, -1, 20,
                List.of(consumed(COPPER, 1)), List.of(), false, CORE, 1, List.of(new RecipeStep.ItemAmount(WIRE, 1))));
        Map<ItemKey, Integer> stock = Map.of(WIRE, 1);
        ProductionPlan blocked = order(1, stock);
        RecipeTreeNode wire = blocked.rootTree.children.get(1);
        assertEquals(1, wire.fromStockCount);
        assertEquals(1, wire.fromEarlierStages);
        assertTopUp(blocked, stock, Map.of(COPPER, 1, WIRE, 1));
    }

    @Test
    void aPartialStackOfBlocksDoesNotTurnTheRestIntoARequestForMoreBlocks() {
        ItemKey block = ItemKey.of("test:metal_block");
        craft("unpack", TARGET, 9, consumed(block, 1));
        craft("forward", TARGET, 1, consumed(TIN, 1));
        Map<ItemKey, Integer> stock = Map.of(block, 1);
        ProductionPlan blocked = order(10, stock);
        assertEquals("forward", blocked.rootTree.recipe.recipeId);
        assertTopUp(blocked, stock, Map.of(TIN, 10));

        ProductionPlan enoughBlocks = order(9, stock);
        assertTrue(enoughBlocks.success, enoughBlocks.summary);
        assertEquals("unpack", enoughBlocks.rootTree.recipe.recipeId);
    }

    @Test
    void splittingAnIngotIntoNuggetsIsAValidForwardRoute() {
        ItemKey ingot = ItemKey.of("test:iron_ingot");
        ItemKey nugget = ItemKey.of("test:iron_nugget");
        craft("assembly", TARGET, 1, consumed(nugget, 5));
        craft("split", nugget, 9, consumed(ingot, 1));
        assertTopUp(order(1, Map.of()), Map.of(), Map.of(ingot, 1));
    }

    @Test
    void existingFinishedItemsAreSubtractedOnlyOnceWhenFillingToATarget() {
        ProductionPlan blocked = ProductionPlanner.plan(TARGET, 5, false, Map.of(TARGET, 2),
                List.of(LV), source, Map.of(), null, null);
        assertFalse(blocked.success);
        assertEquals(1, blocked.missing.size());
        assertEquals(3, blocked.missing.get(0).missingCount);
    }

    @Test
    void canSaveAStockedSubstituteForAnotherStepByCraftingItsAlternative() {
        craft("assembly", TARGET, 1, consumed(CORE, 1), consumed(CASE, 1), consumed(WIRE, 1));
        craft("core", CORE, 1, IngredientSpec.consumedAny(List.of(COPPER, TIN), 1, "Metal"));
        craft("case", CASE, 1, consumed(COPPER, 1));
        craft("replace-copper", COPPER, 1, consumed(IRON, 16));
        craft("make-tin", TIN, 1, consumed(IRON, 1));
        Map<ItemKey, Integer> stock = Map.of(COPPER, 1, IRON, 1);
        assertTopUp(order(1, stock), stock, Map.of(WIRE, 1));
    }

    @Test
    void bulkStorageAndManyCandidatesStillGiveAReproducibleRoute() {
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        for (int i = 0; i < 2048; i++) stock.put(ItemKey.of("test:stored", i), 64);
        for (int i = 0; i < 96; i++) {
            craft("expensive-" + i, TARGET, 1, consumed(ItemKey.of("test:raw", i), 32));
        }
        craft("efficient", TARGET, 2, consumed(COPPER, 1));
        assertTopUp(order(4, stock), stock, Map.of(COPPER, 2));
    }

    @Test
    void equivalentWashPrefersAnInstalledMachineButKeepsCauldronAsFallback() {
        RecipeStep wash = add(new RecipeStep("wash", RecipeStep.Kind.CAULDRON_WASH, "gt.recipe.cauldron",
                0, -1, 10, List.of(consumed(IRON, 1)), List.of(), false, TARGET, 1, List.of()));
        RecipeStep spin = add(new RecipeStep("spin", RecipeStep.Kind.GT_MACHINE, "gt.recipe.centrifuge",
                1, -1, 40, List.of(consumed(IRON, 1)), List.of(), false, TARGET, 1, List.of()));
        WorldStation cauldron = WorldStation.cauldron(new BlockPos3(1, 64, 0));
        WorldStation centrifuge = WorldStation.gtMachine(
                new BlockPos3(2, 64, 0), "gt.recipe.centrifuge", "LV", 1, 361, -1);
        List<WorldStation> stations = List.of(cauldron, centrifuge);
        ProductionPlan missing = ProductionPlanner.plan(TARGET, 1, Map.of(), stations, source);
        assertSame(spin, missing.rootTree.recipe);
        assertFalse(missing.rootTree.hasUnverifiedBranch);
        assertSame(spin, ProductionPlanner.plan(TARGET, 1, Map.of(IRON, 1), stations, source).rootTree.recipe);
        assertSame(wash, ProductionPlanner.plan(TARGET, 1, Map.of(), List.of(cauldron), source).rootTree.recipe);
        Map<String, String> pins = Map.of(TARGET.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(wash));
        assertEquals("wash", ProductionPlanner.plan(TARGET, 1, true, Map.of(), stations, source, pins).rootTree.recipe.recipeId);
    }
}
