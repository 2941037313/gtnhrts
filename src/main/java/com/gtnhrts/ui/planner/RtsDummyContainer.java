package com.gtnhrts.ui.planner;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/**
 * 轻量级客户端虚拟 Container，使 {@link com.gtnhrts.ui.screen.LiquidCommanderScreen} 与建造界面能够继承 GuiContainer，
 * 从而让 GTNH 2.9.0 的 NEI 原生在 RTS 面板旁渲染可搜索的物品列表。
 *
 * <p>重要修复（FIX-002 &amp; FIX-017）：
 * <ol>
 *   <li>服务端发来的主背包同步包 {@code S2FPacketSetSlot(windowId=0, slot=9..35)}（当快捷栏 {@code [0..8]} 已满、
 *       储物抽屉 {@code BlockClickMessage} 将物品放入主背包 {@code [9..35]} 时触发）会被原版
 *       {@code NetHandlerPlayClient.handleSetSlot} 路由到 {@code player.openContainer.putStackInSlot}；</li>
 *   <li>GTNH 2.9.0 的 Hodgepodge {@code MixinNetHandlerPlayClient_FixHandleSetSlot} 会在调用
 *       {@code openContainer.putStackInSlot} 之前强校验 {@code packet.slotId < player.openContainer.inventorySlots.size()}，
 *       若 {@code inventorySlots} 为空（size=0）会直接 {@code ci.cancel()} 丢包！
 *       因此本容器预注册屏外不可悬停占位槽位（{@code >= 64} 格，覆盖原版 45 格 + Backhand 副手 + Baubles/TG/GC 扩展槽），
 *       自身不持有任何渲染堆栈（零像素绘制），并将全部 {@code putStackInSlot} / {@code putStacksInSlots} 精确转发回
 *       {@code thePlayer.inventoryContainer}。</li>
 * </ol></p>
 */
public final class RtsDummyContainer extends Container {
    /** 纯 Java 无头可测的 Hodgepodge {@code windowId=0} 槽位容量对齐与转发策略（零 Minecraft 依赖）。 */
    public static final class SlotSyncPolicy {
        public static final int MIN_MIRROR_SLOTS = 64;

        private SlotSyncPolicy() {}

        public static int computeMirrorSlotCount(int playerContainerSlotCount) {
            return Math.max(MIN_MIRROR_SLOTS, playerContainerSlotCount);
        }

        public static boolean canForwardSlotUpdate(int slotId, int playerContainerSlotCount) {
            return slotId >= 0 && slotId < playerContainerSlotCount;
        }
    }

    private static final IInventory EMPTY_HIDDEN_INVENTORY = new IInventory() {
        @Override public int getSizeInventory() { return 128; }
        @Override public ItemStack getStackInSlot(int index) { return null; }
        @Override public ItemStack decrStackSize(int index, int count) { return null; }
        @Override public ItemStack getStackInSlotOnClosing(int index) { return null; }
        @Override public void setInventorySlotContents(int index, ItemStack stack) {}
        @Override public String getInventoryName() { return "gtnhrts.dummy"; }
        @Override public boolean hasCustomInventoryName() { return false; }
        @Override public int getInventoryStackLimit() { return 64; }
        @Override public void markDirty() {}
        @Override public boolean isUseableByPlayer(EntityPlayer player) { return true; }
        @Override public void openInventory() {}
        @Override public void closeInventory() {}
        @Override public boolean isItemValidForSlot(int index, ItemStack stack) { return false; }
    };

    private static final class HiddenMirrorSlot extends Slot {
        HiddenMirrorSlot(int index) {
            super(EMPTY_HIDDEN_INVENTORY, index, -10000, -10000);
        }

        @Override
        public boolean isItemValid(ItemStack stack) {
            return false;
        }

        @Override
        public boolean canTakeStack(EntityPlayer player) {
            return false;
        }

        @Override
        public boolean func_111238_b() {
            return false;
        }
    }

    public RtsDummyContainer() {
        this.windowId = 0;
        int realSlots = 0;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                    && mc.thePlayer.inventoryContainer.inventorySlots != null) {
                realSlots = mc.thePlayer.inventoryContainer.inventorySlots.size();
            }
        } catch (Throwable ignored) {}
        int mirrorCount = Math.min(128, SlotSyncPolicy.computeMirrorSlotCount(realSlots));
        for (int i = 0; i < mirrorCount; i++) {
            this.addSlotToContainer(new HiddenMirrorSlot(i));
        }
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        return true;
    }

    @Override
    public ItemStack slotClick(int slotId, int clickedButton, int mode, EntityPlayer player) {
        return null;
    }

    @Override
    public void putStackInSlot(int slotId, ItemStack stack) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                && mc.thePlayer.inventoryContainer != this
                && SlotSyncPolicy.canForwardSlotUpdate(slotId, mc.thePlayer.inventoryContainer.inventorySlots.size())) {
            mc.thePlayer.inventoryContainer.putStackInSlot(slotId, stack);
        }
    }

    @Override
    public void putStacksInSlots(ItemStack[] stacks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                && mc.thePlayer.inventoryContainer != this) {
            mc.thePlayer.inventoryContainer.putStacksInSlots(stacks);
        }
    }
}
