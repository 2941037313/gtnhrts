package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

/** 点击 GT 储罐的液面。整组和单个都只点一次，按实际容器转换和背包液量结算。 */
final class GtTankClick {
    static final int RETRY_SPLIT = -2;
    private final Container window;
    private final TileEntity tile;
    private final FluidSlotSyncHandler tank;
    private final MachineTransfer.Fluid receipt;
    private final Slot source, splitOrigin;
    private final int unit;
    private boolean pickup;
    private int wait;
    private int afterOriginal;

    static FluidSlotSyncHandler tank(Container open, String fluid, boolean pour) {
        for (var slot : FluidGuiHelper.findFluidHandlers(open)) {
            if (slot.getFluidTank() == null || (pour ? !slot.canFillSlot() : !slot.canDrainSlot())) continue;
            FluidStack stored = slot.getValue();
            if (stored == null || stored.amount <= 0) {
                if (pour) return slot;
            } else if (stored.getFluid() != null && fluid.equalsIgnoreCase(stored.getFluid().getName())) return slot;
        }
        return null;
    }

    static int cells(int available, int room, int unit, int need, int stored, boolean exact) {
        if (unit <= 0 || need <= 0 || stored <= 0) return 0;
        int wanted = exact ? need / unit : 1 + (need - 1) / unit;
        return Math.max(0, Math.min(Math.min(available, room), Math.min(wanted, stored / unit)));
    }

    static boolean canTake(TileEntity tile, FluidSlotSyncHandler tank, ItemStack stack, int quota) {
        if (stack == null || tank == null || tank.getFluidTank() == null) return false;
        if (ItemKeyAdapter.isEmptyFluidContainer(stack)) return FluidGuiHelper.canDrainInto(tank, stack);
        if (!GtStorageTank.safeForRefill(tile, tank.getFluidTank().getCapacity())) return false;
        return FluidGuiHelper.canDrainInto(tank, stack) || FluidGuiHelper.refillPlan(tank, stack, quota) != null;
    }

    static GtTankClick take(Minecraft mc, GuiClickDriver driver, Container open, TileEntity tile,
                            ContainerSlotAdapter slots, Slot src, FluidSlotSyncHandler tank, int available,
                            int need, boolean exact) {
        var fluid = tank.getValue();
        var fit = FluidGuiHelper.drainFit(slots, src, fluid, true);
        if (fit.source() != null && !ItemKeyAdapter.isEmptyFluidContainer(src.getStack())
                && !GtStorageTank.safeForRefill(tile, tank.getFluidTank().getCapacity()))
            throw new ClickReceipts.Hold("无法排除储罐液体销毁，已停止续装");
        if (fit.source() == null || !canTake(tile, tank, src.getStack(), need)
                || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) return null;
        int n = cells(available, fit.room(), fit.unitMb(), need, fluid.amount, exact);
        if (n == 0) return null;
        return new GtTankClick(mc, driver, open, tile, slots, src, tank, fluid, fit.filled(), fit.unitMb(), n);
    }

    static GtTankClick put(Minecraft mc, GuiClickDriver driver, Container open, TileEntity tile,
                           ContainerSlotAdapter slots, Slot src, int maxCells) {
        var fluid = ItemKeyAdapter.getContainedFluid(src.getStack());
        if (fluid == null || fluid.amount <= 0 || fluid.getFluid() == null) return null;
        String name = fluid.getFluid().getName();
        var tank = tank(open, name, true);
        if (!FluidGuiHelper.canPourFrom(tank, src.getStack(), name)) return null;
        int space = tank.getFluidTank().getCapacity() - tank.getFluidTank().getFluidAmount();
        int n = Math.min(Math.min(maxCells, src.getStack().stackSize), space / fluid.amount);
        if (n <= 0 || n < src.getStack().stackSize && FluidGuiHelper.countFreePlayerSlots(slots) == 0) return null;
        return new GtTankClick(mc, driver, open, tile, slots, src, tank, fluid, null, fluid.amount, n);
    }

    private GtTankClick(Minecraft mc, GuiClickDriver driver, Container open, TileEntity tile,
                        ContainerSlotAdapter slots, Slot src, FluidSlotSyncHandler tank,
                        FluidStack fluid, ItemStack filled, int unit, int cells) {
        this.window = open;
        this.tile = tile;
        this.tank = tank;
        this.unit = unit;
        var sample = src.getStack().copy();
        Slot pickupSlot = src;
        if (cells > 1 && cells < sample.stackSize) {
            // 在背包中先拆出准确的一组，避免把几十个空单元逐个送进机器等灌装。
            for (var slot : slots.playerSlots) {
                if (slot != src && !slot.getHasStack() && slot.isItemValid(sample) && slot.getSlotStackLimit() >= cells) {
                    pickupSlot = slot;
                    break;
                }
            }
            if (pickupSlot == src) cells = 1;
            else sample.stackSize = cells;
        }
        source = pickupSlot;
        var input = filled == null ? ItemKey.fluid(fluid.getFluid().getName()) : null;
        receipt = new MachineTransfer.Fluid(mc, open, tank, sample, fluid, input, filled,
                unit, cells, cells == sample.stackSize, false, false);
        receipt.origin = source;
        receipt.standingSupply = true;
        splitOrigin = source != src ? src : null;
        if (splitOrigin != null) driver.enqueuePlayerSplit(mc, open, src, source, cells);
    }

    boolean hasSentFluidClick() { return receipt.sent > 0; }

    int cellCount() { return receipt.before.original() - afterOriginal; }

    /** 返回 0 表示等待，RETRY_SPLIT 表示背包已归位，-1 表示液位已变，正数为已收到的升数。 */
    int advance(Minecraft mc, Container open, TileEntity current, GuiClickDriver driver) {
        if (open != window || tile == null || tile != current || tile.isInvalid() || !GtStorageTank.matchesWindow(open, current)
                || receipt.reopen(open) != tank || !receipt.sameFluid(tank))
            throw new ClickReceipts.Hold("储罐或液面已变化，请核对手中容器");
        if (!driver.isIdle()) {
            driver.tick(mc);
            return 0;
        }
        if (!pickup) {
            var held = mc.thePlayer.inventory.getItemStack();
            boolean ready = held == null && ClickPrediction.same(source.getStack(), receipt.source)
                    && (splitOrigin == null || !driver.inputDrift());
            if (splitOrigin != null && !ready) {
                // 光标和背包可能分包更新。总量守恒后才放回同种单元，重新按实时库存选料。
                if (ClickReceipts.live().unsettled()) return 0;
                if ((held == null || ClickPrediction.sameKind(held, receipt.source))
                        && receipt.before.equals(receipt.read(mc))) {
                    if (!driver.returnInput(mc, open, splitOrigin)) return 0;
                    driver.clear();
                    return RETRY_SPLIT;
                }
                if (++wait < 40) return 0;
            }
            if (!ready || !source.canTakeStack(mc.thePlayer))
                throw new ClickReceipts.Hold("储罐取放前容器已变化");
            driver.enqueueLeftClick(open, source.slotNumber);
            pickup = true;
            return 0;
        }
        if (receipt.refill != null) {
            if (!GtStorageTank.safeForRefill(current, receipt.tankCapacity))
                throw new ClickReceipts.Hold("储罐销毁模式或容量已变化，请核对容器");
            int net = receipt.advanceRefill(mc, open, tank, driver);
            if (net > 0) afterOriginal = receipt.read(mc).original();
            return net;
        }
        if (receipt.sent == 0 && !receipt.returningCursor) {
            var held = mc.thePlayer.inventory.getItemStack();
            if (!ClickPrediction.same(receipt.source, held) || !receipt.before.equals(receipt.read(mc))) {
                if (++wait < 40) return 0;
                throw new ClickReceipts.Hold("储罐容器未到光标，请核对背包");
            }
            boolean pour = receipt.input != null;
            if (!pour && receipt.sourceMb > 0 && !GtStorageTank.safeForRefill(current, receipt.tankCapacity))
                throw new ClickReceipts.Hold("储罐销毁模式已变化，请核对手中容器");
            int level = tank.getFluidTank().getFluidAmount();
            boolean ready = pour ? FluidGuiHelper.canPourFrom(tank, held, receipt.name)
                    && receipt.tankCapacity - level >= (long) unit * receipt.limit
                    : FluidGuiHelper.canDrainInto(tank, held) && level >= (long) unit * receipt.limit
                    && (unit >= receipt.maxPerCell || level == receipt.tankBefore);
            if (ready) {
                receipt.sent = receipt.limit;
                if (!FluidGuiHelper.clickFluidSlot(tank, receipt.batch))
                    throw new ClickReceipts.Hold("未能点击储罐液面");
                wait = 0;
                return 0;
            }
            receipt.returningCursor = true;
        }
        if (!receipt.returningCursor) {
            if (receipt.received(mc, tank, true) <= 0) {
                if (++wait < 60) return 0;
                throw new ClickReceipts.Hold("储罐点击后未确认容器转换，请核对背包");
            }
            receipt.returningCursor = true;
        }
        if (!receipt.returnCursor(mc, open, driver)) {
            driver.tick(mc);
            return 0;
        }
        if (receipt.sent == 0) return -1;
        int amount = receipt.received(mc, tank, false);
        if (amount <= 0 || amount != receipt.witnessed) {
            if (++wait < 60) return 0;
            throw new ClickReceipts.Hold("储罐操作后未确认容器归位，请核对背包");
        }
        afterOriginal = receipt.read(mc).original();
        return amount;
    }
}
