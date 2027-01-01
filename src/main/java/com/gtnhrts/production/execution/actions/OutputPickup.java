package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.GuiClickDriver;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/** Bounded output collection. An output-only slot cannot accept split leftovers. */
final class OutputPickup {
    private OutputPickup() {}

    static boolean emptyShift(net.minecraft.client.Minecraft mc, Container open, int id, int slot, int gain) {
        return gain == 0 && correctedShift(mc, open, id, slot);
    }

    static boolean correctedShift(net.minecraft.client.Minecraft mc, Container open, int id, int slot) {
        return open != null && open.windowId == id && mc.thePlayer.inventory.getItemStack() == null
                && com.gtnhrts.interaction.click.ClickReceipts.live().resyncedShift(mc.getNetHandler(), open, id, slot);
    }

    static ClickPrediction.MachineOutput shiftPrivateInput(GuiClickDriver clicks, Container window, Slot source) {
        var input = ClickPrediction.MachineOutput.privateInput(source.getStack().stackSize);
        clicks.enqueueOutputPickup(window, source.slotNumber, input);
        return input;
    }

    /** -1 表示尚未核实。空槽且实收为零表示机器已吃完，不能按原堆叠数入账。 */
    static int inputGain(ItemStack sample, int gain, Slot source) {
        var rest = source.getStack();
        return ClickPrediction.MachineOutput.inputBalance(sample, gain, rest) && (gain > 0 || rest == null)
                ? gain : -1;
    }

    static ClickPrediction.MachineOutput shiftPrivate(GuiClickDriver clicks, Container window, Slot source) {
        int limit = Math.min(source.getStack().getMaxStackSize(), source.getSlotStackLimit());
        var output = new ClickPrediction.MachineOutput(limit);
        clicks.enqueueOutputPickup(window, source.slotNumber, output);
        return output;
    }

    static boolean waitForStack(int available, int remaining, int stack, int waited) {
        return waited < 40 && available > 0 && available < Math.min(remaining, stack);
    }

    static int amount(Slot source, Slot destination, int quota) {
        var stack = source.getStack();
        if (stack == null || quota <= 0 || destination == null || !destination.isItemValid(stack)) return 0;
        var existing = destination.getStack();
        if (existing != null && MachineTransfer.count(existing, stack) == 0) return 0;
        int room = Math.min(destination.getSlotStackLimit(), stack.getMaxStackSize())
                - (existing == null ? 0 : existing.stackSize);
        int amount = Math.min(Math.min(quota, stack.stackSize), room);
        if (amount <= 0) return 0;
        if (amount == stack.stackSize || source.isItemValid(stack)) return amount;
        int half = (stack.stackSize + 1) / 2;
        return half <= amount ? half : 0;
    }

    static void enqueue(GuiClickDriver clicks, Container window, Slot source, Slot destination, int amount,
                        boolean shiftWhole) {
        if (amount <= 0 || amount(source, destination, amount) != amount
                || window.getSlot(source.slotNumber) != source || window.getSlot(destination.slotNumber) != destination)
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("取货槽位或可用数量已变化");
        var stack = source.getStack();
        if (shiftWhole && amount == stack.stackSize) {
            clicks.enqueueShiftClick(window, source.slotNumber);
        } else if (amount < stack.stackSize && !source.isItemValid(stack)) {
            // Vanilla right-click with an empty cursor takes ceil(n/2) without reinserting anything.
            clicks.enqueueRightClick(window, source.slotNumber);
            clicks.enqueueLeftClick(window, destination.slotNumber);
        } else {
            clicks.enqueueMoveExact(window, source, destination, amount);
        }
    }
}
