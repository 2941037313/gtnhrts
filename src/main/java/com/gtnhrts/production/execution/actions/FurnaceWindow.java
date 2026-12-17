package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

/** 打开熔炉后以窗口同步的格子和进度条为准。联机时窗口与世界里的方块实体可能是两个对象。 */
record FurnaceWindow(int inputs, int fuel, int burnTicks, int cookTicks, boolean lit) {
    static FurnaceWindow read(ContainerSlotAdapter slots, TileEntity worldTile, boolean lit) {
        Slot fuelSlot = slots.fuelSlot;
        TileEntityFurnace furnace = fuelSlot != null && fuelSlot.inventory instanceof TileEntityFurnace synced
                ? synced : worldTile instanceof TileEntityFurnace fallback ? fallback : null;
        Slot input = slots.machineInputSlots.isEmpty() ? null : slots.machineInputSlots.get(0);
        return new FurnaceWindow(count(input), count(fuelSlot),
                furnace == null ? 0 : Math.max(0, furnace.furnaceBurnTime),
                furnace == null ? 0 : Math.max(0, furnace.furnaceCookTime), lit);
    }

    private static int count(Slot slot) {
        ItemStack stack = slot == null ? null : slot.getStack();
        return stack == null ? 0 : Math.max(0, stack.stackSize);
    }

    boolean cooking() {
        // 取走最后一个成品后，残余火焰不代表有下一份在烧。
        return inputs > 0 && (burnTicks > 0 || lit);
    }

    boolean needsFuel() {
        return inputs > 0 && fuel == 0 && !cooking();
    }

    int fuelDeficit(int batches, int ticksPerBatch, int burnPerFuel) {
        // 原版熔炉断火后会丢失这一件的进度。只有在烧时才抵扣已完成的部分。
        int credit = cooking() ? Math.min(cookTicks, Math.max(0, ticksPerBatch - 1)) : 0;
        int ticks = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(
                batches, ticksPerBatch, burnTicks, fuel, burnPerFuel);
        return Math.max(0, ticks - credit);
    }
}
