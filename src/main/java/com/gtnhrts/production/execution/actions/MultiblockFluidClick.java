package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/** 绑定到物理仓的一次 MUI 点击。收发和单机共用容器守恒核验，整叠也只发一次。 */
final class MultiblockFluidClick {
    private final MultiblockWindow window;
    private final FluidSlotSyncHandler tank;
    private final MachineTransfer.Fluid receipt;
    private final int requested, batchSize;
    private final boolean shared;
    private boolean active;
    private int waited;

    MultiblockFluidClick(Minecraft mc, GuiClickDriver clicks, MultiblockWindow window,
                         FluidSlotSyncHandler tank, Slot slot, FluidStack fluid, ItemStack filled,
                         int unit, boolean wholeStack, int batchSize, boolean shared) {
        this(mc, clicks, window, tank, slot, fluid, filled, unit, wholeStack, batchSize, shared, false);
    }

    MultiblockFluidClick(Minecraft mc, GuiClickDriver clicks, MultiblockWindow window,
                         FluidSlotSyncHandler tank, Slot slot, FluidStack fluid, ItemStack filled,
                         int unit, boolean wholeStack, int batchSize, boolean shared, boolean keepSharedRemainder) {
        this.window = window;
        this.tank = tank;
        this.batchSize = batchSize;
        this.shared = shared;
        var stack = slot.getStack();
        int units = wholeStack ? stack.stackSize : 1;
        if (!slot.canTakeStack(mc.thePlayer) || unit <= 0 || units <= 0 || (long) unit * units > Integer.MAX_VALUE
                || tank == null || tank.getFluidTank() == null || mc.thePlayer.inventory.getItemStack() != null) {
            throw new ClickReceipts.Hold("容器或仓位不可用 @" + window.pos());
        }
        requested = unit * units;
        ItemKey input = filled == null ? ItemKey.fluid(fluid.getFluid().getName()) : null;
        receipt = new MachineTransfer.Fluid(mc, window.container(), tank, stack, fluid, input, filled,
                unit, units, wholeStack, batchSize <= 0 && shared && input == null, false);
        if (receipt.refill != null && window.port() != MultiblockTransfers.Port.OUTPUT_HATCH)
            throw hold("输入仓无法确认控制器停机，禁止先存后抽");
        receipt.origin = slot;
        receipt.keepSharedRemainder = keepSharedRemainder;
        clicks.enqueueLeftClick(window.container(), slot.slotNumber);
    }

    String name() { return receipt.name; }
    boolean pouring() { return receipt.input != null; }
    boolean keepSharedRemainder() { return receipt.keepSharedRemainder; }
    int confirmInput(com.gtnhrts.production.execution.ActiveMachineRun run, int poured) {
        return confirmInput(run, poured, -1L);
    }

    int confirmInput(com.gtnhrts.production.execution.ActiveMachineRun run, int poured,
                     long remainingUnreservedInventoryMb) {
        var empty = poured == receipt.sourceMb && ItemKeyAdapter.isEmptyFluidContainer(receipt.result)
                ? ItemKeyAdapter.fromStack(receipt.result) : null;
        return receipt.confirmInput(run, window.pos(), window.tile(), poured, empty, !shared,
                remainingUnreservedInventoryMb);
    }

    private ClickReceipts.Hold hold(String why) {
        return new ClickReceipts.Hold(why + " @" + window.pos() + " " + receipt);
    }

    /** 0 等待、-1 未发出流体点击且原容器已归位。已发送的点击绝不重发。 */
    int advance(Minecraft mc, GuiClickDriver clicks, boolean clearingInput) {
        if (receipt.slotIn(window.container()) != tank || !receipt.sameFluid(tank)
                || receipt.sent != 0 && !receipt.sameCapacity(tank)) throw hold("流体槽位已变化");
        if (!clicks.isIdle()) {
            if (receipt.sent == 0 && !receipt.returningCursor && clicks.hasQueuedOps()
                    && mc.thePlayer.inventory.getItemStack() != null)
                throw hold("取容器前光标已变化");
            clicks.tick(mc);
            return 0;
        }
        int now = FluidGuiHelper.getFluidAmountInTank(tank, name());
        if (receipt.sent == 0) {
            if (receipt.returningCursor) {
                if (receipt.returnCursor(mc, window.container(), clicks)) return -1;
                clicks.tick(mc);
                return 0;
            }
            var cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && ++waited < MultiblockTransfers.WAIT_TICKS) return 0;
            if (!ItemStack.areItemStacksEqual(cursor, receipt.source) || !receipt.before.equals(receipt.read(mc)))
                throw hold("流体容器或背包已变化");
            if (!receipt.sameCapacity(tank) || receipt.refill != null && now != receipt.tankBefore
                    || clearingInput && !pouring() && !window.idleInput(mc)) {
                receipt.returningCursor = true;
                return 0;
            }
        }
        if (receipt.refill != null) {
            int net = receipt.advanceRefill(mc, window.container(), tank, clicks);
            if (net > 0) receipt.confirmDrain(window.tile(), net);
            return net;
        }
        if (receipt.sent == 0) {
            var cursor = mc.thePlayer.inventory.getItemStack();
            boolean canTransfer = pouring() ? FluidGuiHelper.canPourFrom(tank, cursor, name())
                    : FluidGuiHelper.canDrainInto(tank, cursor);
            // 液位改变后仍须确认整次请求都装得下，尤其是可部分灌装的大罐。
            if (!canTransfer || now != receipt.tankBefore && (pouring() ? receipt.tankCapacity - now < requested
                    || receipt.tankCapacity - receipt.tankBefore < requested : now < requested
                    || (ItemKeyAdapter.isPartialFluidContainer(cursor) && receipt.maxPerCell > requested))) {
                // 尚未发包，先归还原容器，再按最新液位选择装量。
                receipt.returningCursor = true;
                return 0;
            }
            active = window.ownerActive(mc);
            waited = 0;
            receipt.sent = receipt.limit;
            if (!FluidGuiHelper.clickFluidSlot(tank, receipt.batch)) throw hold("未能发出流体点击");
            return 0;
        }

        active |= window.ownerActive(mc);
        if (++waited < 3) return 0;
        receipt.standingSupply = pouring() && (shared || active);
        int amount = receipt.received(mc, tank, !receipt.returningCursor);
        int movement = pouring() ? now - receipt.tankBefore : receipt.tankBefore - now;
        if (MultiblockTransfers.matchedFluid(requested, amount, receipt.witnessed, movement, pouring(),
                shared, active, batchSize)) {
            // 原窗口内确认光标与容器转换，归位后重核两侧，才允许更新订单。
            receipt.returningCursor = true;
            if (!receipt.returnCursor(mc, window.container(), clicks)) {
                clicks.tick(mc);
                return 0;
            }
            if (!pouring()) receipt.confirmDrain(window.tile(), amount);
            return amount;
        }
        if (waited >= MultiblockTransfers.WAIT_TICKS) {
            throw hold("流体收发未确认，背包变化 " + amount + "，仓内变化 " + movement);
        }
        return 0;
    }

    @Override public String toString() { return receipt + " waited=" + waited; }
}
