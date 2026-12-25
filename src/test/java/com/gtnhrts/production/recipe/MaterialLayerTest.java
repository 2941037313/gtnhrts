package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class MaterialLayerTest {
    private final ItemKey clay = ItemKey.of("test:clay");
    private final ItemKey clayDust = ItemKey.of("test:clay_dust");
    private final ItemKey brick = ItemKey.of("test:brick");
    private final ItemKey brickDust = ItemKey.of("test:tiny_brick_dust");
    private final ItemKey mixture = ItemKey.of("test:mixture");
    private final ItemKey block = ItemKey.of("test:firebrick");
    private final ItemKey empty = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired");
    private final ItemKey water = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater");
    private final String mill = "gt.recipe.macerator";
    private final List<WorldStation> stations = List.of(
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), mill, "Mill", 1, 2, -1),
            WorldStation.craftingStation(new BlockPos3(2, 64, 0), "Table"),
            WorldStation.waterSource(new BlockPos3(3, 64, 0)));
    private final RecipeStep clayMill = grind(clay, clayDust, 240);
    private final RecipeStep brickMill = grind(brick, brickDust, 20);
    private final RecipeStep fill = new RecipeStep("fill", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source", 0, -1,
            1, List.of(consumed(empty, 1)), List.of(), false, water, 1, List.of());

    private RecipeStep grind(ItemKey input, ItemKey output, int ticks) {
        return new RecipeStep("grind:" + output.registryId, RecipeStep.Kind.GT_MACHINE, mill, 1, -1, ticks,
                List.of(consumed(input, 1)), List.of(), false, output, 1, List.of());
    }

    private ProductionPlan plan(int count, Map<ItemKey, Integer> stock, RecipeStep... recipes) {
        var plan = ProductionPlanner.plan(block, count, stock, stations, wanted -> java.util.Arrays.stream(recipes)
                .filter(r -> r.primaryOutput.equals(wanted)).toList());
        assertTrue(plan.success, plan.summary);
        int layer = 0;
        for (var stage : plan.stages) {
            int index = stage.stageIndex;
            int expectedLayer = 0;
            for (int dep : stage.dependsOn) {
                assertTrue(dep >= 0 && dep < index);
                expectedLayer = Math.max(expectedLayer, plan.dependencyLayer(dep) + 1);
            }
            assertEquals(expectedLayer, plan.dependencyLayer(index));
            assertTrue(layer <= expectedLayer, plan.stages.toString());
            layer = expectedLayer;
        }
        return plan;
    }

    @Test void wetFirebricksConsolidateEachPowderWhileTheSameBucketCycles() {
        var craft = new RecipeStep("wet", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(consumed(clayDust, 2), consumed(brickDust, 4), consumed(water, 1)), List.of(),
                false, block, 1, List.of(new RecipeStep.ItemAmount(empty, 1)));
        var order = plan(36, Map.of(clay, 72, brick, 144, empty, 1), clayMill, brickMill, fill, craft);
        var powders = order.stages.stream().filter(s -> s.recipe.machineId.equals(mill)).toList();
        assertEquals(2, powders.size(), powders.toString());
        assertTrue(powders.stream().allMatch(s -> s.dependsOn.isEmpty()));
        assertEquals(72, order.baseResourcesUsed.get(clay));
        assertEquals(144, order.baseResourcesUsed.get(brick));
        assertEquals(1, order.baseResourcesUsed.get(empty));
        int previous = -1, fills = 0, crafts = 0;
        for (var stage : order.stages) {
            if (stage.recipe.machineId.equals(mill)) continue;
            if (previous >= 0) assertTrue(stage.dependsOn.contains(previous), stage.toString());
            if (stage.recipe.kind == RecipeStep.Kind.WATER_FILL) fills += stage.batches;
            else {
                crafts += stage.batches;
                for (var powder : powders) assertTrue(stage.dependsOn.contains(powder.stageIndex));
            }
            previous = stage.stageIndex;
        }
        assertEquals(36, fills);
        assertEquals(36, crafts);
    }

    @Test void capacityOnlyCraftWavesShareTheSameUpstreamBatch() {
        var craft = new RecipeStep("dry", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(consumed(clayDust, 4)), List.of(), false, block, 1, List.of());
        var order = plan(36, Map.of(clay, 144), clayMill, craft);
        assertEquals(4, order.stages.size());
        assertEquals(144, order.stages.get(0).batches);
        for (var stage : order.stages.subList(1, 4)) assertEquals(java.util.Set.of(0), stage.dependsOn);
    }

    @Test void anotherReadyRawMaterialRunsBeforeTheSecondStepOfALongerBranch() {
        var slow = grind(clayDust, mixture, 800);
        var craft = new RecipeStep("mix", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(consumed(mixture, 1), consumed(brickDust, 1)), List.of(), false, block, 1, List.of());
        var order = plan(1, Map.of(clay, 1, brick, 1), clayMill, brickMill, slow, craft);
        assertEquals(List.of(clayDust, brickDust, mixture, block),
                order.stages.stream().map(s -> s.recipe.primaryOutput).toList());
        assertEquals(java.util.Set.of(0), order.stages.get(2).dependsOn);
        assertEquals(java.util.Set.of(1, 2), order.stages.get(3).dependsOn);
    }
}
