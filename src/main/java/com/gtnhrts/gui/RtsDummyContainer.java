package com.gtnhrts.gui;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

/**
 * Lightweight client-side dummy Container allowing {@link RtsCommanderGui} to extend GuiContainer
 * so GTNH 2.9.0 NEI natively renders its searchable item list beside the RTS panel.
 */
public final class RtsDummyContainer extends Container {
    public RtsDummyContainer() {
        this.windowId = 0;
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        return true;
    }

    @Override
    public ItemStack slotClick(int slotId, int clickedButton, int mode, EntityPlayer player) {
        return null;
    }
}
