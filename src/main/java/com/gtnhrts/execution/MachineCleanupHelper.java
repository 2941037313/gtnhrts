package com.gtnhrts.execution;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Container residual item &amp; fluid cleanup helper.
 *
 * <p>Prevents cross-recipe contamination on singleblock machines, multiblock input/output buses &amp; hatches,
 * and persistent crafting grids (Tinkers' Crafting Station) by detecting and clearing any leftover
 * items or conflicting fluids BEFORE loading the next craft's inputs.</p>
 */
public final class MachineCleanupHelper {
    private MachineCleanupHelper() {}

    /**
     * Finds the first slot in {@code inputSlots} containing a leftover item that does NOT belong to
     * {@code allowedItems} or {@code allowedTools} (ignoring Ghost/Programmed Circuits).
     */
    public static Slot findConflictingInputSlot(List<Slot> inputSlots,
                                                Map<ItemKey, Integer> allowedItems,
                                                Collection<ItemKey> allowedTools,
                                                Slot circuitSlot) {
        if (inputSlots == null || inputSlots.isEmpty()) return null;
        for (Slot s : inputSlots) {
            if (s == null || s == circuitSlot || !s.getHasStack()) continue;
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (isProgrammedCircuitStack(st)) continue;
            if (matchesAnyKey(st, allowedItems != null ? allowedItems.keySet() : null)) continue;
            if (matchesAnyKey(st, allowedTools)) continue;
            return s;
        }
        return null;
    }

    /**
     * Finds any residual item in {@code slots} regardless of recipe (for full container purge).
     */
    public static Slot findAnyNonCircuitItemSlot(List<Slot> slots, Slot circuitSlot) {
        if (slots == null) return null;
        for (Slot s : slots) {
            if (s == null || s == circuitSlot || !s.getHasStack()) continue;
            ItemStack st = s.getStack();
            if (st != null && st.stackSize > 0 && !isProgrammedCircuitStack(st)) {
                return s;
            }
        }
        return null;
    }

    /**
     * Finds a fluid tank in {@code open} whose current fluid conflicts with {@code expectedFluidName}
     * (or any non-empty tank when {@code expectedFluidName} is null and {@code inputTanksOnly} is true).
     */
    public static FluidSlotSyncHandler findConflictingInputFluidTank(Container open, String expectedFluidName) {
        if (open == null) return null;
        for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
            if (!fh.canFillSlot() || !fh.canDrainSlot()) continue;
            FluidStack cur = fh.getValue();
            if (cur == null || cur.getFluid() == null || cur.amount <= 0) continue;
            if (expectedFluidName == null || !cur.getFluid().getName().equalsIgnoreCase(expectedFluidName)) {
                return fh;
            }
        }
        return null;
    }

    /** Returns true if player inventory has at least one slot able to receive {@code stack}. */
    public static boolean canPlayerReceive(ContainerSlotAdapter slots, ItemStack stack) {
        if (slots == null || stack == null) return false;
        for (Slot ps : slots.playerSlots) {
            ItemStack cur = ps.getStack();
            if (cur == null) return true;
            if (cur.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(cur, stack)
                    && cur.stackSize < cur.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    public static boolean isProgrammedCircuitStack(ItemStack st) {
        if (st == null || st.getItem() == null) return false;
        String unloc = st.getItem().getUnlocalizedName(st);
        if (unloc != null) {
            String l = unloc.toLowerCase();
            if (l.contains("integrated_circuit") || l.contains("programmed_circuit")) return true;
        }
        String disp = st.getDisplayName();
        return disp != null && (disp.contains("Programmed Circuit") || disp.contains("编程电路"));
    }

    private static boolean matchesAnyKey(ItemStack stack, Collection<ItemKey> keys) {
        if (keys == null || keys.isEmpty()) return false;
        for (ItemKey k : keys) {
            if (k != null && !k.isFluid() && !k.isSmelteryFluid() && ItemKeyAdapter.stackMatches(stack, k)) {
                return true;
            }
        }
        return false;
    }
}
