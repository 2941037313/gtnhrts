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
        /** 最小镜像占位槽位数（64 格，足量覆盖原版 45 格 + Backhand 副手 + Baubles/TConstruct/Galacticraft 扩展槽）。 */
        public static final int MIN_MIRROR_SLOTS = 64;

        private SlotSyncPolicy() {}

        /** 计算虚拟容器应预注册的占位槽位总数，确保绝不小于真实 {@code inventoryContainer} 的槽位列表长度。 */
        public static int computeMirrorSlotCount(int playerContainerSlotCount) {
            return Math.max(MIN_MIRROR_SLOTS, playerContainerSlotCount);
        }

        /** 校验服务端下发的 {@code windowId=0} 槽位索引是否落在玩家真实背包容器合法范围内，防止越界异常。 */
        public static boolean canForwardSlotUpdate(int slotId, int playerContainerSlotCount) {
            return slotId >= 0 && slotId < playerContainerSlotCount;
        }
    }

    /** 零持有、不存储任何真实物品堆栈的 128 格只读空库存，仅供屏外镜像槽位满足 Hodgepodge 长度校验。 */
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

    /** 置于屏幕外 {@code (-10000, -10000)} 且彻底禁用悬停高亮、放入与取出的隐藏镜像占位槽位。 */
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

        /** 原版 {@code GuiContainer.drawScreen} 槽位启用/悬停判定钩子：返回 {@code false} 实现零像素渲染与防误触。 */
        @Override
        public boolean func_111238_b() {
            return false;
        }
    }

    public RtsDummyContainer() {
        this.windowId = 0;
        int realSlots = 0;
        try {
            // 动态探测客户端玩家真实 inventoryContainer 槽位总数（兼容安装了副手或饰品扩展模组的存档）
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                    && mc.thePlayer.inventoryContainer.inventorySlots != null) {
                realSlots = mc.thePlayer.inventoryContainer.inventorySlots.size();
            }
        } catch (Throwable ignored) {}
        // 预注册 [64..128] 个屏外占位槽位，确保 Hodgepodge handleSetSlot 边界守卫不会拦截丢弃主背包同步包
        int mirrorCount = Math.min(128, SlotSyncPolicy.computeMirrorSlotCount(realSlots));
        for (int i = 0; i < mirrorCount; i++) {
            this.addSlotToContainer(new HiddenMirrorSlot(i));
        }
    }

    /** This client-only mirror never owns the carried stack. Container.onContainerClosed
     * would drop it even when it belongs to a real window currently being handed back. */
    @Override
    public void onContainerClosed(EntityPlayer player) {
        // No server inventory or resources to release.
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        return true;
    }

    @Override
    public ItemStack slotClick(int slotId, int clickedButton, int mode, EntityPlayer player) {
        return null;
    }

    /** 将服务端下发至 {@code windowId=0} 的单槽位更新包（{@code S2FPacketSetSlot}）精确转发回玩家真实背包容器。 */
    @Override
    public void putStackInSlot(int slotId, ItemStack stack) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                && mc.thePlayer.inventoryContainer != this
                && SlotSyncPolicy.canForwardSlotUpdate(slotId, mc.thePlayer.inventoryContainer.inventorySlots.size())) {
            mc.thePlayer.inventoryContainer.putStackInSlot(slotId, stack);
        }
    }

    /** 将服务端下发至 {@code windowId=0} 的整窗批量槽位同步包（{@code S30PacketWindowItems}）转发回玩家真实背包容器。 */
    @Override
    public void putStacksInSlots(ItemStack[] stacks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventoryContainer != null
                && mc.thePlayer.inventoryContainer != this) {
            mc.thePlayer.inventoryContainer.putStacksInSlots(stacks);
        }
    }
}
