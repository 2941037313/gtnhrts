package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.List;
import java.util.Map;

/** 产线端口的容器读数和槽位选择。只读窗口和背包，点击仍由动作驱动。 */
final class LinePortInventory {
    private LinePortInventory() {}

    /** 点击队列完成并清空光标后才核对背包，箱内物品可能已被漏斗抽走。 */
    record PendingMove(Container window, ItemKey key, int before, int units) {
        int delivered(int after) {
            int debit = before - after;
            return debit > 0 && debit <= units ? debit : 0;
        }

        int confirmed(int after, int movedItems, int unit, boolean feed) {
            return confirmed(after, movedItems, unit, feed, false);
        }

        int confirmed(int after, int movedItems, int unit, boolean feed, boolean witnessed) {
            long moved = (long) movedItems * unit;
            long delta = feed ? (long) before - after : (long) after - before;
            if (!feed && witnessed && !key.isFluid() && delta > moved) delta = moved;
            return moved > 0 && moved <= units && moved == delta ? (int) moved : 0;
        }
    }

    static int resolveFluidPerContainerMb(ItemStack st) {
        if (st == null) return 1000;
        net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
        if (fs != null && fs.amount > 0) return fs.amount;
        int cap = ItemKeyAdapter.getContainerCapacity(st);
        return cap > 0 ? cap : 1000;
    }

    static int countPlayerUnits(Minecraft mc, ItemKey out) {
        if (out.isFluid()) {
            return FluidGuiHelper.countFluidInPlayerInventory(mc, out.getFluidName());
        }
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && ItemKeyAdapter.stackMatches(st, out)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /** 旧货和收货使用同一个匹配条件。统计固体时无需把箱子里的每个物品都当作流体容器解析。 */
    static int countInOutputSlots(List<Slot> slots, ItemKey target) {
        long count = 0;
        for (Slot s : slots) {
            if (!s.getHasStack()) continue;
            ItemStack st = s.getStack();
            if (!target.isFluid()) {
                if (ItemKeyAdapter.stackMatches(st, target)) count += st.stackSize;
                continue;
            }
            if (!ItemKeyAdapter.canSupplyMachineFluid(st)) continue;
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null && fk.matches(target)) count += (long) fs.amount * st.stackSize;
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, count);
    }

    static int countMatching(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target)) {
                sum = (int) Math.min(Integer.MAX_VALUE, (long) sum + Math.max(0, e.getValue()));
            }
        }
        return sum;
    }

    record FluidFeed(Slot slot, int count, int volume) {}

    /** 箱口没有回抽通道，最多投入需求以内的完整容器。其它配方预订的满单元要留在背包。 */
    static FluidFeed fluidFeed(List<Slot> slots, ItemKey key, int need, Map<ItemKey, Integer> reserved) {
        var keep = new java.util.LinkedHashMap<>(reserved);
        FluidFeed best = null;
        for (var slot : slots) {
            var stack = slot.getStack();
            int free = ProductionInventory.availableInStack(stack, keep);
            if (free <= 0 || !ItemKeyAdapter.stackMatches(stack, key)) continue;
            var liquid = ItemKeyAdapter.getContainedFluid(stack);
            if (liquid == null || liquid.amount <= 0 || liquid.amount > need
                    || best != null && liquid.amount <= best.volume()) continue;
            best = new FluidFeed(slot, Math.min(free, need / liquid.amount), liquid.amount);
        }
        return best;
    }

    static Slot findMatchingPlayerSlot(List<Slot> playerSlots, ItemKey key) {
        for (Slot s : playerSlots) {
            if (ProductionInventory.usable(s.getStack()) > 0 && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    static int freeSpace(Slot slot, ItemStack sample) {
        int limit = Math.min(slot.getSlotStackLimit(), sample.getMaxStackSize());
        return Math.max(0, limit - (slot.getHasStack() ? slot.getStack().stackSize : 0));
    }

    static Slot findDestinationSlot(List<Slot> dstSlots, ItemStack sample) {
        return findDestinationSlot(dstSlots, sample, 1);
    }

    /** 优先一趟放完，同样能放下时再合堆，避免漏斗每抽一件就追着补一件。 */
    static Slot findDestinationSlot(List<Slot> dstSlots, ItemStack sample, int requested) {
        Slot best = null;
        int bestFit = 0;
        for (Slot s : dstSlots) {
            if (!s.isItemValid(sample)) continue;
            ItemStack cur = s.getStack();
            if (cur != null && (!cur.isItemEqual(sample) || !ItemStack.areItemStackTagsEqual(cur, sample))) continue;
            int fit = Math.min(requested, freeSpace(s, sample));
            if (fit <= 0) continue;
            if (fit == requested && cur != null) return s;
            if (best == null || fit > bestFit || (fit == bestFit && cur != null && !best.getHasStack())) {
                best = s;
                bestFit = fit;
            }
        }
        return best;
    }
}
