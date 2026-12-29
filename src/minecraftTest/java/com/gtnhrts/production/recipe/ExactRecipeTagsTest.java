package com.gtnhrts.production.recipe;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExactRecipeTagsTest {
    @Test void controllerAlternativesKeepDifferentImprintsAndIgnoreRegistrationOrder() {
        var first = new ItemStack(new Item(), 1, 5);
        first.setTagCompound(new NBTTagCompound());
        first.getTagCompound().setInteger("imprint", 1);
        var second = first.copy();
        second.getTagCompound().setInteger("imprint", 2);
        var out = ItemKey.of("test:circuit");
        java.util.function.Function<ItemStack, RecipeStep> recipe = stack ->
                new RecipeStep("gt:bw.recipe.cal:0", RecipeStep.Kind.GT_MACHINE, "bw.recipe.cal", 2, -1, 20,
                        List.of(IngredientSpec.consumed(ItemKey.of("test:board"), 1)), List.of(), false,
                        out, 1, List.of()).withControllerItems(List.of(stack));
        var a = recipe.apply(first);
        var b = recipe.apply(second);
        var choices = ProductionPlanner.diagnosticRecipeChoices(out, key -> List.of(a, recipe.apply(first.copy()), b));
        assertEquals(List.of(a, b), choices);
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(a, PinnedRecipeSpec.encodeIndexedChoice(b)));
    }

    @Test void differentNbtNeverCountsAsTheRequestedVariant() {
        Item item = new Item();
        ItemStack a = new ItemStack(item, 1, 4);
        a.setTagCompound(new NBTTagCompound());
        a.getTagCompound().setInteger("mode", 3);
        ItemStack b = a.copy();
        b.getTagCompound().setInteger("mode", 7);
        assertTrue(ExactRecipeTags.register(a, b));
        String tag = ExactRecipeTags.suffix(a);
        assertTrue(tag.startsWith("#nbt="));
        assertNotEquals(tag, ExactRecipeTags.suffix(b));
        ItemKey key = ItemKeyAdapter.fromStack(a);
        assertTrue(ItemKeyAdapter.stackMatches(a.copy(), key));
        assertFalse(ItemKeyAdapter.stackMatchesRecipeOutput(b, key));
        assertFalse(ItemKeyAdapter.stackMatches(new ItemStack(item, 1, 4), key));
        ItemStack restored = new ItemStack(item, 1, 4);
        assertTrue(ExactRecipeTags.restore(restored, tag));
        restored.getTagCompound().setInteger("mode", 8);
        assertEquals("", ExactRecipeTags.suffix(restored));
        assertEquals(tag, ExactRecipeTags.suffix(a));
        assertFalse(ExactRecipeTags.restore(restored, "#nbt=unknown"));
    }

    @Test void circuitProgrammingOnlyUsesBlankInputAndNeverReconfiguresOwnedCircuits() {
        String id = "gregtech:gt.integrated_circuit";
        ItemKey blank = ItemKey.of(id), target = ItemKey.of(id, 7), other = ItemKey.of(id, 12);
        var wildcard = IngredientSpec.consumedAny(List.of(ItemKey.of(id, ItemKey.WILDCARD_META), blank, other), 1, id);
        var driver = IngredientSpec.tool(List.of(GtCraftTools.Role.SCREWDRIVER.key()), "screwdriver");
        var grid = java.util.Arrays.asList(driver, null, wildcard);
        CraftingRecipeReader.selectBlankCircuit(grid, target);
        assertEquals(List.of(blank), grid.get(2).alternatives);
        assertFalse(grid.get(2).accepts(other));
        assertFalse(grid.get(2).accepts(target));
        assertSame(driver, grid.get(0));
        assertNull(grid.get(1));
        grid.set(2, wildcard);
        CraftingRecipeReader.selectBlankCircuit(grid, blank);
        assertSame(wildcard, grid.get(2));
        grid.set(0, IngredientSpec.tool(List.of(GtCraftTools.Role.FILE.key()), "file"));
        CraftingRecipeReader.selectBlankCircuit(grid, target);
        assertSame(wildcard, grid.get(2));
    }

    public static class Grid {
        public int width = 2, height = 2;
        public Object[] input = {new ItemStack(new Item()), null, null, List.of(new ItemStack(new Item()))};
        public Object[] getInput() { return input; }
    }

    public static class ShapelessGrid extends Grid {}

    @Test void customGridRequiresEveryOccupiedSlotToBeUnderstood() {
        Grid grid = new Grid();
        var valid = CraftingRecipeReader.readCustomGrid(grid);
        assertTrue(valid.shaped());
        assertNull(valid.slots().get(1));
        grid.input[2] = 7;
        assertNull(CraftingRecipeReader.readCustomGrid(grid));
        grid.input[2] = null;
        grid.width = 3;
        assertNull(CraftingRecipeReader.readCustomGrid(grid));
        ShapelessGrid loose = new ShapelessGrid();
        loose.input = new Object[]{new ItemStack(new Item())};
        assertFalse(CraftingRecipeReader.readCustomGrid(loose).shaped());
    }
}
