package com.gtnhrts.production.execution.gui;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;

import java.lang.ref.WeakReference;
import java.util.BitSet;

/**
 * 关箱后服务端重新检查窗口 0，会补发取料后的背包槽。若已拿起工具，这些旧值会覆盖本地点击结果。
 * 只在首次背包合成前等本次变动的槽位，不修改背包、光标或点击回执。
 */
public final class InventoryReturnSync {
    // 净变化为零或服务端不补发时也必须能继续。超时后仍按实时背包重新选料并逐次核对。
    private static final int MAX_WAIT_TICKS = 20;
    // 点击和关窗都在客户端 tick 上执行。关窗后发布的 pending 还会被网络回调访问。
    private static WeakReference<Container> external = new WeakReference<>(null);
    private static final BitSet changedIndices = new BitSet();
    private static WeakReference<Container> inventory = new WeakReference<>(null);
    private static final BitSet pending = new BitSet();
    private static int closedAt;

    private InventoryReturnSync() {}

    // 外部窗口与窗口 0 的槽号不同，先记 InventoryPlayer 下标。
    static void changed(Container open, int index) {
        if (external.get() != open) {
            external = new WeakReference<>(open);
            changedIndices.clear();
        }
        changedIndices.set(index);
    }

    public static void closing(EntityPlayer player, Container open) {
        Container bag = player.inventoryContainer;
        if (external.get() != open || bag == null || bag.windowId != 0) return;
        BitSet slots = new BitSet();
        for (int i = changedIndices.nextSetBit(0); i >= 0; i = changedIndices.nextSetBit(i + 1)) {
            Slot slot = bag.getSlotFromInventory(player.inventory, i);
            if (slot != null && slot.slotNumber >= 0 && slot.slotNumber < bag.inventorySlots.size())
                slots.set(slot.slotNumber);
        }
        external.clear();
        changedIndices.clear();
        synchronized (InventoryReturnSync.class) {
            inventory = new WeakReference<>(bag);
            closedAt = player.ticksExisted;
            pending.clear();
            pending.or(slots);
        }
    }

    public static synchronized void slotApplied(Container bag, int slot) {
        if (slot >= 0 && inventory.get() == bag) pending.clear(slot);
    }

    public static synchronized void windowApplied(Container bag) {
        if (inventory.get() == bag) pending.clear();
    }

    public static synchronized boolean waiting(EntityPlayer player) {
        if (inventory.get() != player.inventoryContainer || pending.isEmpty()) return false;
        int age = player.ticksExisted - closedAt;
        if (age >= 0 && age < MAX_WAIT_TICKS) return true;
        pending.clear();
        return false;
    }
}
