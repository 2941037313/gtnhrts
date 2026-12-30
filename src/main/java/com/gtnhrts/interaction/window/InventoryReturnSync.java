package com.gtnhrts.interaction.window;

import com.gtnhrts.interaction.click.ClickPrediction;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.lang.ref.WeakReference;
import java.util.BitSet;

/**
 * 关箱后服务端重新检查窗口 0，会补发取料后的背包槽。若已拿起工具，这些旧值会覆盖本地点击结果。
 * 直接操作背包等净变动槽位同步，开外窗只等首个背包回包。两者均不修改背包、光标或点击回执。
 */
public final class InventoryReturnSync {
    private static boolean sawSync;
    private static long revision, slotRevision;
    private static final long[] playerSlots = new long[36];

    public static synchronized boolean changedSince(Container bag, int index, long since) {
        return lastUpdated.get() == bag && index >= 0 && index < playerSlots.length && playerSlots[index] > since;
    }

    public static synchronized long slotRevision(Container bag) {
        return revision(bag) == 0 ? 0 : slotRevision;
    }

    private static WeakReference<Container> lastUpdated = new WeakReference<>(null);

    public static synchronized long revision(Container bag) {
        return bag != null && lastUpdated.get() == bag ? revision : 0;
    }

    private static void received(Container bag) {
        if (lastUpdated.get() != bag) lastUpdated = new WeakReference<>(bag);
        revision++;
    }
    // 点击和关窗都在客户端 tick 上执行。关窗后发布的 pending 还会被网络回调访问。
    private static WeakReference<Container> external = new WeakReference<>(null);
    private static ItemStack[] before;
    private static final BitSet changedIndices = new BitSet();
    private static WeakReference<Container> inventory = new WeakReference<>(null);
    private static final BitSet pending = new BitSet();
    private static int closedAt;

    private InventoryReturnSync() {}

    private static void bind(Container open) {
        if (external.get() != open) {
            external = new WeakReference<>(open);
            before = null;
            changedIndices.clear();
        }
    }

    // 每个外部窗口仅在首次点击前记录背包。拾取也会改变 RTS 没有点击过的槽。
    public static void beforeClick(Container open, InventoryPlayer player) {
        if (open.windowId <= 0) return;
        bind(open);
        if (before != null) return;
        var stacks = player.mainInventory;
        before = new ItemStack[stacks.length];
        for (int i = 0; i < stacks.length; i++) before[i] = ItemStack.copyItemStack(stacks[i]);
    }

    // 外部窗口与窗口 0 的槽号不同，先记 InventoryPlayer 下标。
    public static void changed(Container open, int index) {
        bind(open);
        changedIndices.set(index);
    }

    public static void closing(EntityPlayer player, Container open) {
        Container bag = player.inventoryContainer;
        if (external.get() != open || bag == null || bag.windowId != 0) return;
        if (before != null) {
            var stacks = player.inventory.mainInventory;
            for (int i = 0; i < Math.min(stacks.length, before.length); i++) {
                changedIndices.set(i, !ClickPrediction.same(before[i], stacks[i]));
            }
            before = null;
        }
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
            sawSync = false;
            pending.clear();
            pending.or(slots);
        }
    }

    public static synchronized void slotApplied(Container bag, int slot) {
        // S2F 只能说明这一格有变化。首次 S30 前，其他格可能全是客户端初始值。
        if (slot >= 0 && bag != null && lastUpdated.get() == bag && bag.inventorySlots != null
                && slot < bag.inventorySlots.size() && bag.inventorySlots.get(slot) != null
                && bag.inventorySlots.get(slot).inventory instanceof InventoryPlayer) {
            int index = bag.inventorySlots.get(slot).getSlotIndex();
            if (index >= 0 && index < playerSlots.length) playerSlots[index] = ++slotRevision;
        }
        if (slot >= 0 && inventory.get() == bag) {
            sawSync = true;
            pending.clear(slot);
        }
    }

    public static synchronized void windowApplied(Container bag) {
        received(bag);
        slotRevision = 0;
        java.util.Arrays.fill(playerSlots, 0);
        if (inventory.get() == bag) pending.clear();
    }

    public static synchronized boolean waiting(EntityPlayer player) {
        if (player == null) return false;
        return waitingAtTick(player.inventoryContainer, player.ticksExisted);
    }

    public static synchronized boolean waitingToOpen(EntityPlayer player) {
        return player != null && waitingAtTick(player.inventoryContainer, player.ticksExisted, true);
    }

    static synchronized boolean waitingAtTick(Container bag, int currentTick) {
        return waitingAtTick(bag, currentTick, false);
    }

    private static boolean waitingAtTick(Container bag, int currentTick, boolean openingExternal) {
        if (bag == null || inventory.get() != bag || pending.isEmpty()) return false;
        int age = currentTick - closedAt;
        Minecraft mc = Minecraft.getMinecraft();
        boolean local = mc != null && mc.isIntegratedServerRunning();
        // A short opening wait must never release a subsequent hotbar swap.
        if (!ReturnWaitPolicy.waiting(age, local, false, sawSync)) pending.clear();
        return ReturnWaitPolicy.waiting(age, local, openingExternal, sawSync);
    }

    static synchronized void armForTest(Container bag, int closedAtTick, int... slots) {
        inventory = new WeakReference<>(bag);
        closedAt = closedAtTick;
        sawSync = false;
        pending.clear();
        for (int slot : slots) {
            if (slot >= 0) pending.set(slot);
        }
    }

    static synchronized void resetForTest() {
        lastUpdated.clear();
        external.clear();
        before = null;
        changedIndices.clear();
        inventory.clear();
        pending.clear();
        closedAt = 0;
    }
}
