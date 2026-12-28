package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.InteractionHost;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StorageCursorHandoffTest {
    @Test void interruptedTransferPreservesTheCursorAndTheOriginalWindow() {
        InteractionHost.bind(CommanderInteractionHost.INSTANCE);
        try {
            var inv = new InventoryPlayer(null);
            var chest = new ContainerChest(inv, new InventoryBasic("output", false, 27));
            chest.windowId = 7;
            assertFalse(HeadlessContainerHelper.retainCursorWindow(chest, inv));
            var cell = new ItemStack(new Item());
            inv.setItemStack(cell);
            assertTrue(HeadlessContainerHelper.retainCursorWindow(chest, inv));
            var overlay = new RtsDummyContainer();
            assertFalse(HeadlessContainerHelper.retainCursorWindow(overlay, inv));
            assertDoesNotThrow(() -> overlay.onContainerClosed(null));
            assertSame(cell, inv.getItemStack());
        } finally {
            InteractionHost.reset();
        }
    }
}
