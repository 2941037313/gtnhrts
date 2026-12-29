package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class ComplexPlanRegressionTest {
    private final ItemKey product = ItemKey.of("test:product");
    private final ItemKey metal = ItemKey.of("test:metal");
    private final ItemKey water = ItemKey.fluid("water");
    private final Map<ItemKey, List<RecipeStep>> recipes = new HashMap<>();
    private final String id = "gt.recipe.chemicalreactor";

    private void recipe(ItemKey output, boolean machine, int chance, IngredientSpec... inputs) {
        recipes.put(output, List.of(new RecipeStep(output.displayName,
                machine ? RecipeStep.Kind.GT_MACHINE : RecipeStep.Kind.CRAFTING_2X2,
                machine ? id : "vanilla:crafting_table", machine ? 1 : 0, -1, 0, false, false,
                chance, 20, List.of(inputs), List.of(), false, output, 1, List.of())));
    }

    private ProductionPlan plan(int count, Map<ItemKey, Integer> stock, ItemKey cell) {
        WorldStation reactor = WorldStation.gtMachine(new BlockPos3(2, 64, 0), id, "Reactor", 2, 361, -1);
        return ProductionPlanner.plan(product, count, true, stock, List.of(reactor),
                key -> recipes.getOrDefault(key, List.of()), Map.of(), cell);
    }

    @Test void wornToolsShareOneBudgetAcrossBranchesAndAllowReplacement() {
        ItemKey file = ItemKey.of("test:file"), panel = ItemKey.of("test:panel");
        IngredientSpec tool = IngredientSpec.tool(List.of(file), "file");
        recipe(product, false, 10000, tool, consumed(panel, 1));
        recipe(panel, false, 10000, tool, consumed(metal, 1));
        ProductionPlan shortPlan = plan(2, Map.of(file.withCraftUses(3), 1, metal, 3), null);
        assertFalse(shortPlan.success);
        Map<ItemKey, Integer> combined = new LinkedHashMap<>();
        ItemKey.mergeStock(combined, file.withCraftUses(3), 1);
        ItemKey.mergeStock(combined, file.withCraftUses(1), 1);
        combined.put(metal, 2);
        assertEquals(2, combined.get(file));
        assertTrue(plan(2, combined, null).success);
        recipe(file, false, 10000, consumed(metal, 1));
        ProductionPlan spare = plan(2, Map.of(file.withCraftUses(3), 1, metal, 3), null);
        assertTrue(spare.success, spare.summary);
        var replacement = spare.stages.stream().filter(s -> file.equals(s.recipe.primaryOutput)).findFirst().orElseThrow();
        assertTrue(spare.stages.stream().anyMatch(s -> s.requiredTools.contains(file)
                && s.dependsOn.contains(replacement.stageIndex)));
    }

    @Test void stockRefreshDetectsToolWearWithoutChangingMatchingIdentity() {
        var file = ItemKey.of("test:file");
        var before = Map.of(file.withCraftUses(3), 1);
        var after = Map.of(file.withCraftUses(2), 1);
        assertEquals(before, after);
        assertFalse(ItemKey.sameObservedStock(before, after));
        assertFalse(ItemKey.sameObservedStock(before, Map.of(file, 1)));
        assertTrue(ItemKey.sameObservedStock(after, Map.of(file.withCraftUses(2), 1)));
    }

    @Test void ovenWithFractionalOutputTriesASingleUniversalCellWhenReserveIsTooExpensive() {
        ItemKey oil = ItemKey.fluid("creosote"), cell = ItemKey.of("IC2:itemFluidCell", 0, "UFC");
        var oven = new RecipeStep("railcraft_coke_oven:fluid_0", RecipeStep.Kind.GT_MACHINE, "railcraft:coke_oven",
                0, -1, 100, List.of(consumed(metal, 1)), List.of(), false, oil, 500, List.of());
        var stage = new RecipeSearch.RawStage(oven, null, 3, 1500, Map.of(metal, 3), Map.of(), List.of(), Set.of());
        var attempts = FluidCellBootstrap.quantities(List.of(stage), List.of(), Map.of(), Map.of(), cell);
        assertTrue(attempts.contains(1), attempts.toString());
    }

    @Test void machineCatalystsDoNotUseWorkbenchDurability() {
        ItemKey mold = ItemKey.of("test:mold");
        recipe(product, true, 10000, IngredientSpec.tool(List.of(mold), "mold"), consumed(metal, 1));
        assertTrue(plan(12, Map.of(mold.withCraftUses(1), 1, metal, 12), null).success);
    }

    @Test void chancePaddingCannotStarveSibling() {
        ItemKey core = ItemKey.of("test:core"), frame = ItemKey.of("test:frame");
        recipe(product, false, 10000, consumed(core, 1), consumed(frame, 1));
        recipe(core, true, 8000, consumed(metal, 1));
        recipe(frame, false, 10000, consumed(metal, 3));
        for (int stock = 4; stock <= 7; stock++) {
            ProductionPlan order = plan(1, Map.of(metal, stock), null);
            assertTrue(order.success, order.summary);
            assertTrue(order.baseResourcesUsed.get(metal) <= stock);
            if (stock == 7) assertEquals(7, order.baseResourcesUsed.get(metal));
        }
        ProductionPlan shortOrder = plan(1, Map.of(metal, 3), null);
        assertFalse(shortOrder.success);
        assertEquals(1, shortOrder.missing.get(0).missingCount);
    }

    @Test void treeSaplingsKeepMetadataAndSkipGeneticVariants() {
        assertEquals(ItemKey.of("minecraft:sapling", 2), TreeFarmRecipes.sapling("minecraft:sapling:2"));
        assertNull(TreeFarmRecipes.sapling("Forestry:sapling:0"));
        assertNull(TreeFarmRecipes.sapling("unknown:name"));
        assertNull(TreeFarmRecipes.sapling("mod:tree:32767"));
    }

    @Test void rockBreakerRequiresABoundedRecipeAndARealCircuit() {
        assertNull(RockBreakerRecipes.step(1, 20, metal, false, product, 1));
        assertNull(RockBreakerRecipes.step(-1, 20, null, false, product, 1));
        var step = RockBreakerRecipes.step(6, 20, metal, true, product, 2);
        var breaker = WorldStation.gtMachine(new BlockPos3(1, 2, 3), RockBreakerRecipes.MACHINE, "Breaker", 1, 440, 6);
        var order = ProductionPlanner.plan(product, 5, true, Map.of(metal, 3), List.of(breaker),
                key -> key.equals(product) ? List.of(step) : List.of(), Map.of(), null);
        assertTrue(order.success, order.summary);
        assertEquals(3, order.baseResourcesUsed.get(metal));
        assertEquals(6, order.stages.get(0).recipe.requiredCircuit);
    }

    @Test void chancedInputsUseStockWithoutDiscountingTheWorkpiece() {
        ItemKey work = ItemKey.of("test:workpiece");
        recipe(product, true, 10000, consumed(metal, 1).withConsumptionChance(1000), consumed(work, 1));
        ProductionPlan limited = plan(10, Map.of(metal, 2, work, 10), null);
        assertTrue(limited.success, limited.summary);
        assertEquals(2, limited.baseResourcesUsed.get(metal));
        assertEquals(10, limited.baseResourcesUsed.get(work));
        assertEquals(10, limited.stages.get(0).expectedOutputCount);
        assertFalse(plan(10, Map.of(work, 10), null).success);
        assertFalse(plan(10, Map.of(metal, 10, work, 9), null).success);
        assertEquals(10, plan(10, Map.of(metal, 10, work, 10), null).baseResourcesUsed.get(metal));
    }

    @Test void chancedFluidStillNeedsOneFullBatchAndAFixedLimit() {
        recipe(product, true, 10000, consumed(water, 1000).withConsumptionChance(1000), consumed(metal, 1));
        assertTrue(plan(10, Map.of(metal, 10, water, 2000), null).success);
        assertFalse(plan(10, Map.of(metal, 10, water, 999), null).success);
        recipe(product, true, 10000, consumed(metal, 1).withConsumptionChance(1000));
        assertFalse(plan(10, Map.of(metal, 2), null).success);
    }

    @Test void consumptionInMainPlanDoesNotSupplyTransportCells() {
        ItemKey cell = ItemKey.of("IC2:itemFluidCell", 0, "UFC");
        recipe(product, true, 10000, consumed(cell, 2), consumed(water, 1000));
        recipe(cell, false, 10000, consumed(metal, 1));
        ProductionPlan order = plan(1, Map.of(cell, 2, water, 1000, metal, 64), cell);
        assertTrue(order.success);
        assertEquals(2, order.stages.stream().filter(s -> cell.equals(s.recipe.primaryOutput))
                .mapToInt(s -> s.expectedOutputCount).sum());
        assertTrue(order.fluidCellBootstrapStageIndex >= 0);
    }

    @Test void capacityOverflowIsExplainedAndIsNotReportedAsMissingMetal() {
        recipe(product, true, 10000, consumed(metal, 1), consumed(water, 16000));
        int count = ProductionPlanner.MAX_RAW_STAGES + 1;
        ProductionPlan order = plan(count, Map.of(metal, count, water, count * 16000), null);
        assertFalse(order.success);
        assertTrue(order.missing.isEmpty());
        assertTrue(order.availabilitySummary().contains(String.valueOf(ProductionPlanner.MAX_RAW_STAGES)), order.summary);
    }

    @Test void noTransportRecipeReportsOptionalShortfallAndDoesNotReserveMainInputsTwice() {
        ItemKey cell = ItemKey.of("IC2:itemFluidCell", 0, "UFC");
        recipe(product, true, 10000, consumed(metal, 1), consumed(water, 1000));
        recipe(cell, false, 10000, consumed(metal, 1));
        ProductionPlan order = plan(1, Map.of(metal, 1, water, 1000), cell);
        assertTrue(order.success);
        assertEquals(1, order.baseResourcesUsed.get(metal));
        assertEquals(-1, order.fluidCellBootstrapStageIndex);
        assertTrue(order.summary.contains("周转单元") || order.summary.contains("transport cells"));
    }

    @Test void capacityOnlyChunksHaveNoArtificialDependency() {
        recipe(product, true, 10000, consumed(metal, 1), consumed(water, 1000));
        for (int count : new int[]{1025, 1024}) {
            ProductionPlan order = plan(count, Map.of(metal, count, water, count * 1000), null);
            assertTrue(order.success, order.summary);
            assertEquals((count + 15) / 16, order.stages.size());
            assertTrue(order.stages.stream().allMatch(s -> s.batches <= 16 && s.dependsOn.isEmpty()));
        }
    }
}
