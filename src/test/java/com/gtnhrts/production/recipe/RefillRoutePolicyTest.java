package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class RefillRoutePolicyTest {
    private static final ItemKey INGOT = tagged("ingotStainlessSteel");
    private static final ItemKey ORE = tagged("rawOreStainlessSteel");
    private static final ItemKey DUST = tagged("dustStainlessSteel");
    private static final ItemKey IRON = tagged("dustIron");
    private static final ItemKey CHROME = tagged("dustChrome");
    private static final ItemKey SOLDER = ItemKey.fluid("molten.solderingalloy");
    private static final ItemKey GRAVEL = ItemKey.of("minecraft:gravel");
    private static final ItemKey PART = ItemKey.of("test:soldered_part");
    private static final ItemKey CELL = ItemKey.of("IC2:itemFluidCell");
    private static final RecipeStep GRIND = new RecipeStep("grind", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
            1, -1, 20, List.of(IngredientSpec.consumedAny(List.of(INGOT, ORE), 1, "mixed")),
            List.of(), false, DUST, 1, List.of());
    private static final RecipeStep MIX = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "gt.recipe.mixer",
            1, -1, 20, List.of(consumed(IRON, 8), consumed(CHROME, 1)), List.of(), false, DUST, 9, List.of());
    private static final RecipeStep ASSEMBLE = new RecipeStep("assemble", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
            1, -1, 20, List.of(consumed(DUST, 1), consumed(GRAVEL, 1), consumed(SOLDER, 144)),
            List.of(), false, PART, 1, List.of());
    private static final RecipeStep CONTAINER = new RecipeStep("cell", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
            0, -1, 1, List.of(consumed(DUST, 1)), List.of(), false, CELL, 1, List.of());
    private static final List<WorldStation> STATIONS = List.of(
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), GRIND.machineId, "Macerator", 2, 101, -1),
            WorldStation.gtMachine(new BlockPos3(2, 64, 0), ASSEMBLE.machineId, "Assembler", 2, 102, -1),
            WorldStation.gtMachine(new BlockPos3(3, 64, 0), MIX.machineId, "Mixer", 2, 103, -1));
    private final RefillRoutes refills = new RefillRoutes();
    private final IRecipeSource source = new IRecipeSource() {
        @Override public List<RecipeStep> findRecipesProducing(ItemKey target) {
            if (target.equals(PART)) return List.of(ASSEMBLE);
            if (target.equals(DUST)) return List.of(GRIND, MIX);
            if (target.equals(CELL)) return List.of(CONTAINER);
            return List.of();
        }

        @Override public RefillRoutes refillRoutes() { return refills; }
    };

    private static ItemKey tagged(String tag) {
        return new ItemKey("test:" + tag, 0, tag, Set.of(tag));
    }

    private ProductionPlan refill(Map<ItemKey, Integer> available, Map<String, String> pins) {
        return refill(available, pins, Map.of());
    }

    private ProductionPlan refill(Map<ItemKey, Integer> available, Map<String, String> pins,
                                  Map<ItemKey, Integer> additional) {
        var missing = ProductionPlanner.planWithPreview(PART, 1, true, available, STATIONS, source, pins, CELL, null,
                null, () -> false);
        assertFalse(missing.success);
        var supplied = new LinkedHashMap<>(available);
        supplied.put(GRAVEL, 1);
        supplied.putAll(additional);
        var hint = refills.lookup(PART, 1, pins, supplied, STATIONS);
        assertNotNull(hint, missing.summary);
        assertTrue(hint.choices.containsKey(DUST.canonicalKey()));
        var plan = ProductionPlanner.planWithPreview(PART, 1, true, supplied, STATIONS, source, pins, CELL, null,
                ignored -> fail("Expected the verified refill route"), () -> false);
        assertTrue(plan.success, plan.summary);
        return plan;
    }

    @Test void anAutomaticRefillCanGrindBothOreAndIngotsForTheOrderAndTransportCells() {
        var plan = refill(Map.of(INGOT, 2, ORE, 1, SOLDER, 144), Map.of());
        assertEquals(2, plan.baseResourcesUsed.get(INGOT));
        assertEquals(1, plan.baseResourcesUsed.get(ORE));
        assertTrue(plan.stages.stream().anyMatch(stage -> stage.recipe.primaryOutput.equals(CELL)));
    }

    @Test void transportCellsMayUseANewlySuppliedAlternativeToTheReplayedRecipe() {
        var plan = refill(Map.of(ORE, 1, SOLDER, 144), Map.of(), Map.of(IRON, 8, CHROME, 1));
        assertFalse(plan.baseResourcesUsed.containsKey(INGOT));
        assertEquals(1, plan.baseResourcesUsed.get(ORE));
        assertEquals(8, plan.baseResourcesUsed.get(IRON));
        assertEquals(1, plan.baseResourcesUsed.get(CHROME));
        assertTrue(plan.stages.stream().anyMatch(stage -> stage.recipe.primaryOutput.equals(CELL)));
    }

    @Test void manuallySelectedInputsStillApplyToBothTheOrderAndTransportCells() {
        var pin = PinnedRecipeSpec.encodePatternChoice(GRIND, Map.of(0, INGOT), false);
        var plan = refill(Map.of(INGOT, 3, ORE, 3, SOLDER, 144), Map.of(DUST.canonicalKey(), pin));
        assertEquals(3, plan.baseResourcesUsed.get(INGOT));
        assertFalse(plan.baseResourcesUsed.containsKey(ORE));
        assertTrue(plan.stages.stream().anyMatch(stage -> stage.recipe.primaryOutput.equals(CELL)));
    }
}
