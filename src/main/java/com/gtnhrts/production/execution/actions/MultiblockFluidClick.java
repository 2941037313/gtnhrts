package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.production.execution.FluidDelivery;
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
    private int closedTicks;
    private com.gtnhrts.world.RemoteMteGuiProbe.Read refresh;
    private boolean unchangedAfterSync;

    MultiblockFluidClick(Minecraft mc, GuiClickDriver clicks, MultiblockWindow window,
                         FluidSlotSyncHandler tank, Slot slot, FluidStack fluid, ItemStack filled,
                         int unit, boolean wholeStack, int batchSize, boolean shared) {
        this(mc, clicks, window, tank, slot, fluid, filled, unit, wholeStack, batchSize, shared, false);
    }

    MultiblockFluidClick(Minecraft mc, GuiClickDriver clicks, MultiblockWindow window,
                         FluidSlotSyncHandler tank, Slot slot, FluidStack fluid, ItemStack filled,
                         int unit, boolean wholeStack, int batchSize, boolean shared, boolean keepSharedRemainder) {
        this(mc, clicks, window, tank, slot, fluid, filled, unit, wholeStack, batchSize, shared, keepSharedRemainder, null);
    }

    MultiblockFluidClick(Minecraft mc, GuiClickDriver clicks, MultiblockWindow window,
                         FluidSlotSyncHandler tank, Slot slot, FluidStack fluid, ItemStack filled,
                         int unit, boolean wholeStack, int batchSize, boolean shared, boolean keepSharedRemainder,
                         ActiveMachineRun reclaim) {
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
        if (reclaim != null && reclaim.splitOxygenReturn(window.pos(), name()) && window.ownedInput()
                && reclaim.hatchReturns.at(window.pos()).getOrDefault(name(), 0) == receipt.tankBefore) {
            receipt.returnUsage = FluidDelivery.forInput(reclaim.stage, name());
        }
        if (window.port() == MultiblockTransfers.Port.INPUT_HATCH && reclaim != null && reclaim.canCycleHatch(name())
                && (receipt.refill != null || reclaim.isComplete() && window.ownedInput())) {
            receipt.returnUsage = FluidDelivery.forInput(reclaim.stage, name());
        }
        receipt.origin = slot;
        receipt.keepSharedRemainder = keepSharedRemainder;
        trace("HATCH_PLAN");
        clicks.enqueueLeftClick(window.container(), slot.slotNumber);
    }

    void trace(String kind) {
        ProductionRecorder.transferStep(kind, window.pos(), ItemKey.fluid(name()),
                (pouring() ? "LOAD" : "DRAIN") + " tank=" + tankIndex() + " bagSlot=" + bagSlot()
                        + " requested=" + requested + "L tankBefore=" + receipt.tankBefore + "L");
    }

    int afterClose(Minecraft mc) {
        if (receipt.sent == 0 || unchangedAfterSync) return -1;
        int amount = receipt.afterClose(mc);
        if (amount > 0 && !pouring()) receipt.confirmDrain(window.tile(), amount);
        return amount;
    }

    // 关窗和光标归包是两条消息。先等归包，仍不清楚才复读原仓，期间不发送物品或液体点击。
    boolean refreshingAfterClose(Minecraft mc) {
        if (receipt.sent == 0 || !window.sameParts(mc)) return false;
        if (refresh == null) {
            if (com.gtnhrts.interaction.window.HeadlessContainerHelper.isServerContainerOpen(mc)
                    || com.gtnhrts.interaction.window.HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
            if (++closedTicks <= 6) return true;
            if (mc.thePlayer.inventory.getItemStack() != null) return false;
            refresh = new com.gtnhrts.world.RemoteMteGuiProbe.Read(window.pos());
        }
        if (refresh.pending(mc, (sync, open) -> {
            var live = receipt.slotIn(open);
            unchangedAfterSync = pouring() && live != null
                    && com.gtnhrts.interaction.window.ChestWindowSync.received(open)
                    && com.gtnhrts.world.RemoteMteGuiProbe.includesMainInventory(open)
                    && receipt.unchangedClick(mc, live);
        })) return true;
        trace(unchangedAfterSync ? "HATCH_UNCHANGED" : "HATCH_RECHECK");
        return false;
    }

    void cancelRefresh() {
        if (refresh != null) refresh.cancel();
    }

    String name() { return receipt.name; }
    int tankIndex() { return receipt.tankIndex; }
    int bagSlot() { return receipt.origin.getSlotIndex(); }
    boolean pouring() { return receipt.input != null; }
    int consumed() { return receipt.consumed; }
    ItemStack returnedCarrier() { return receipt.returnedCarrier; }
    ItemStack returnedOxygenTank(ActiveMachineRun run) {
        return receipt.sourceMb == 0 || ItemStack.areItemStacksEqual(receipt.source, run.reclaimedOxygenTank)
                ? receipt.returnedCarrier : null;
    }
    boolean keepSharedRemainder() { return receipt.keepSharedRemainder; }
    int confirmInput(ActiveMachineRun run, int poured) {
        return confirmInput(run, poured, -1L);
    }

    int confirmInput(ActiveMachineRun run, int poured,
                     long remainingUnreservedInventoryMb) {
        var empty = poured == receipt.sourceMb && ItemKeyAdapter.isEmptyFluidContainer(receipt.result)
                ? ItemKeyAdapter.fromStack(receipt.result) : null;
        int credited = receipt.confirmInput(run, window.pos(), window.tile(), poured, empty, !shared,
                remainingUnreservedInventoryMb);
        if (ItemStack.areItemStacksEqual(receipt.source, run.reclaimedOxygenTank)) run.reclaimedOxygenTank = null;
        if (poured > credited && poured < receipt.sourceMb && run.canTopUpSplitOxygen(name())) {
            var partial = receipt.carrierAfterPour(poured);
            if (partial != null) run.partialHatchCarriers.put(window.pos(), partial);
        }
        return credited;
    }

    private ClickReceipts.Hold hold(String why) {
        return new ClickReceipts.Hold(why + " @" + window.pos() + " " + receipt);
    }

    /** 0 等待，-1 未成交且容器已归位，CONSUMED 表示欠退量已用尽且原罐已归位。 */
    int advance(Minecraft mc, GuiClickDriver clicks, boolean stopBeforeDrain) {
        boolean changed = receipt.slotIn(window.container()) != tank || !receipt.sameFluid(tank)
                || !receipt.sameCapacity(tank) || receipt.returnUsage != null && !window.ownedInput();
        if (receipt.sent != 0 && changed) throw hold("流体槽位已变化");
        if (receipt.sent == 0 && !receipt.returningCursor && clicks.hasQueuedOps()
                && mc.thePlayer.inventory.getItemStack() == null
                && (stopBeforeDrain || changed || !receipt.origin.canTakeStack(mc.thePlayer)
                || !ItemStack.areItemStacksEqual(receipt.origin.getStack(), receipt.source))) {
            clicks.clear();
            return -1;
        }
        if (!clicks.isIdle()) {
            if (receipt.sent == 0 && !receipt.returningCursor && clicks.hasQueuedOps()
                    && mc.thePlayer.inventory.getItemStack() != null) {
                clicks.clear();
                receipt.returningCursor = true;
                return 0;
            }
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
            if (changed || !ItemStack.areItemStacksEqual(cursor, receipt.source) || !receipt.before.equals(receipt.read(mc))
                    || receipt.refill != null && now != receipt.tankBefore
                    || receipt.returnUsage != null && (now != receipt.tankBefore
                        || now != tank.getFluidTank().getFluidAmount() || !window.ownedInput())
                    || stopBeforeDrain) {
                receipt.returningCursor = true;
                return 0;
            }
        }
        if (receipt.refill != null) {
            // 仅发送第二次点击前复核本仓，已抽回则只按净增和槽差核销。
            int net = receipt.advanceRefill(mc, window.container(), tank, clicks,
                    () -> window.port() == MultiblockTransfers.Port.OUTPUT_HATCH || window.ownedInput());
            if (net < 0 && receipt.sent == 0) {
                receipt.returningCursor = true;
                return 0;
            }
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
            trace("HATCH_SENT");
            return 0;
        }

        active |= window.ownerActive(mc);
        if (++waited < 3) return 0;
        receipt.standingSupply = pouring();
        int amount = receipt.received(mc, tank, !receipt.returningCursor);
        int movement = pouring() ? now - receipt.tankBefore : receipt.tankBefore - now;
        if (receipt.returnUsage != null ? amount == MachineTransfer.Fluid.CONSUMED || amount > 0 && amount <= requested
                : pouring() && amount > 0 && amount == receipt.witnessed && amount <= requested
                || MultiblockTransfers.matchedFluid(requested, amount, receipt.witnessed, movement, pouring(),
                shared, active, batchSize)) {
            // 原窗口内确认光标与容器转换，归位后重核两侧，才允许更新订单。
            receipt.returningCursor = true;
            if (!receipt.returnCursor(mc, window.container(), clicks)) {
                clicks.tick(mc);
                return 0;
            }
            if (!pouring() && amount > 0) receipt.confirmDrain(window.tile(), amount);
            return amount;
        }
        if (waited >= MultiblockTransfers.WAIT_TICKS) {
            // 与单方块共用未成交判定。只归还原样的容器，不补发液槽点击。
            if (!receipt.returningCursor && receipt.unchangedClick(mc, tank)
                    && ItemStack.areItemStacksEqual(mc.thePlayer.inventory.getItemStack(), receipt.source)
                    && !com.gtnhrts.interaction.click.ClickReceipts.live().unsettled()) {
                receipt.returningCursor = true;
                waited = 0;
                trace("HATCH_RETURN_UNCHANGED");
                if (!clicks.ensureCursorEmpty(mc, window.container(), true, receipt.origin)) clicks.tick(mc);
                return 0;
            }
            // A predicted filled carrier may roll back after the cursor has been put down.
            // Reuse the existing bounded reselection only when both sides are exactly unchanged.
            if (movement == 0 && amount == 0 && receipt.returningCursor && receipt.returnUsage == null
                    && receipt.refill == null && mc.thePlayer.inventory.getItemStack() == null
                    && !com.gtnhrts.interaction.click.ClickReceipts.live().unsettled()
                    && ItemStack.areItemStacksEqual(receipt.origin.getStack(), receipt.source)
                    && receipt.before.equals(receipt.read(mc))) return -1;
            throw hold("流体收发未确认，背包变化 " + amount + "，仓内变化 " + movement);
        }
        return 0;
    }

    @Override public String toString() { return receipt + " waited=" + waited; }
}
