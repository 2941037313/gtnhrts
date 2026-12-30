package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RecipeAlternativesTest {
    final ItemKey iron = ItemKey.of("minecraft:anvil", 0);
    final ItemKey steel = ItemKey.of("test:steel", 0);
    final ItemKey target = ItemKey.of("test:machine");
    final IngredientSpec anvils = IngredientSpec.consumedAny(List.of(steel, iron), 1, "craftingAnvil");

    private RecipeStep recipe(IngredientSpec... inputs) {
        return new RecipeStep("craft", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(inputs), List.of(), false, target, 1, List.of());
    }

    private RecipeTreeNode tree(RecipeStep recipe, RecipeTreeNode... children) {
        return new RecipeTreeNode(target, 1, 0, 1, recipe, null, 1, false, false, "", List.of(children));
    }

    @Test void defaultAndMenuPreferMostStockButKeepExplicitSelection() {
        var step = recipe(anvils);
        var stock = Map.of(steel, 2, iron, 19);
        var draft = new PatternInputs(step, List.of(step), null, null, stock);
        assertEquals(iron, draft.get(0));
        assertEquals(List.of(iron), PinnedRecipeSpec.narrowStepToPinnedInputs(step, draft.pin()).inputs.get(0).alternatives);
        String pin = PinnedRecipeSpec.encodePatternChoice(step, Map.of(0, steel), false, null);
        assertEquals(steel, new PatternInputs(step, List.of(step), pin, null, stock).get(0));
        var plan = ProductionPlanner.plan(target, 1, stock, List.of(), key -> key.equals(target) ? List.of(step) : List.of());
        assertEquals(iron, plan.rootTree.children.get(0).item);
        var generic = ItemKey.of("dreamcraft:CircuitHV", 0);
        var processor = new ItemKey("test:cpu", 1, "CPU", Set.of("circuitAdvanced"));
        var bill = new RecipeStock(Map.of(processor, 26)).bill(recipe(IngredientSpec.consumed(generic, 2)), 1);
        assertEquals(26, bill.preview().available());
        assertEquals(processor, bill.preview().key());
    }

    @Test void switchSecondOfEqualSlotsWithoutChangingFirstOrStockRules() {
        var step = recipe(anvils, anvils, IngredientSpec.circuit(3));
        var left = RecipeTreeNode.fromStock(steel, 1, false);
        var right = RecipeTreeNode.fromStock(steel, 1, false);
        var root = tree(step, left, right);
        var pin = PinnedRecipeSpec.withStockOnlyInputs(PinnedRecipeSpec.encodeIndexedChoice(step), Set.of(steel.canonicalKey()));
        assertSame(root, RecipeAlternatives.parent(root, right));
        var bar = RecipeAlternatives.collect(root, right, step, pin, Map.of(iron, 12));
        assertEquals(1, bar.slot());
        assertEquals(iron, bar.options().get(0).item());
        assertTrue(bar.options().get(1).selected());
        var filtered = bar.visible(item -> true);
        assertEquals(1, filtered.options().size());
        assertEquals(iron, filtered.options().get(0).item());
        assertNotNull(filtered.pin(filtered.options().get(0)));
        var next = bar.pin(bar.options().get(0));
        assertNotNull(next);
        assertEquals(Set.of(steel.canonicalKey()), PinnedRecipeSpec.stockOnlyInputs(next));
        var focused = PinnedRecipeSpec.narrowStepToPinnedInputs(step, next);
        assertSame(anvils, focused.inputs.get(0));
        assertEquals(List.of(iron), focused.inputs.get(1).alternatives);
        assertTrue(focused.inputs.get(2).isProgrammedCircuit);
        var second = PinnedRecipeSpec.switchInput(step, next, 0, steel);
        var both = PinnedRecipeSpec.narrowStepToPinnedInputs(step, second);
        assertEquals(List.of(steel), both.inputs.get(0).alternatives);
        assertEquals(List.of(iron), both.inputs.get(1).alternatives);
    }

    @Test void wildcardChoicesScrollWithinBoundsAndFixedInputsHaveNoStrip() {
        var child = RecipeTreeNode.fromStock(iron, 1, false);
        var fixed = recipe(IngredientSpec.consumed(iron, 1));
        assertNull(RecipeAlternatives.collect(tree(fixed, child), child, fixed, null, Map.of()));
        var wildcard = recipe(IngredientSpec.consumed(ItemKey.of(iron.registryId, ItemKey.WILDCARD_META), 1));
        var bar = RecipeAlternatives.collect(tree(wildcard, child), child, wildcard, null,
                Map.of(ItemKey.of(iron.registryId, 1), 3, ItemKey.of(iron.registryId, 2), 7));
        assertEquals(3, bar.options().size());
        var stock = new java.util.LinkedHashMap<ItemKey, Integer>();
        stock.put(iron, 1);
        stock.put(ItemKey.of(iron.registryId, 2), 7);
        var plan = ProductionPlanner.plan(target, 1, stock, List.of(),
                item -> item.equals(target) ? List.of(wildcard) : List.of());
        assertEquals(2, plan.rootTree.children.get(0).item.meta);
        int x = RecipeAlternatives.menuLeft(1, 8, 500, 452);
        var box = bar.layout(x, 20, 80, 100);
        assertEquals(8, box.left());
        assertTrue(x + 452 <= 500);
        assertEquals(1, box.first());
        assertTrue(box.height() <= 80);
        assertTrue(box.contains(x - 1, 20));
        assertFalse(box.contains(x, 20));
    }
}
