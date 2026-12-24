package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.Map;

/**
 * 小额分装只使用玩家已调好容量的 GT 容量烧瓶。所有装卸试算在副本上完成，
 * 实际转换必须逐笔经过储罐输入、输出槽和背包核对。不会把其它烧瓶当作通用单元。
 */
final class MeteredPortion {
    final ItemStack tank;
    private final String fluidName;
    private final int available;
    final int amount;
    private final ItemStack emptyFlask;
    private final ItemStack filledFlask;
    private final ItemStack[] steps;
    private int step;
    private int emptyBefore;

    MeteredPortion(ItemStack tank, String fluidName, int available, int amount, ItemStack emptyFlask,
                   ItemStack filledFlask, ItemStack sourceCell, ItemStack emptyCell, ItemStack remainder) {
        if (amount <= 0 || amount >= 1000 || available <= amount) throw new IllegalArgumentException("Invalid portion");
        this.tank = tank;
        this.fluidName = fluidName;
        this.available = available;
        this.amount = amount;
        this.emptyFlask = emptyFlask;
        this.filledFlask = filledFlask;
        steps = sourceCell == null ? new ItemStack[]{emptyFlask, filledFlask}
                : new ItemStack[]{sourceCell, emptyCell, emptyFlask, filledFlask, emptyCell, remainder};
    }

    static boolean unreserved(ItemStack stack, Map<ItemKey, Integer> reserved) {
        if (stack == null || stack.stackSize <= 0) return false;
        return reserved == null || reserved.isEmpty()
                || FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, ItemKeyAdapter.fromStack(stack)) == 0;
    }

    static MeteredPortion plan(ItemStack source, ItemStack[] inventory, String name, int need,
                               Map<ItemKey, Integer> reserved) {
        if (need <= 0 || need >= 1000 || !ItemKeyAdapter.isBulkFluidCarrier(source)
                || !unreserved(source, reserved)) return null;
        FluidStack fluid = ItemKeyAdapter.getContainedFluid(source);
        if (fluid == null || fluid.amount <= need || !fluid.getFluid().getName().equalsIgnoreCase(name)) return null;
        ItemStack empty = null;
        for (var st : ProductionInventory.slots(inventory)) {
            if (st != null && st.getItem() instanceof gregtech.common.items.ItemVolumetricFlask
                    && ItemKeyAdapter.getContainerCapacity(st) == need && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && unreserved(st, reserved)) {
                empty = one(st);
                break;
            }
        }
        if (empty == null) return null;
        ItemStack filled = filledCopy(empty, fluid, need);
        if (filled == null || !unreserved(filled, reserved) || count(inventory, filled) != 0) return null;
        if (TankDecantAction.canPlace(source)) {
            return new MeteredPortion(source, name, fluid.amount, need, empty, filled, null, null, null);
        }
        // 大型金属单元不能放地。用可完整容纳该单元的空 GT 储罐中转，最后将余液装回单元。
        if (!"gregtech:gt.metaitem.01".equalsIgnoreCase(ItemKeyAdapter.getCachedRegistryId(source.getItem()))
                || source.getItemDamage() < 32405 || source.getItemDamage() > 32420) return null;
        ItemStack cell = one(source);
        FluidStack drained = ((IFluidContainerItem) cell.getItem()).drain(cell, fluid.amount, true);
        if (drained == null || drained.amount != fluid.amount || !drained.isFluidEqual(fluid)
                || !ItemKeyAdapter.isEmptyFluidContainer(cell) || !unreserved(cell, reserved)) return null;
        FluidStack rest = fluid.copy();
        rest.amount -= need;
        ItemStack remaining = filledCopy(cell, rest, rest.amount);
        if (remaining == null) return null;
        for (var buffer : ProductionInventory.slots(inventory)) {
            if (!TankDecantAction.canPlace(buffer) || TankDecantAction.isStandaloneDecantTank(buffer)
                    || !ItemKeyAdapter.isEmptyFluidContainer(buffer) || !unreserved(buffer, reserved)) continue;
            var tag = buffer.getTagCompound();
            if (tag != null && (tag.getBoolean("mVoidFluidPart") || tag.getBoolean("mLockFluid"))) continue;
            if (filledCopy(buffer, fluid, fluid.amount) != null) {
                return new MeteredPortion(buffer, name, fluid.amount, need, empty, filled, one(source), cell, remaining);
            }
        }
        return null;
    }

    private static ItemStack one(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.stackSize = 1;
        return copy;
    }

    static ItemStack filledCopy(ItemStack empty, FluidStack available, int expected) {
        ItemStack copy = one(empty);
        if (!(copy.getItem() instanceof IFluidContainerItem container) || expected <= 0
                || container.fill(copy, available.copy(), true) != expected) return null;
        FluidStack actual = container.getFluid(copy);
        return actual != null && actual.amount == expected && actual.isFluidEqual(available) ? copy : null;
    }

    int initialTankAmount() { return steps.length == 2 ? available : 0; }
    int finalTankAmount() { return steps.length == 2 ? available - amount : 0; }
    boolean recoveringCell() { return step == 4; }
    int tankBefore() {
        if (step == 0) return initialTankAmount();
        return recoveringCell() ? available - amount : available;
    }
    ItemStack input() { return steps[step]; }
    ItemStack output() { return steps[step + 1]; }
    boolean advance() {
        step += 2;
        return step == steps.length;
    }

    static boolean same(ItemStack expected, ItemStack actual) {
        return actual != null && actual.stackSize > 0 && expected.isItemEqual(actual)
                && ItemStack.areItemStackTagsEqual(expected, actual);
    }

    static int count(ItemStack[] inventory, ItemStack expected) {
        int result = 0;
        for (var st : ProductionInventory.slots(inventory)) if (same(expected, st)) result += st.stackSize;
        return result;
    }

    boolean matches(ItemStack stack) {
        return same(filledFlask, stack) && stack.stackSize == 1;
    }

    FluidGuiHelper.SelectedFluidSlot select(ContainerSlotAdapter slots, String name, int need,
                                            Map<ItemKey, Integer> reserved) {
        if (need != amount || !fluidName.equalsIgnoreCase(name)
                || !unreserved(emptyFlask, reserved) || !unreserved(filledFlask, reserved)) return null;
        emptyBefore = 0;
        FluidGuiHelper.SelectedFluidSlot result = null;
        for (var slot : slots.playerSlots) {
            if (same(emptyFlask, slot.getStack())) emptyBefore += slot.getStack().stackSize;
            if (same(filledFlask, slot.getStack())) {
                if (result != null || !matches(slot.getStack())) return null;
                result = new FluidGuiHelper.SelectedFluidSlot(slot, 1);
            }
        }
        return result;
    }

    int carried(ItemStack[] inventory, ItemStack cursor) {
        return amount * (count(inventory, filledFlask) + (same(filledFlask, cursor) ? cursor.stackSize : 0));
    }

    /** 普通流体转移回执还须对应原来选中的这一只定量烧瓶。 */
    boolean confirmed(ItemStack[] inventory, ItemStack cursor, int transferred) {
        return transferred == amount && carried(inventory, cursor) == 0 && receivedEmpty(inventory, cursor);
    }

    boolean receivedEmpty(ItemStack[] inventory, ItemStack cursor) {
        return count(inventory, emptyFlask) + (same(emptyFlask, cursor) ? cursor.stackSize : 0) == emptyBefore + 1;
    }
}
