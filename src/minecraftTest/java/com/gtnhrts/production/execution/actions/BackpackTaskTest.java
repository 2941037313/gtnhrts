package com.gtnhrts.production.execution.actions;

import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BackpackTaskTest {
    @Test void packMergesButUnloadKeepsCarriedOreSeparate() {
        var ore = new ItemStack(new Item() {}, 10, 0);
        var inventory = new InventoryBasic("test", false, 36);
        var empty = new Slot(inventory, 12, 0, 0);
        var existing = new Slot(inventory, 9, 0, 0);
        existing.putStack(ore.copy());
        assertSame(existing, BackpackTask.findDestination(List.of(empty, existing), ore, false));
        assertSame(empty, BackpackTask.findDestination(List.of(existing, empty), ore, true));
        assertNull(BackpackTask.findDestination(List.of(existing), ore, true));
        existing.getStack().stackSize = 64;
        assertSame(empty, BackpackTask.findDestination(List.of(existing, empty), ore, false));
    }

    @Test void filteredBagAndNonOresAreSkipped() {
        var slot = new Slot(new InventoryBasic("test", false, 1), 0, 0, 0) {
            @Override public boolean isItemValid(ItemStack stack) { return false; }
        };
        assertNull(BackpackTask.findDestination(List.of(slot), new ItemStack(new Item() {}), false));
        assertTrue(BackpackTask.oreName("oreIron"));
        assertTrue(BackpackTask.oreName("crushedCopper"));
        assertFalse(BackpackTask.oreName("ingotIron"));
        assertFalse(BackpackTask.oreName("toolPickaxe"));
    }
}
