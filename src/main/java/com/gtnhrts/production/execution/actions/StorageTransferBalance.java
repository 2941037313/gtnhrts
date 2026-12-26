package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.ChestWindowSync;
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
    private record Split(Slot source, Slot target, int targetBefore) {}
    private Split split;
    private long heldAfter;
    private boolean pausedSplit;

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
        // 快捷栏绘制空单元可能附加空 NBT。槽位和光标使用相同的回执判定，仍严格核对非空标签。
        for (var slot : slots) result += MachineTransfer.count(slot.getStack(), item);
        return result;
    }

    boolean matches(Container current, Object liveHost, boolean reopened) {
        return current != null && liveHost == host
                && (reopened ? host != null : current == window && current.windowId == id);
    }

    void trackSplit(Slot source, Slot target) {
        if (host != null && requested > 0 && requested < item.stackSize)
            split = new Split(source, target, MachineTransfer.count(target.getStack(), item));
    }

    void pauseSplit() {
        if (split != null && !depositing && consistent && acknowledgements && lastClick != null && heldAfter > 0)
            pausedSplit = true;
    }

    boolean pausedSplit() { return pausedSplit; }

    private boolean matchesStack(ItemStack stack, long expected) {
        return expected == 0 ? stack == null : expected > 0 && MachineTransfer.count(stack, item) == expected;
    }

    /** 每次只放行原队列的下一步。拿起整组时 witnessed 包含光标，归还余量时它会相应减少。 */
    boolean canFinishSplit(Container open, Object liveHost, ItemStack cursor) {
        if (!pausedSplit || !matches(open, liveHost, false) || !consistent || !settled() || heldAfter <= 0
                || !matchesStack(cursor, heldAfter)) return false;
        Slot source = split.source, target = split.target;
        return open.getSlot(source.slotNumber) == source && open.getSlot(target.slotNumber) == target
                && matchesStack(source.getStack(), item.stackSize - witnessed)
                && matchesStack(target.getStack(), split.targetBefore + witnessed - heldAfter)
                && source.isItemValid(item) && target.isItemValid(item);
    }

    /** 只认暂停前已确认拿起的数量。重新开箱后必须等整窗同步，避免将空占位槽误认成整组取出。 */
    int recoveredSplit(Container open, Object liveHost, List<Slot> from, List<Slot> to) {
        if (!pausedSplit || !matches(open, liveHost, true) || !consistent || !settled() || depositing
                || (open != window && !ChestWindowSync.received(open))) return -1;
        long debit = source - count(from);
        return debit >= 0 && debit <= witnessed && debit == count(to) - destination ? (int) debit : -1;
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
        heldAfter = held;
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
