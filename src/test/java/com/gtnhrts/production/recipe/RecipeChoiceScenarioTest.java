package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.PinnedRecipeSpec.SlotInput;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 把 NEI 选材或机器限制传进真实订单求解，同时检查实际选用的库存与执行配方。 */
class RecipeChoiceScenarioTest {
    private static final ItemKey OAK = ItemKey.of("minecraft:planks", 0);
    private static final ItemKey SPRUCE = ItemKey.of("minecraft:planks", 1);
    private static final ItemKey PANEL = ItemKey.of("test:wood_panel");

    private static RecipeStep panel(IngredientSpec... inputs) {
        return new RecipeStep("craft:panel", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(inputs), Arrays.asList(inputs[0], inputs.length == 1 ? null : inputs[1], null, null),
                true, PANEL, 1, List.of());
    }

    private static ProductionPlan order(RecipeStep recipe, List<SlotInput> selected, Map<ItemKey,Integer> stock) {
        assertSame(recipe, PinnedRecipeSpec.findBestMatchingStep(List.of(recipe), "workbench", -1, selected));
        String pin = PinnedRecipeSpec.encodeWithFocusedInputs(recipe, selected);
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(recipe, pin), "刚选定的配方必须能读回");
        return ProductionPlanner.plan(PANEL, 1, true, stock, List.of(),
                key -> PANEL.equals(key) ? List.of(recipe) : List.of(), Map.of(PANEL.canonicalKey(), pin));
    }

    @Test void selectedWildcardSubtypeDoesNotSilentlySpendOtherWood() {
        RecipeStep recipe = panel(consumed(ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META), 1));
        List<SlotInput> card = List.of(SlotInput.single(SPRUCE, 1));
        ProductionPlan plan = order(recipe, card, Map.of(OAK, 64));
        assertFalse(plan.success, "手选云杉后，只有橡木时应该报缺料");
        assertTrue(plan.missing.stream().anyMatch(m -> SPRUCE.equals(m.item) && m.missingCount == 1), plan.summary);
    }

    @Test void selectedWildcardSubtypeReachesTheCraftingGrid() {
        RecipeStep recipe = panel(consumed(ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META), 1));
        ProductionPlan plan = order(recipe, List.of(SlotInput.single(SPRUCE, 1)), Map.of(SPRUCE, 1));
        assertTrue(plan.success, plan.summary);
        assertEquals(List.of(SPRUCE), plan.stages.get(0).recipe.craftingGrid.get(0).alternatives);
    }

    @Test void flexibleSlotCannotStealTheFixedSlotsMaterialRegardlessOfCardOrder() {
        RecipeStep recipe = panel(IngredientSpec.consumedAny(List.of(OAK, SPRUCE), 1, "plankWood"), consumed(OAK, 1));
        SlotInput fixed = SlotInput.single(OAK, 1);
        SlotInput chosen = SlotInput.single(SPRUCE, 1);
        for (var card : List.of(List.of(fixed, chosen), List.of(chosen, fixed))) {
            ProductionPlan plan = order(recipe, card, Map.of(OAK, 1, SPRUCE, 1));
            assertTrue(plan.success, plan.summary);
            assertEquals(Map.of(OAK, 1, SPRUCE, 1), plan.baseResourcesUsed);
            var grid = plan.stages.get(0).recipe.craftingGrid;
            assertEquals(List.of(SPRUCE), grid.get(0).alternatives);
            assertEquals(List.of(OAK), grid.get(1).alternatives);
        }
    }

    @Test void twoOverlappingOreSlotsKeepTheirOwnMaterialsOnTheGrid() {
        ItemKey birch = ItemKey.of("minecraft:planks", 2);
        RecipeStep recipe = panel(IngredientSpec.consumedAny(List.of(OAK, SPRUCE), 1, "oakOrSpruce"),
                IngredientSpec.consumedAny(List.of(OAK, birch), 1, "oakOrBirch"));
        var card = List.of(SlotInput.single(OAK, 1), SlotInput.single(SPRUCE, 1));
        ProductionPlan plan = order(recipe, card, Map.of(OAK, 1, SPRUCE, 1));
        assertTrue(plan.success, plan.summary);
        var grid = plan.stages.get(0).recipe.craftingGrid;
        assertEquals(List.of(SPRUCE), grid.get(0).alternatives);
        assertEquals(List.of(OAK), grid.get(1).alternatives);
    }

    @Test void repeatedCraftingCellsStillNarrowAnAggregatedIngredient() {
        IngredientSpec wildcard = consumed(ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META), 1);
        RecipeStep recipe = new RecipeStep("craft:board", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(consumed(wildcard.alternatives.get(0), 2)), Arrays.asList(wildcard, wildcard, null, null),
                true, PANEL, 1, List.of());
        var card = List.of(SlotInput.single(SPRUCE, 1), SlotInput.single(SPRUCE, 1));
        ProductionPlan plan = order(recipe, card, Map.of(SPRUCE, 2, OAK, 4));
        assertTrue(plan.success, plan.summary);
        assertEquals(Map.of(SPRUCE, 2), plan.baseResourcesUsed);
        var grid = plan.stages.get(0).recipe.craftingGrid;
        assertEquals(List.of(SPRUCE), grid.get(0).alternatives);
        assertEquals(List.of(SPRUCE), grid.get(1).alternatives);
    }

    @Test void identicalDisplayedWoodCanSupplyBothAnAggregatedAndAFixedSlot() {
        IngredientSpec board = IngredientSpec.consumedAny(List.of(SPRUCE, OAK), 1, "plankWood");
        IngredientSpec fixed = consumed(OAK, 1);
        RecipeStep recipe = new RecipeStep("craft:panel", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumedAny(board.alternatives, 2, board.label), fixed),
                Arrays.asList(board, board, fixed, null), true, PANEL, 1, List.of());
        SlotInput oak = SlotInput.single(OAK, 1);
        ProductionPlan plan = order(recipe, List.of(oak, oak, oak), Map.of(OAK, 3));
        assertTrue(plan.success, plan.summary);
        assertEquals(Map.of(OAK, 3), plan.baseResourcesUsed);
        var grid = plan.stages.get(0).recipe.craftingGrid;
        for (int i = 0; i < 3; i++) assertEquals(List.of(OAK), grid.get(i).alternatives);
        // 前两格是同一个聚合输入；一橡一云杉无法用一个选材键表示。
        assertNull(PinnedRecipeSpec.encodeWithFocusedInputs(recipe, List.of(oak, SlotInput.single(SPRUCE, 1), oak)));
    }

    private static final String CUTTER = "gt.recipe.cuttingsaw";
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final ItemKey DISTILLED = ItemKey.fluid("ic2distilledwater");
    private static final ItemKey SLICE = ItemKey.of("test:slice");
    private static final ItemKey FINISHED = ItemKey.of("test:assembly");

    private final List<RecipeStep> recipes = new ArrayList<>();
    private final List<WorldStation> stations = new ArrayList<>();

    private RecipeStep process(String machine, ItemKey output, int count, IngredientSpec... inputs) {
        stations.add(WorldStation.gtMachine(new BlockPos3(stations.size(), 64, 0), machine, machine, 2, 1, -1));
        var recipe = new RecipeStep(machine + ":" + recipes.size(), RecipeStep.Kind.GT_MACHINE,
                machine, 1, -1, 20, List.of(inputs), List.of(), false, output, count, List.of());
        recipes.add(recipe);
        return recipe;
    }

    @Test void focusedFluidIsStrictButAnIndexedRecipeStillAllowsEqualVolumeAlternatives() {
        ItemKey blank = ItemKey.of("test:blank");
        RecipeStep recipe = process(CUTTER, SLICE, 1, consumed(blank, 1),
                IngredientSpec.consumedAny(List.of(WATER, DISTILLED), 100, "coolant"));
        var card = List.of(SlotInput.single(blank, 1), SlotInput.single(DISTILLED, 100));
        assertSame(recipe, PinnedRecipeSpec.findBestMatchingStep(recipes, CUTTER, -1, card));
        String selected = PinnedRecipeSpec.encodeWithFocusedInputs(recipe, card);
        var locked = Map.of(SLICE.canonicalKey(), selected);
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(recipe, selected));
        IRecipeSource source = key -> SLICE.equals(key) ? recipes : List.of();
        var ordinaryOnly = Map.of(blank, 2, WATER, 200);
        ProductionPlan blocked = ProductionPlanner.plan(SLICE, 2, true, ordinaryOnly, stations, source, locked);
        assertFalse(blocked.success, "指定蒸馏水后不能用普通水替代");
        assertTrue(blocked.missing.stream().anyMatch(m -> DISTILLED.equals(m.item) && m.missingCount == 200), blocked.summary);
        ProductionPlan exact = ProductionPlanner.plan(SLICE, 2, true, Map.of(blank, 2, WATER, 200, DISTILLED, 200),
                stations, source, locked);
        assertTrue(exact.success, exact.summary);
        assertEquals(Map.of(blank, 2, DISTILLED, 200), exact.baseResourcesUsed);
        ProductionPlan flexible = ProductionPlanner.plan(SLICE, 2, true, ordinaryOnly, stations, source,
                Map.of(SLICE.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(recipe)));
        assertTrue(flexible.success, flexible.summary);
        assertEquals(ordinaryOnly, flexible.baseResourcesUsed);
    }

    @Test void pinningOnlyTheCutterStillAllowsStockedDistilledWater() {
        ItemKey blank = ItemKey.of("test:blank");
        ItemKey ingot = ItemKey.of("test:ingot");
        ItemKey mold = ItemKey.of("test:block_mold");
        ItemKey snow = ItemKey.of("minecraft:snow");
        ItemKey cell = ItemKey.of("IC2:itemCellEmpty#fluid=water");
        ItemKey empty = new ItemKey("IC2:itemCellEmpty", 0, "空单元", Set.of("cellEmpty"));
        process("gt.recipe.fluidsolidifier", snow, 1, IngredientSpec.nonConsumedCatalyst(mold), consumed(DISTILLED, 1000));
        process("gt.recipe.canner", cell, 1, consumed(snow, 1), consumed(empty, 1));
        process("gt.recipe.canner", WATER, 1000, consumed(cell, 1));
        process("gt.recipe.bender", blank, 1, consumed(ingot, 1));
        RecipeStep plain = process(CUTTER, SLICE, 1, consumed(blank, 1), consumed(WATER, 100));
        process(CUTTER, SLICE, 1, consumed(blank, 1), consumed(DISTILLED, 75));
        process("gt.recipe.chemicalreactor", FINISHED, 1, consumed(SLICE, 1));

        var stock = Map.of(ingot, 2, mold, 1, empty, 1, DISTILLED, 1000);
        IRecipeSource source = key -> recipes.stream().filter(s -> s.primaryOutput.equals(key)).toList();
        var explicit = ProductionPlanner.plan(FINISHED, 2, true, stock, stations, source,
                Map.of(SLICE.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(plain)));
        assertTrue(explicit.success, explicit.summary);
        assertEquals(1000, explicit.baseResourcesUsed.get(DISTILLED), "指定普通水时应保留制水工序");

        var byMachine = ProductionPlanner.plan(FINISHED, 2, true, stock, stations, source,
                Map.of(SLICE.canonicalKey(), CUTTER));
        assertTrue(byMachine.success, byMachine.summary);
        assertEquals(150, byMachine.baseResourcesUsed.get(DISTILLED), "只指定切割机时不应绕道制雪");
        assertEquals(3, byMachine.stages.size());
    }
}
