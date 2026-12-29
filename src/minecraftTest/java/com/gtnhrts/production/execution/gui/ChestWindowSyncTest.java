package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.window.ChestWindowSync;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChestWindowSyncTest {
    @Test void emptyPlaceholdersCannotStandInForThisWindowsServerInventory() {
        var inventory = new InventoryPlayer(null);
        var first = new ContainerChest(inventory, new InventoryBasic("first", false, 27));
        var second = new ContainerChest(inventory, new InventoryBasic("second", false, 27));
        first.windowId = second.windowId = 8;
        int size = first.inventorySlots.size();
        ChestWindowSync.applied(first, 7, size);
        ChestWindowSync.applied(first, 8, size - 1);
        assertTrue(ChestWindowSync.waiting(first));
        ChestWindowSync.applied(first, 8, size);
        assertFalse(ChestWindowSync.waiting(first));
        assertTrue(ChestWindowSync.waiting(second));
        ChestWindowSync.applied(second, 8, size);
        assertTrue(ChestWindowSync.received(first));
        assertTrue(ChestWindowSync.received(second));
        first.windowId = 9;
        assertTrue(ChestWindowSync.waiting(first));
    }
}
