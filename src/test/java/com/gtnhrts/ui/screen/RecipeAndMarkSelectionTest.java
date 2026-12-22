package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RecipeAndMarkSelectionTest {
    @Test
    void cardHintIsLocalToTheManualPickerAndExplicitLibrarySelectionTakesPrecedence() {
        var picker = new LiquidOverlays();
        var widgets = new LiquidWidgets();
        var shelf = ItemKey.of("minecraft:bookshelf");
        picker.openQuantityPickerHeadless(widgets, shelf, null);
        picker.setManualRecipeHint("gt.recipe.assembler");
        assertEquals("gt.recipe.assembler", picker.manualRecipePin());
        picker.openQuantityPickerHeadless(widgets, shelf, null);
        assertEquals("", picker.manualRecipePin());
        picker.openQuantityPickerHeadless(widgets, shelf, "vanilla:crafting_table");
        picker.setManualRecipeHint("gt.recipe.assembler");
        assertEquals("vanilla:crafting_table", picker.manualRecipePin());
    }

    @Test
    void pressingEnterUsesTheCurrentCardAndDoesNotLeakIntoTheNextOrder() {
        var queue = ProductionQueue.get();
        var picker = new LiquidOverlays();
        var widgets = new LiquidWidgets();
        var shelf = ItemKey.of("minecraft:bookshelf");
        queue.clear();
        try {
            picker.openQuantityPickerHeadless(widgets, shelf, null);
            picker.setManualRecipeHint("gt.recipe.assembler");
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, false, null));
            var manual = queue.getSelectedEntry();
            assertTrue(manual.isManualTree());
            assertEquals("gt.recipe.assembler", queue.getEffectivePinnedRecipes(manual).get(shelf.canonicalKey()));
            picker.openQuantityPickerHeadless(widgets, shelf, null);
            picker.setManualRecipeHint("gt.recipe.assembler");
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, true, null));
            var automatic = queue.getSelectedEntry();
            assertNotSame(manual, automatic);
            assertFalse(automatic.isManualTree());
            assertNull(automatic.getPinnedRecipeOverride());
            picker.openQuantityPickerHeadless(widgets, shelf, "vanilla:crafting_table");
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, true, null));
            assertEquals("vanilla:crafting_table", queue.getSelectedEntry().getPinnedRecipeOverride());
            assertEquals("gt.recipe.assembler", queue.getEffectivePinnedRecipes(manual).get(shelf.canonicalKey()));
        } finally {
            queue.clear();
        }
    }

    @Test
    void librarySearchCombinesNameKeySourceAndMachine() {
        assertTrue(PatternEditor.matches(" 书架   组装机 ", "书架", "minecraft:bookshelf", "收藏 · 组装机 T1"));
        assertTrue(PatternEditor.matches("MINECRAFT 样板", "书架", "minecraft:bookshelf", "样板 · 工作台"));
        assertFalse(PatternEditor.matches("收藏 工作台", "书架", "minecraft:bookshelf", "样板 · 工作台"));
    }

    @Test
    void locateUsesOnlyTheSelectedBoxOrSingleBlock() {
        var b = new BlockPos3(-2, 64, 7);
        var one = new StorageListRow(StorageListRow.Kind.WHITELIST, b, null).highlightBounds();
        assertTrue(one.contains(b));
        assertFalse(one.contains(b.offset(1, 0, 0)));
        var box = new Region("test", 14, 70, 6, 1, 60, -5);
        assertSame(box, new StorageListRow(StorageListRow.Kind.MACHINE_DENY, null, box).highlightBounds());
    }
}
