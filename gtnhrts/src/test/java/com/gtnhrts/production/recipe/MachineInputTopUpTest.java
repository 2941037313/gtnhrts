package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class MachineInputTopUpTest {
    private static final ItemKey COPPER = ItemKey.of("gregtech:gt.metaitem.01", 2035);
    private static final ItemKey TIN = ItemKey.of("gregtech:gt.metaitem.01", 2057);
    private static final ItemKey BRONZE = ItemKey.of("gregtech:gt.metaitem.01", 11300);
    private static final ItemKey IC2_BRONZE = ItemKey.of("IC2:itemIngot", 2);
    private static final ItemKey DIE = ItemKey.of("gregtech:gt.metaitem.01", 32360);
    private static final ItemKey PIPE = ItemKey.of("gregtech:gt.blockmachines", 5122);
    private static final RecipeStep SMELT = new RecipeStep("smelt", RecipeStep.Kind.GT_MACHINE,
            "gt.recipe.alloysmelter", 1, -1, 100, List.of(consumed(COPPER, 3), consumed(TIN, 1)),
            List.of(), false, BRONZE, 4, List.of());
    private static final List<WorldStation> STATIONS = List.of(
            WorldStation.gtMachine(new BlockPos3(0, 64, 0), SMELT.machineId, "Alloy Smelter", 1, 101, -1),
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.extruder", "Extruder", 2, 102, -1));

    private static ProductionPlan pipes(int count, IngredientSpec ingots, Map<ItemKey, Integer> stock) {
        var extrude = new RecipeStep("pipe", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder", 2, -1, 10,
                List.of(ingots, IngredientSpec.nonConsumedCatalyst(DIE)), List.of(), false, PIPE, 1, List.of());
        IRecipeSource source = key -> List.of(extrude, SMELT).stream()
                .filter(recipe -> recipe.primaryOutput.matches(key)).toList();
        return ProductionPlanner.plan(PIPE, count, true, stock, STATIONS, source, Map.of());
    }

    @Test
    void bronzePipesUseAllIdenticalIngotsAndOnlySmeltTheDeficit() {
        // 历史订单中先后用过 8 块与 44 块现货，每炉出 4 锭，每根管吃 3 锭。
        for (int onHand : List.of(8, 44, 1, 2, 3, 89, 95)) {
            int heats = (96 - onHand + 3) / 4;
            var stock = Map.of(COPPER, 3 * heats, TIN, heats, DIE, 1, BRONZE, onHand);
            var plan = pipes(32, consumed(BRONZE, 3), stock);
            assertTrue(plan.success, "stock=" + onHand + " " + plan.summary);
            assertEquals(2, plan.stages.size());
            assertEquals(heats, plan.stages.get(0).batches);
            assertEquals(Map.of(COPPER, 3 * heats, TIN, heats), plan.stages.get(0).consumedInputs);
            assertEquals(Map.of(BRONZE, 96), plan.stages.get(1).consumedInputs);
            assertEquals(onHand, plan.baseResourcesUsed.get(BRONZE));
            assertEquals(onHand, plan.rootTree.children.stream().filter(n -> BRONZE.equals(n.item))
                    .mapToInt(n -> n.fromStockCount).sum());
        }
    }

    @Test
    void realOreDictionaryChoicesCanTopUpTheSameVariantWithoutMixingThem() {
        var input = IngredientSpec.consumedAny(List.of(IC2_BRONZE, BRONZE), 3, "ingotBronze");
        for (int onHand : List.of(8, 44)) {
            int heats = (96 - onHand) / 4;
            var stock = Map.of(BRONZE, onHand, COPPER, 3 * heats, TIN, heats, DIE, 1);
            var plan = pipes(32, input, stock);
            assertTrue(plan.success, plan.summary);
            assertEquals(heats, plan.stages.get(0).batches);
            assertEquals(Map.of(BRONZE, 96), plan.stages.get(1).consumedInputs);
            assertEquals(onHand, plan.baseResourcesUsed.get(BRONZE));
        }
        var wrongVariant = Map.of(IC2_BRONZE, 2, COPPER, 3, TIN, 1, DIE, 1);
        assertFalse(pipes(2, input, wrongVariant).success);
    }

    @Test
    void actualShortageCannotBeFilledByRounding() {
        var plan = pipes(32, consumed(BRONZE, 3), Map.of(COPPER, 65, TIN, 22, DIE, 1, BRONZE, 8));
        assertFalse(plan.success);
    }

    @Test
    void twoDifferentMaterialsCannotShareOneExtrusion() {
        ItemKey other = ItemKey.of("test:other_ingot");
        var stock = Map.of(other, 1, BRONZE, 2, DIE, 1);
        assertFalse(pipes(1, IngredientSpec.consumedAny(List.of(BRONZE, other), 3, "ingots"), stock).success);
    }
}
