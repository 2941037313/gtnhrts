package com.gtnhrts.production.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecipeMultiplicityTest {
    private static final ItemKey HAMMER = ItemKey.of("gregtech:gt.metatool.01", 12, "锻造锤");
    private static final ItemKey BLANK = ItemKey.of("test:blank");
    private static final ItemKey MOLD = ItemKey.of("gregtech:gt.ggfab.d1", 34);
    private static final ItemKey SOURCE = ItemKey.of("test:iron");
    private static final IngredientSpec TOOL = IngredientSpec.nonConsumedCatalyst(HAMMER);
    private static final IngredientSpec INPUT = IngredientSpec.consumed(BLANK, 1);

    private static RecipeStep craft(String id, ItemKey out, IngredientSpec... inputs) {
        return new RecipeStep("craft:" + id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(inputs), List.of(inputs), true, out, 1, List.of());
    }

    private static RecipeStep gt(int id, int circuit, ItemKey in) {
        return new RecipeStep("gt:gt.recipe.extruder:" + id, RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                1, circuit, 20, List.of(IngredientSpec.consumed(in, 1)), List.of(), false, MOLD, 1, List.of());
    }

    @Test void indexNumbersDoNotMultiplyCardsOrCheckmarks() {
        var a = gt(0, 1, BLANK);
        var b = gt(1, 1, BLANK);
        var c = craft("0", MOLD, TOOL, INPUT);
        var d = craft("1", MOLD, TOOL, INPUT);
        var mixed = craft("2", MOLD, IngredientSpec.tool(List.of(HAMMER, SingleUseToolsTest.ONCE), "tool"), INPUT);
        var cards = ProductionPlanner.treeRecipeChoices(MOLD, item -> List.of(a, b, c, d, gt(2, 2, BLANK),
                gt(3, 1, SOURCE), mixed), List.of());
        assertEquals(5, cards.recipes().size());
        assertEquals(2, cards.matchingCount());
        assertSame(c, cards.selected(d, null));
        assertSame(a, cards.selected(null, PinnedRecipeSpec.encodeIndexedChoice(b)));
        assertEquals(1, cards.recipes().stream().filter(s -> s.sameIndexedRecipe(b)).count());
        assertTrue(cards.recipes().stream().anyMatch(RecipeStep::usesDisposableTool));
    }

    @Test void nineSteelHullRoutesRegisteredTwiceHaveOneSelectedCard() {
        var machines = List.of("extruder", "steam", "bender", "bender", "forming", "forming", "solidifier");
        var all = new java.util.ArrayList<RecipeStep>();
        for (int i = 0; i < 18; i++) {
            int method = i / 2;
            if (method >= 7) {
                all.add(craft(i + ":steel", MOLD, method == 7 ? TOOL : IngredientSpec.nonConsumedCatalyst(SOURCE), INPUT));
            } else {
                String machine = "gt.recipe." + machines.get(method);
                all.add(new RecipeStep("gt:" + machine + ":" + i + ":steel", RecipeStep.Kind.GT_MACHINE,
                        machine, 1, method % 2, 20, List.of(INPUT), List.of(), false, MOLD, 1, List.of()));
            }
        }
        var cards = ProductionPlanner.treeRecipeChoices(MOLD, key -> all, List.of());
        assertEquals(9, cards.recipes().size());
        for (int i = 0; i < 18; i += 2) {
            var duplicate = all.get(i + 1);
            var pin = PinnedRecipeSpec.encodeIndexedChoice(duplicate);
            assertSame(all.get(i), cards.selected(duplicate, pin));
            assertEquals(1, cards.recipes().stream().filter(step -> PinnedRecipeSpec.matchesExactRecipe(step, pin)).count());
        }
    }

    @Test void toolMaterialsLinesAndOptionalProductsRemainDistinct() {
        var raw = craft("0", HAMMER, INPUT);
        var oldPin = PinnedRecipeSpec.encodeIndexedChoice(raw);
        var iron = craft("1", HAMMER, INPUT).withToolMaterial("Iron", null);
        var steel = craft("2", HAMMER, INPUT).withToolMaterial("Steel", null);
        var tools = ProductionPlanner.treeRecipeChoices(HAMMER, key -> List.of(iron, steel), List.of());
        assertEquals(2, tools.recipes().size());
        assertSame(steel, tools.selected(steel, oldPin));
        assertNull(tools.selected(null, oldPin));
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(iron, PinnedRecipeSpec.encodeIndexedChoice(steel)));
        var first = new RecipeStep("line:one", RecipeStep.Kind.BLACKBOX_LINE, "factory", 0, -1, 20,
                List.of(INPUT), List.of(), false, MOLD, 1, List.of());
        var second = new RecipeStep("line:two", RecipeStep.Kind.BLACKBOX_LINE, "factory", 0, -1, 20,
                List.of(INPUT), List.of(), false, MOLD, 1, List.of());
        var a = gt(1, 1, BLANK).withProductsOf(this, 0, List.of(SOURCE));
        var b = gt(2, 1, BLANK).withProductsOf(this, 0, List.of(HAMMER));
        assertEquals(4, ProductionPlanner.diagnosticRecipeChoices(MOLD, key -> List.of(first, second, a, b)).size());
    }

    private static ProductionPlan plan(Map<ItemKey, Integer> stock, IRecipeSource recipes) {
        return ProductionPlanner.plan(MOLD, 1, true, stock,
                List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Bench")), recipes, Map.of(), null, null);
    }

    @Test void simultaneousSlotsRequireTwoPhysicalTools() {
        var grid = Arrays.asList(TOOL, null, null, INPUT, null, null, TOOL, null, null);
        var mold = new RecipeStep("craft:0:mold", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, List.of(TOOL, TOOL, INPUT), grid, true, MOLD, 1, List.of());
        IRecipeSource source = key -> key.equals(MOLD) ? List.of(mold) : List.of();
        for (int n = 0; n <= 2; n++) {
            var result = plan(Map.of(BLANK, 1, HAMMER, n), source);
            assertEquals(n == 2, result.success, result.summary);
            if (n == 2) assertEquals(List.of(HAMMER, HAMMER), result.stages.get(0).requiredTools);
            else {
                assertEquals(1, result.missing.size(), result.summary);
                assertEquals(HAMMER, result.missing.get(0).item);
                assertEquals(2 - n, result.missing.get(0).missingCount, result.summary);
            }
        }
    }

    @Test void craftOnlyTheSecondHammerAndWaitForIt() {
        var mold = craft("mold", MOLD, TOOL, INPUT, TOOL);
        var hammer = craft("hammer", HAMMER, IngredientSpec.consumed(SOURCE, 1));
        var result = plan(Map.of(BLANK, 1, HAMMER, 1, SOURCE, 1),
                key -> key.equals(MOLD) ? List.of(mold) : key.equals(HAMMER) ? List.of(hammer) : List.of());
        assertTrue(result.success, result.summary);
        assertEquals(2, result.stages.size());
        assertEquals(1, result.stages.get(0).batches);
        assertTrue(result.stages.get(1).dependsOn.contains(0));
        assertEquals(List.of(HAMMER, HAMMER), result.stages.get(1).requiredTools);
    }

    @Test void sequentialStagesReuseOneHammer() {
        var blank = craft("blank", BLANK, TOOL, IngredientSpec.consumed(SOURCE, 1));
        var mold = craft("mold", MOLD, TOOL, INPUT);
        var result = plan(Map.of(HAMMER, 1, SOURCE, 1),
                key -> key.equals(MOLD) ? List.of(mold) : key.equals(BLANK) ? List.of(blank) : List.of());
        assertTrue(result.success, result.summary);
        assertEquals(2, result.stages.size());
        for (var stage : result.stages) assertEquals(List.of(HAMMER), stage.requiredTools);
    }
}
