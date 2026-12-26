package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.HashMap;
import java.util.Map;

/** Last settled deposits for one machine run. A collection visit must not infer a missed
 * deposit just because an active machine has consumed the contents of an input slot. */
public final class MachineInputCheck {
    private record Receipt(MachineTransfer.Solid move, int credited, int remaining, int collected,
                           Object connection, TileEntity tile) {}
    private record Correction(int collected, int remaining, ItemStack sample) {}
    private final Map<ItemKey, Receipt> deposits = new HashMap<>();
    private final Map<ItemKey, Correction> corrections = new HashMap<>();
    private int refreshedAt = -1;

    boolean beginRefresh(int collected) {
        if (refreshedAt == collected) return false;
        refreshedAt = collected;
        return true;
    }

    boolean allowCorrection(ItemKey key, int collected) {
        var last = corrections.get(key);
        return last == null || last.collected != collected;
    }

    void corrected(MachineTransfer.Solid move, int collected, int remaining) {
        corrections.put(move.key, new Correction(collected, remaining, move.sample));
        deposits.remove(move.key);
    }

    /** Only the stack variant which was actually returned is eligible for this top-up. */
    boolean canUse(ItemKey key, int needed, ItemStack stack) {
        var correction = corrections.get(key);
        return correction == null || needed <= correction.remaining || sameStack(correction.sample, stack);
    }

    static boolean sameStack(ItemStack sample, ItemStack stack) {
        return stack != null && stack.stackSize > 0 && sample.isItemEqual(stack)
                && ItemStack.areItemStackTagsEqual(sample, stack);
    }

    static boolean canReplace(MachineTransfer.Solid move, ContainerSlotAdapter slots,
                              InventoryPlayer inventory, int missing) {
        if (move.machineSlot < 0 || missing <= 0) return false;
        for (Slot slot : slots.playerSlots)
            if (sameStack(move.sample, slot.getStack()) && slot.canTakeStack(inventory.player))
                missing -= slot.getStack().stackSize;
        ItemStack held = inventory.getItemStack();
        if (sameStack(move.sample, held)) missing -= held.stackSize;
        return missing <= 0;
    }

    void remember(ActiveMachineRun run, MachineTransfer.Solid move, int amount, Object connection, TileEntity tile) {
        deposits.remove(move.key);
        if (!eligible(run, move) || !move.witnessedTransfer(amount)) return;
        deposits.put(move.key, new Receipt(move, amount, run.remainingItemsToLoad.get(move.key),
                run.collectedOutput, connection, tile));
    }

    static boolean eligible(ActiveMachineRun run, MachineTransfer.Solid move) {
        if (move.kind != MachineTransfer.Kind.INPUT || move.key == null || move.reserved != 0
                || run.boundLine != null || run.parallel != null || run.isComplete()
                || !run.directInput(move.key) || move.key.isSmelteryFluid()
                || run.stage.recipe.hasChancedInputs() || run.stage.recipe.outputChance < 10000) return false;
        var recipe = run.stage.recipe;
        var container = recipe.inventoryOnlyContainer();
        if (container != null && container.accepts(move.key)) return false;
        if (move.key.matches(recipe.primaryOutput)) return false;
        for (var extra : recipe.extraOutputs)
            if (extra.item != null && move.key.matches(extra.item)) return false;
        return run.stage.requiredTools.stream().noneMatch(tool -> tool.matches(move.key));
    }

    private static int perBatch(ActiveMachineRun run, ItemKey key) {
        var stage = run.stage;
        if (stage.batches <= 0) return -1;
        int total = stage.consumedInputs.getOrDefault(key, 0);
        if (total <= 0 || total % stage.batches != 0) return -1;
        int count = 0;
        for (var input : stage.recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || !input.accepts(key)) continue;
            for (var material : stage.consumedInputs.keySet())
                if (!key.equals(material) && input.accepts(material)) return -1;
            count += input.count;
        }
        return count == total / stage.batches ? count : -1;
    }

    /** Apply the same proof before settlement and on later visits. An empty input, enough
     * material for a complete batch or a pickup alone cannot establish a short delivery. */
    static int verifiedInput(ActiveMachineRun run, MachineTransfer.Solid move, int collectedBefore,
                             InventoryPlayer inventory, Slot slot, ContainerSlotAdapter slots) {
        int count = perBatch(run, move.key);
        if (count <= 0) return -1;
        int produced = run.collectedOutput - collectedBefore;
        int used = 0;
        if (produced != 0) {
            // Only complete, guaranteed batches received since this deposit can offset consumed items.
            int output = run.primaryPerBatch();
            if (produced < 0 || output <= 0 || produced % output != 0 || produced / output > run.stage.batches
                    || run.stage.recipe.primaryOutput.isFluid() || run.collectedOutput % output != 0) return -1;
            used = count * (produced / output);
        }
        int actual = move.correctedInput(inventory, slot, used);
        if (actual < 0) return -1;
        if (produced == 0 && move.startedDuringDeposit) {
            // The accepted click placed the whole stack and we saw this machine start.
            // One batch disappearing alongside an unrelated pickup must not reopen demand.
            // Keep the original witnessed deposit only. Output still requires real collection.
            return move.machineBefore == 0 && move.witnessedTransfer(move.requested)
                    && move.requested - actual == count ? move.requested : -1;
        }
        if (run.collectedOutput == 0 && (run.sawActive || run.everSawActivity)) return -1;
        int present = 0;
        for (var input : slots.machineInputSlots) {
            if (input != slots.circuitSlot && input != slots.fuelSlot)
                present += MachineTransfer.count(input.getStack(), move.sample);
        }
        return present > 0 && present < count ? actual : -1;
    }

    private int missing(ActiveMachineRun run, Receipt receipt, InventoryPlayer inventory, Container open,
                        ContainerSlotAdapter slots, Object connection, TileEntity tile) {
        var move = receipt.move;
        if (receipt.connection != connection || receipt.tile != tile || tile == null || tile.isInvalid()
                || !allowCorrection(move.key, run.collectedOutput) || !eligible(run, move)
                || run.remainingItemsToLoad.getOrDefault(move.key, -1) != receipt.remaining
                || move.machineSlot < 0 || move.machineSlot >= open.inventorySlots.size()) return 0;
        Slot slot = open.getSlot(move.machineSlot);
        if (!move.matches(slots, slot) || slot == slots.circuitSlot || slot == slots.fuelSlot) return 0;
        int actual = verifiedInput(run, move, receipt.collected, inventory, slot, slots);
        if (actual < 0 || actual >= receipt.credited) return 0;
        int deficit = receipt.credited - actual;
        if (deficit > run.stage.consumedInputs.getOrDefault(move.key, 0) - receipt.remaining) return 0;
        return canReplace(move, slots, inventory, deficit) ? deficit : 0;
    }

    boolean ownsCursor(ActiveMachineRun run, InventoryPlayer inventory, Container open,
                       ContainerSlotAdapter slots, Object connection, TileEntity tile) {
        for (var receipt : deposits.values()) {
            if (!sameStack(receipt.move.sample, inventory.getItemStack())) continue;
            int held = inventory.getItemStack().stackSize;
            if (held > 0 && held <= missing(run, receipt, inventory, open, slots, connection, tile)) return true;
        }
        return false;
    }

    /** Re-open only the proven shortage. Existing insertion policy retains control of slot choice,
     * permission checks, recipe constraints, reservations and the next click's receipt. */
    int reconcile(ActiveMachineRun run, InventoryPlayer inventory, Container open,
                  ContainerSlotAdapter slots, Object connection, TileEntity tile) {
        if (inventory.getItemStack() != null) return 0;
        int restored = 0;
        for (var iterator = deposits.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            var receipt = entry.getValue();
            int missing = missing(run, receipt, inventory, open, slots, connection, tile);
            if (missing == 0) continue;
            run.remainingItemsToLoad.put(entry.getKey(), receipt.remaining + missing);
            corrections.put(entry.getKey(), new Correction(run.collectedOutput, receipt.remaining, receipt.move.sample));
            restored += missing;
            iterator.remove();
        }
        return restored;
    }
}
