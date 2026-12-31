package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class ProductionWavesTest {
    static final ItemKey MG = ItemKey.of("test:magnesium");
    static final ItemKey SALT = ItemKey.of("test:magnesium_chloride");
    static final ItemKey FEED = ItemKey.fluid("titaniumtetrachloride");
    static final ItemKey HOT = ItemKey.of("test:hot");
    static final ItemKey COLD = ItemKey.of("test:cold");
    static final ItemKey EMPTY = ItemKey.of("IC2:itemFluidCell");
    static final RecipeStep HEAT = new RecipeStep("heat", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace",
            2, -1, 600, List.of(consumed(MG, 2), consumed(FEED, 1000)), List.of(), false, HOT, 1,
            List.of(new RecipeStep.ItemAmount(SALT, 6)));
    static final RecipeStep COOL = new RecipeStep("cool", RecipeStep.Kind.GT_MACHINE, "gt.recipe.vacuumfreezer",
            2, -1, 180, List.of(consumed(HOT, 1)), List.of(), false, COLD, 1, List.of());

    private static WorldStation multi(int x, RecipeStep recipe) {
        return new WorldStation(new BlockPos3(x, 64, 0), StationType.GT_MULTIBLOCK, recipe.machineId,
                recipe.recipeId, 3, 1, -1, 3600, false, List.of("gt:fl_in_mb=64000"),
                List.of(new BlockPos3(x, 64, 1)), List.of(new BlockPos3(x, 64, 2)),
                List.of(new BlockPos3(x, 64, 3)), List.of(new BlockPos3(x, 64, 4)));
    }

    private static RecipeSearch.RawStage raw(RecipeStep recipe, int batches, Map<ItemKey, Integer> inputs,
                                              Set<Integer> explicit) {
        return new RecipeSearch.RawStage(recipe, multi(0, recipe), batches, batches * recipe.primaryOutputCount,
                inputs, inputs, List.of(), explicit);
    }

    @Test void originalTwentyFourStepOrderKeepsReadyChemistryAndExposesOnlyDeliveredFreezerLots() {
        var ore = ItemKey.of("test:ore");
        var rutile = ItemKey.of("test:rutile");
        var carbon = ItemKey.of("test:carbon");
        var gas = ItemKey.fluid("chlorine");
        var process = new RecipeStep("ore", RecipeStep.Kind.GT_MACHINE, "recipe.gtneverreset.ore_processing",
                2, -1, 20, List.of(consumed(ore, 1)), List.of(), false, rutile, 2,
                List.of(new RecipeStep.ItemAmount(ItemKey.of("test:waste"), 4),
                        new RecipeStep.ItemAmount(ItemKey.of("test:extra"), 2)));
        var reaction = new RecipeStep("reaction", RecipeStep.Kind.GT_MACHINE, "gtnr.recipe.modern_chemical_reactor",
                3, -1, 400, List.of(consumed(rutile, 3), consumed(carbon, 2), consumed(gas, 4000)), List.of(),
                false, FEED, 1000, List.of());
        var steps = new ArrayList<RecipeSearch.RawStage>();
        for (int batches : List.of(96, 96, 96, 96, 96, 96, 46))
            steps.add(raw(process, batches, Map.of(ore, batches), Set.of()));
        for (int i = 0; i < 8; i++)
            steps.add(raw(reaction, 64, Map.of(rutile, 192, carbon, 128, gas, 256000), Set.of()));
        for (int i = 0; i < 8; i++)
            steps.add(raw(HEAT, 64, Map.of(MG, 128, FEED, 64000), Set.of()));
        steps.add(raw(COOL, 640, Map.of(HOT, 640), Set.of()));
        var inventory = Map.of(ore, 622, rutile, 292, carbon, 1024, gas, 2048000, MG, 1024, HOT, 128);
        var result = StageDependencies.resolve(steps, inventory, 0, Map.of(), false);
        var stages = result.stages();
        assertEquals(32, stages.size());
        assertTrue(stages.get(7).dependsOn.isEmpty());
        assertEquals(192, stages.get(7).consumedInputs.get(rutile));
        assertFalse(stages.get(8).dependsOn.isEmpty());
        assertEquals(Map.of(HOT, 128), stages.get(23).consumedInputs);
        assertTrue(stages.get(23).dependsOn.isEmpty());
        for (int i = 0; i < 8; i++) {
            assertEquals(Set.of(7 + i), stages.get(15 + i).dependsOn);
            assertEquals(Set.of(15 + i), stages.get(24 + i).dependsOn);
            assertEquals(64, stages.get(24 + i).batches);
            assertTrue(result.keepUnmerged()[24 + i]);
        }
    }

    @Test void halfARecipeWaitsForTheNextLotAndExplicitReferencesCoverEverySlice() {
        var pair = new RecipeStep("pairs", RecipeStep.Kind.GT_MACHINE, "gt.recipe.vacuumfreezer",
                2, -1, 180, List.of(consumed(HOT, 2)), List.of(), false, COLD, 1, List.of());
        var raw = List.of(raw(HEAT, 3, Map.of(MG, 6), Set.of()), raw(HEAT, 4, Map.of(MG, 8), Set.of()),
                raw(pair, 4, Map.of(HOT, 8), Set.of()), raw(HEAT, 1, Map.of(MG, 2), Set.of(2)),
                raw(COOL, 1, Map.of(HOT, 1), Set.of(3)));
        var stages = StageDependencies.resolve(raw, Map.of(HOT, 1, MG, 16), 0, Map.of(), false).stages();
        assertEquals(6, stages.size());
        assertEquals(Set.of(0), stages.get(2).dependsOn);
        assertEquals(Set.of(1), stages.get(3).dependsOn);
        assertEquals(2, stages.get(2).batches);
        assertEquals(2, stages.get(3).batches);
        assertEquals(Set.of(2, 3), stages.get(4).dependsOn);
        assertEquals(Set.of(4), stages.get(5).dependsOn);
    }

    @Test void freezerCanStartOnStockThenReceivesOneRealLotAtATime() {
        var row = new ProductionQueue.QueueEntry(COLD, null, 640, PinnedRecipeSpec.encodeIndexedChoice(COOL));
        var queue = new ProductionQueue();
        var stock = Map.of(HOT, 128, FEED, 640000, MG, 1280, EMPTY, 64);
        for (boolean use : List.of(true, false, true)) {
            row.setUseStock(HOT, use);
            row.selectRecipe(HOT, PinnedRecipeSpec.encodeIndexedChoice(HEAT));
            var plan = ProductionPlanner.plan(COLD, 640, true, stock, List.of(multi(0, HEAT), multi(8, COOL)),
                    k -> k.equals(COLD) ? List.of(COOL) : k.equals(HOT) ? List.of(HEAT) : List.of(),
                    queue.getEffectivePinnedRecipes(row), EMPTY);
            assertTrue(plan.success, () -> plan.missing.toString());
            var execution = new com.gtnhrts.production.execution.ProductionJob(plan).getPlan();
            var cooling = execution.stages.stream().filter(s -> s.recipe.primaryOutput.equals(COLD)).toList();
            assertEquals(640, cooling.stream().mapToInt(s -> s.batches).sum());
            assertEquals(use ? 128 : 0, cooling.stream().filter(s -> s.dependsOn.isEmpty()).mapToInt(s -> s.batches).sum());
            assertEquals(10, cooling.stream().filter(s -> !s.dependsOn.isEmpty()).findFirst().orElseThrow().batches);
            var hot = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(HOT)).toList();
            var cold = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(COLD)).toList();
            int required = use ? 512 : 640;
            assertEquals(required / 64, hot.size());
            assertEquals(required * 2, plan.baseResourcesUsed.get(MG));
            assertEquals(required * 1000, plan.baseResourcesUsed.get(FEED));
            assertEquals(required * 6, hot.stream().mapToInt(s -> s.actualExtraOutputs().get(0).count).sum());
            assertEquals(640, cold.stream().mapToInt(s -> s.expectedOutputCount).sum());
            assertEquals(640, cold.stream().mapToInt(s -> s.consumedInputs.get(HOT)).sum());
            assertEquals(use ? 128 : 0, cold.stream().filter(s -> s.dependsOn.isEmpty()).mapToInt(s -> s.batches).sum());
            for (var source : hot) {
                assertEquals(64, cold.stream().filter(s -> s.dependsOn.equals(Set.of(source.stageIndex)))
                        .mapToInt(s -> s.batches).sum());
            }
        }
    }
}
