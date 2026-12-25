package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/** 一次仓储移动的物品实收量。相同物品换格不改变总量，标签不同的同名工具不能抵扣。 */
final class StorageTransferBalance {
    private final Container window;
    private final int id;
    private final Object host;
    private final ItemStack item;
    private final int requested;
    private final long source, destination;
    private final List<Slot> fromSlots, toSlots;
    private ClickReceipts.Confirmation lastClick;
    private long witnessed;
    private boolean consistent = true;
    private boolean acknowledgements = true;
    private boolean depositing;

    StorageTransferBalance(Container window, Object host, ItemStack sample, int requested,
                           List<Slot> from, List<Slot> to) {
        this.window = window;
        this.id = window.windowId;
        this.host = host;
        this.item = sample.copy();
        this.requested = requested;
        this.fromSlots = from;
        this.toSlots = to;
        this.source = count(from);
        // ME 的目标不在槽位列表中，仓库读数另由 Ae2WindowCache 核对本次点击后的网络修订号。
        this.destination = to == null ? -1 : count(to);
    }

    private long count(List<Slot> slots) {
        long result = 0;
        for (var slot : slots) {
            ItemStack stack = slot.getStack();
            if (stack != null && stack.stackSize > 0 && item.isItemEqual(stack)
                    && ItemStack.areItemStackTagsEqual(item, stack)) result += stack.stackSize;
        }
        return result;
    }

    boolean matches(Container current, Object liveHost, boolean reopened) {
        return current != null && liveHost == host
                && (reopened ? host != null : current == window && current.windowId == id);
    }

    /** Count the cursor on the player side throughout a split. Only the change inside
     * each actual click counts. Intervening pipe traffic never contributes to the sum. */
    void dispatch(Minecraft mc, GuiClickDriver clicks, boolean deposit) {
        if (toSlots == null || !clicks.hasQueuedOps()) {
            clicks.tick(mc);
            return;
        }
        var inventory = mc.thePlayer.inventory;
        long held = MachineTransfer.count(inventory.getItemStack(), item);
        long beforeFrom = count(fromSlots) + (deposit ? held : 0);
        long beforeTo = count(toSlots) + (deposit ? 0 : held);
        if (!clicks.tick(mc)) return;
        if (lastClick != null && (!lastClick.settled() || depositing != deposit)) acknowledgements = false;
        depositing = deposit;
        lastClick = ClickReceipts.live().confirmation(window);
        held = MachineTransfer.count(inventory.getItemStack(), item);
        long loss = beforeFrom - count(fromSlots) - (deposit ? held : 0);
        long gain = count(toSlots) + (deposit ? 0 : held) - beforeTo;
        if (lastClick == null) acknowledgements = false;
        if (loss != gain) consistent = false;
        witnessed += loss;
    }

    boolean settled() {
        return acknowledgements && lastClick != null && lastClick.settled();
    }

    boolean verified() {
        return consistent && settled() && witnessed > 0 && witnessed <= requested;
    }

    /** 0 表示双方都没有变化，-1 表示身份或数量不符（可能仍在同步）。 */
    int moved(Container current, Object liveHost, List<Slot> from, List<Slot> to, boolean reopened) {
        if (!matches(current, liveHost, reopened)) return -1;
        if (!reopened && lastClick != null && !lastClick.settled()) return -1;
        long debit = source - count(from);
        if (!reopened && to != null && verified()) {
            // A hopper may already have removed the deposit or replenished the source.
            // A magnet may add more to the bag, but it cannot increase this receipt.
            long credit = count(to) - destination;
            return (depositing ? debit == witnessed : credit >= witnessed) ? (int) witnessed : -1;
        }
        if (debit < 0 || debit > requested) return -1;
        if (destination >= 0 && (to == null || debit != count(to) - destination)) return -1;
        return (int) debit;
    }
}
