package com.gtnhrts.production.recipe;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExactRecipeTagsTest {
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
