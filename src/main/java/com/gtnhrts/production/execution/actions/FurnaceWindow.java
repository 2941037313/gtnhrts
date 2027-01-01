package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

/** 打开熔炉后以窗口同步的格子和进度条为准。联机时窗口与世界里的方块实体可能是两个对象。 */
record FurnaceWindow(int inputs, int fuel, int burnTicks, int cookTicks, boolean lit) {
    // 熔炉点火、熄火或区块重载时方块实体可能重建，联机窗口还有独立的同步副本。
    static boolean reopenedAtSameFurnace(TileEntity before, TileEntity now, Container open) {
        return open instanceof ContainerFurnace && before instanceof TileEntityFurnace
                && now instanceof TileEntityFurnace && !now.isInvalid()
                && before.getWorldObj() == now.getWorldObj()
                && before.xCoord == now.xCoord && before.yCoord == now.yCoord && before.zCoord == now.zCoord;
    }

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

    /**
     * 同一窗口长时间显示有原料和燃料，但进度和火焰都没有变化时，重新向服务器要一次快照。
     * 仅在收到新成品后重置次数，避免配方本身无效时不断开关界面。
     */
    static final class Refresh {
        private static final int QUIET_TICKS = 30;
        private int unchanged;
        private int lastRefreshAt = -1;
        private FurnaceWindow previous;

        boolean needed(FurnaceWindow window, int collected) {
            if (!window.equals(previous)) {
                previous = window;
                unchanged = 0;
            }
            if (window.inputs == 0 || window.needsFuel() || collected == lastRefreshAt) return false;
            if (++unchanged < QUIET_TICKS) return false;
            lastRefreshAt = collected;
            unchanged = 0;
            return true;
        }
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
