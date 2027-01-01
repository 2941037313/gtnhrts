package com.gtnhrts.interaction.click;

import com.gtnhrts.interaction.window.InventoryReturnSync;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Tracks changed slots for resync checks and the return to window 0. Never replays clicks. */
public final class ClickPrediction {
    private final InventoryPlayer player;
    private final Container window;
    private final ItemStack cursor;
    private final int first;
    private final int shiftSource;
    private final List<ItemStack> before;

    ClickPrediction(InventoryPlayer player, Container window, int slot, int mode) {
        this.player = player;
        this.window = window;
        InventoryReturnSync.beforeClick(window, player);
        cursor = ItemStack.copyItemStack(player.getItemStack());
        shiftSource = mode == GuiClickDriver.MODE_SHIFT_CLICK ? slot : -1;
        boolean pickup = mode == GuiClickDriver.MODE_PICKUP;
        first = pickup ? slot : 0;
        int size = pickup ? 1 : window.inventorySlots.size();
        before = new ArrayList<>(size);
        for (int i = 0; i < size; i++) before.add(ItemStack.copyItemStack(window.getSlot(first + i).getStack()));
    }

    void record(ClickReceipts receipts) {
        record(receipts, null);
    }

    /** 整窗和光标被服务端纠正后，按同一来源和对侧的真实变化继续，不要求预测的整组全部移动。 */
    void recordStorageShift(ClickReceipts receipts) {
        if (shiftSource >= 0 && cursor == null && player.getItemStack() == null) {
            Slot source = window.getSlot(shiftSource);
            ItemStack sample = before.get(shiftSource);
            if (sample != null && sample.stackSize > 0) {
                for (int i = 0; i < before.size(); ++i) {
                    Slot slot = window.getSlot(i);
                    if (slot.inventory == player && !same(before.get(i), slot.getStack()))
                        markChanged(player, window, slot);
                }
                receipts.expect(-1, () -> player.getItemStack() == null, false);
                var batch = receipts.confirmation(window);
                receipts.expect(shiftSource, () -> window.getSlot(shiftSource) == source
                        && receivedStack(source, sample, batch), true);
                return;
            }
        }
        record(receipts);
    }

    private boolean receivedStack(Slot source, ItemStack sample, ClickReceipts.Confirmation batch) {
        if (window.inventorySlots.size() != before.size()) return false;
        ItemStack rest = source.getStack();
        if (rest != null && (!sameKind(sample, rest) || rest.stackSize <= 0 || rest.stackSize > sample.stackSize))
            return false;
        int removed = sample.stackSize - (rest == null ? 0 : rest.stackSize);
        boolean depositing = ContainerSlotAdapter.isPlayerInventorySlot(source);
        int received = 0;
        for (int i = 0; i < before.size(); i++) {
            if (i == shiftSource) continue;
            Slot slot = window.getSlot(i);
            ItemStack old = before.get(i), now = slot.getStack();
            if (same(old, now) || !sameKind(sample, old) && !sameKind(sample, now)) continue;
            if (ContainerSlotAdapter.isPlayerInventorySlot(slot) == depositing || !sameKind(sample, now)
                    || old != null && !sameKind(sample, old)) return false;
            int gain = now.stackSize - (old == null ? 0 : old.stackSize);
            if (gain <= 0 || gain > sample.stackSize - received
                    || now.stackSize > Math.min(slot.getSlotStackLimit(), now.getMaxStackSize())) return false;
            received += gain;
        }
        if (received != removed) return false;
        if (batch != null) batch.storageShift(received);
        return true;
    }

    /** 私有机器槽的单次 Shift。输出可能增加，输入只允许被机器消耗。 */
    public static final class MachineOutput {
        private final int limit;
        private final boolean input;
        private int predicted, received;

        public MachineOutput(int limit) { this(limit, false); }

        private MachineOutput(int limit, boolean input) {
            this.limit = limit;
            this.input = input;
        }

        public static MachineOutput privateInput(int limit) { return new MachineOutput(limit, true); }
        public int received() { return received; }

        public static boolean inputBalance(ItemStack sample, int gain, ItemStack rest) {
            return gain >= 0 && gain <= sample.stackSize && (rest == null || sameKind(sample, rest)
                    && rest.stackSize > 0 && rest.stackSize <= sample.stackSize - gain);
        }

        public boolean matchesPickup(ItemStack sample, int gain) {
            return predicted > 0 && predicted == sample.stackSize && gain > 0
                    && gain <= limit && gain <= sample.getMaxStackSize();
        }

        // 收货和整窗同步之间可能又做完一批。新产物仍留在机器里，只核销背包实收。
        private boolean matchesPickup(ItemStack sample, int gain, Slot source) {
            if (input) return inputBalance(sample, gain, source.getStack());
            if (!matchesPickup(sample, gain)) return false;
            ItemStack next = source.getStack();
            // 管道在 Shift 到达前取走部分产物，空槽不能否定玩家实际收到的那部分。
            if (next == null) return true;
            return sameKind(sample, next) && next.stackSize > 0
                    && next.stackSize <= Math.min(next.getMaxStackSize(), source.getSlotStackLimit());
        }
    }

    void record(ClickReceipts receipts, MachineOutput output) {
        if (output != null && shiftSource >= 0 && cursor == null && player.getItemStack() == null) {
            Slot source = window.getSlot(shiftSource);
            ItemStack sample = before.get(shiftSource);
            ItemStack rest = source.getStack();
            if (sample != null && !ContainerSlotAdapter.isPlayerInventorySlot(source)
                    && sample.stackSize > 0 && sample.stackSize <= output.limit
                    && (rest == null || sameKind(sample, rest) && (rest.stackSize < sample.stackSize
                            || output.input && rest.stackSize == sample.stackSize))
                    && outputGain(sample) == sample.stackSize - (rest == null ? 0 : rest.stackSize)) {
                // 客户端刚看到第一件时，服务端可能已经产出第二件并一起移入背包。
                output.predicted = sample.stackSize;
                receipts.expect(-1, () -> player.getItemStack() == null, false);
                receipts.expect(shiftSource, () -> {
                    if (window.getSlot(shiftSource) != source) return false;
                    int gain = outputGain(sample);
                    if (!output.matchesPickup(sample, gain, source)) return false;
                    output.received = gain;
                    return true;
                }, true);
                return;
            }
        }
        record(receipts, player, window, first, before, cursor);
    }

    /** 对照点击前的格子，允许同物品并堆或跨格，不能用另一格的减少抵消多收的数量。 */
    private int outputGain(ItemStack sample) {
        int gain = 0;
        for (int i = 0; i < before.size(); i++) {
            if (i == shiftSource) continue;
            Slot slot = window.getSlot(i);
            ItemStack old = before.get(i);
            ItemStack now = slot.getStack();
            if (same(old, now) || !ContainerSlotAdapter.isPlayerInventorySlot(slot)) continue;
            if (!sameKind(sample, old) && !sameKind(sample, now)) continue;
            if (!sameKind(sample, now) || old != null && !sameKind(sample, old)) return -1;
            int delta = now.stackSize - (old == null ? 0 : old.stackSize);
            if (delta <= 0 || now.stackSize > Math.min(now.getMaxStackSize(), slot.getSlotStackLimit())) return -1;
            gain += delta;
        }
        return gain;
    }

    public static void recordOverlay(InventoryPlayer player, Container window, List<ItemStack> before) {
        record(ClickReceipts.live(), player, window, 0, before, null);
    }

    private static void record(ClickReceipts receipts, InventoryPlayer player, Container window,
                               int first, List<ItemStack> before, ItemStack cursor) {
        for (int i = 0; i < before.size(); i++) {
            int index = first + i;
            Slot slot = window.getSlot(index);
            ItemStack current = slot.getStack();
            boolean changed = !same(before.get(i), current);
            if (!changed && before.size() > 1) continue;
            if (changed) markChanged(player, window, slot);
            ItemStack after = ItemStack.copyItemStack(current);
            receipts.expect(index, () -> window.getSlot(index) == slot && same(after, slot.getStack()), changed);
        }
        ItemStack after = ItemStack.copyItemStack(player.getItemStack());
        receipts.expect(-1, () -> same(after, player.getItemStack()), !same(cursor, after));
    }

    private static void markChanged(InventoryPlayer player, Container window, Slot slot) {
        if (window.windowId <= 0 || slot.inventory != player) return;
        int bagIndex = slot.getSlotIndex();
        if (bagIndex >= 0 && bagIndex < player.mainInventory.length)
            InventoryReturnSync.changed(window, bagIndex);
    }

    // IC2 and other renderers can attach an empty tag to an otherwise untagged stack.
    // Never ignore actual metadata, fluid contents, charge, tool state or named tags.
    public static boolean same(ItemStack a, ItemStack b) {
        return a == b || a != null && b != null && a.stackSize == b.stackSize && sameKind(a, b);
    }

    public static boolean sameKind(ItemStack a, ItemStack b) {
        return a != null && b != null && a.isItemEqual(b) && (ItemStack.areItemStackTagsEqual(a, b)
                || (!a.hasTagCompound() || a.getTagCompound().hasNoTags())
                && (!b.hasTagCompound() || b.getTagCompound().hasNoTags()));
    }
}
