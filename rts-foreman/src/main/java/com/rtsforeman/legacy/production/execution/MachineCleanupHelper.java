package com.rtsforeman.legacy.production.execution;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.FluidGuiHelper;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 容器残留物品与冲突流体清理辅助类。
 *
 * <p>在装填下一批配方的输入原料之前，通过检测并清空单方块机器、多方块输入/输出总线与仓室、
 * 以及持久化合成格（如匠魂工作站）中遗留的非配方物品或冲突流体，防止跨配方污染卡机。</p>
 */
public final class MachineCleanupHelper {
    private MachineCleanupHelper() {}

    /**
     * 在 {@code inputSlots} 中查找第一个装有不属于 {@code allowedItems} 或 {@code allowedTools}
     * 的残留物品槽位（自动忽略虚拟电路 / 编程电路）。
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
     * 无视配方限制查找 {@code slots} 中的任意残留物品（用于完整清空容器）。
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
     * 在 {@code open} 容器中查找当前所装流体与 {@code expectedFluidName} 冲突的流体槽
     * （当 {@code expectedFluidName} 为 null 且 {@code inputTanksOnly} 为 true 时，匹配任意非空输入流体槽）。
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

    /** 判断玩家背包是否至少有一个槽位能够容纳给定的 {@code stack}。 */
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
