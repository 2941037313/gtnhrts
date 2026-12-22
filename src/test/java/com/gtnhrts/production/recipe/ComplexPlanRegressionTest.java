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
