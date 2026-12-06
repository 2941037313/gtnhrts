package com.gtnhrts.ui.planner;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

/**
 * 轻量级客户端虚拟 Container，使 {@link RtsCommanderGui} 能够继承 GuiContainer，
 * 从而让 GTNH 2.9.0 的 NEI 原生在 RTS 面板旁渲染可搜索的物品列表。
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
