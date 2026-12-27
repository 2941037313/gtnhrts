package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RecipeAndMarkSelectionTest {
    @Test
    void manualAndQueuedOrdersKeepTheirOwnCardAndLeaveItemOrdersAutomatic() {
        var queue = ProductionQueue.get();
        var tree = new java.util.concurrent.atomic.AtomicReference<ProductionQueue.QueueEntry>();
        var picker = new LiquidOverlays(tree::set);
        var widgets = new LiquidWidgets();
        var chest = ItemKey.of("minecraft:chest");
        String assembler = "gt.recipe.assembler||gt:chest||Planks||C-1;minecraft:planks@0x8";
        queue.clear();
        try {
            picker.openQuantityPickerHeadless(widgets, chest, assembler);
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, false, null));
            var manual = tree.get();
            assertNotNull(manual);
            assertNull(queue.getSelectedEntry());
            assertEquals(0, queue.size());
            assertEquals(assembler, queue.getEffectivePinnedRecipes(manual).get(chest.canonicalKey()));
            picker.openQuantityPickerHeadless(widgets, chest, assembler);
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, true, null));
            var queued = queue.getSelectedEntry();
            assertFalse(queued.isManualTree());
            assertEquals(assembler, queued.getPinnedRecipeOverride());
            picker.openQuantityPickerHeadless(widgets, chest, "vanilla:crafting_table");
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, true, null));
            assertEquals("vanilla:crafting_table", queue.getSelectedEntry().getPinnedRecipeOverride());
            picker.openQuantityPickerHeadless(widgets, chest, null);
            assertTrue(picker.handleKeyTyped(widgets, '\r', 28, false, true, null));
            assertNull(queue.getSelectedEntry().getPinnedRecipeOverride());
            assertEquals(3, queue.size());
            assertEquals(assembler, queue.getEffectivePinnedRecipes(queued).get(chest.canonicalKey()));
            assertEquals(assembler, queue.getEffectivePinnedRecipes(manual).get(chest.canonicalKey()));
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
