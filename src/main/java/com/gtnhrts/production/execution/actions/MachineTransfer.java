package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.FluidDelivery;
import com.gtnhrts.production.execution.TankContainerFill.PourThenDrain;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** 一次实际移动的证据。只保存栈的副本和槽位标识，暂停时不保留旧窗口或点击队列。 */
final class MachineTransfer {
    private MachineTransfer() {}

    // 只允许在同一台仍加载的设备、同一槽、同一装量上清理本次留下的余液。
    // 它不是库存或访问权限。换机、卸载或液位变化后，仍按原来的占用检查处理。
    private record Remainder(FluidStack fluid, int capacity, ItemStack carrier) {}
    private static final java.util.Map<TileEntity, java.util.Map<Integer, Remainder>> remainders =
            new java.util.WeakHashMap<>();

    static boolean leftByUs(TileEntity tile, Container open, FluidSlotSyncHandler tank) {
        if (tile == null || tile.isInvalid() || tank == null || !tank.canDrainSlot() || !tank.canFillSlot()) return false;
        var remembered = remainders.get(tile);
        if (remembered == null) return false;
        int slot = FluidGuiHelper.findFluidHandlers(open).indexOf(tank);
        var expected = remembered.get(slot);
        var current = tank.getValue();
        if (expected != null && current != null && expected.fluid.amount == current.amount
                && expected.fluid.isFluidEqual(current))
            return true;
        remembered.remove(slot);
        return false;
    }

    private static boolean reclaimable(ActiveMachineRun run, FluidStack fluid) {
        if (fluid == null || fluid.amount <= 0 || fluid.getFluid() == null) return false;
        String name = fluid.getFluid().getName().toLowerCase(java.util.Locale.ROOT);
        // 已经核对过入机数量。此处只判断余液是否属于本单，不再用未投料时的供给条件阻止回收。
        return (run.getPouredInputFluidMb(name) > 0 || run.reusedRemainders.contains(name))
                && run.canOwnInputRemainder(name);
    }

    /** 箱子收货时只判断是否值得回访。实际取液仍要在原机窗口核对液位和槽位。 */
    static boolean hasFinishedRemainder(ActiveMachineRun run, TileEntity tile) {
        return retainedInput(run, tile) != null;
    }

    static FluidStack retainedInput(ActiveMachineRun run, TileEntity tile) {
        if (tile == null || tile.isInvalid() || !run.isComplete() || run.hasRemainingInputsToLoad()) return null;
        var remembered = remainders.get(tile);
        if (remembered != null) {
            for (var rest : remembered.values()) if (reclaimable(run, rest.fluid)) return rest.fluid;
        }
        return null;
    }

    static FluidSlotSyncHandler finishedRemainder(ActiveMachineRun run, TileEntity tile, Container open) {
        if (!hasFinishedRemainder(run, tile)) return null;
        for (var tank : FluidGuiHelper.findFluidHandlers(open)) {
            if (reclaimable(run, tank.getValue()) && leftByUs(tile, open, tank)) return tank;
        }
        return null;
    }

    static void reuseInput(ActiveMachineRun run, TileEntity tile, Container open, FluidSlotSyncHandler tank,
                           int initial, int used) {
        if (used <= 0 || !leftByUs(tile, open, tank) || initial != tank.getValue().amount) return;
        String name = tank.getValue().getFluid().getName().toLowerCase(java.util.Locale.ROOT);
        if (run.getInitialStandingInputFluidMb(name) != initial) return;
        run.reusedRemainders.add(name);
        reduceRemainder(tile, FluidGuiHelper.findFluidHandlers(open).indexOf(tank), tank.getValue(), used);
    }

    private static void reduceRemainder(TileEntity tile, int slot, FluidStack before, int used) {
        var remembered = remainders.get(tile);
        if (remembered == null) return;
        var expected = remembered.get(slot);
        if (expected == null) return;
        if (!expected.fluid.isFluidEqual(before) || expected.fluid.amount != before.amount || used >= before.amount)
            remembered.remove(slot);
        else expected.fluid.amount -= used;
    }

    /** 上次投料的原罐优先。选中后仍要走和其它同液罐相同的停机、回执和净增核算。 */
    record TankReturn(int inventoryIndex, PourThenDrain plan) {}

    static TankReturn returnTank(Minecraft mc, TileEntity tile, FluidStack rest, java.util.Map<ItemKey, Integer> reserved) {
        var slots = remainders.get(tile);
        if (slots == null || rest == null) return null;
        for (var saved : slots.values()) {
            if (saved.carrier == null || saved.fluid.amount != rest.amount || !saved.fluid.isFluidEqual(rest)) continue;
            var inventory = mc.thePlayer.inventory.mainInventory;
            var left = new java.util.LinkedHashMap<>(reserved);
            for (int i = 0; i < ProductionInventory.limit(inventory); i++) {
                var stack = inventory[i];
                if (count(stack, saved.carrier) != 1
                        || ProductionInventory.availableInStack(stack, left) <= 0) continue;
                var plan = PourThenDrain.simulate(stack, rest, rest.amount, saved.capacity, rest.amount);
                if (plan != null && plan.gain() == rest.amount
                        && HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, plan.result()))
                    return new TankReturn(i, plan);
            }
        }
        return null;
    }

    enum Kind {
        INPUT(true), FUEL(true), TOOL_IN(true), RESTORE_MOLD(true), REINSTALL(true), RETURN_INPUT(true), OVEN_EMPTY(true),
        OUTPUT(false), OVEN_FILLED(false), TOOL_OUT(false), UNMOUNT(false), STORE_INPUT(false), RESIDUE(false);

        final boolean loading;
        Kind(boolean loading) { this.loading = loading; }
    }

    static int count(ItemStack stack, ItemStack sample) {
        return stack != null && stack.stackSize > 0 && ClickPrediction.sameKind(sample, stack) ? stack.stackSize : 0;
    }

    static int carried(InventoryPlayer inventory, ItemStack sample) {
        int total = count(inventory.getItemStack(), sample);
        for (ItemStack stack : ProductionInventory.slots(inventory.mainInventory)) total += count(stack, sample);
        return total;
    }

    // 普通路径必须两端相符。高速机可在下次同步前吞掉原料或补上产物，
    // 仅在同一批点击已收到 S32 且派发时观测到两端等量转移时采信该笔移动。
    static int solidAmount(int requested, int player, int machine, int witnessed, boolean accepted,
                           boolean dynamic) {
        return solidAmount(requested, player, machine, witnessed, accepted, dynamic, 0);
    }

    static int solidAmount(int requested, int player, int machine, int witnessed, boolean accepted,
                           boolean dynamic, int topUpLimit) {
        // 补满途中机器可能先吃掉原料，服务器退回的余量比客户端预测少。目标格最多回到满格。
        if (player > requested && player <= topUpLimit && requested > 0 && dynamic && accepted
                && witnessed == requested && machine <= requested) return player;
        if (witnessed > requested || accepted && witnessed > 0 && player != witnessed) return 0;
        var balance = new TransferBalance(requested, player, machine);
        return Math.max(0, balance.withProcessing(dynamic && accepted ? witnessed : 0, 1));
    }

    // S32 确认了点击，但背包可能又被较早的同步包覆盖。只对确实移空的整组在第 20 刻重读一次。
    static boolean rereadOutput(int wait, int requested, int witnessed, int removed, int gained, boolean accepted) {
        return wait == 20 && accepted && requested > 0 && witnessed == requested && removed == requested
                && gained >= 0 && gained < requested;
    }

    static final class Solid {
        final Kind kind;
        final ItemKey key;
        final ItemStack sample;
        final int machineSlot, index, reserved, machineBefore, playerBefore;
        final int originalRequest;
        int requested;
        Slot inputSource;
        private int witnessed;
        private int topUpLimit;
        ClickPrediction.MachineOutput output;
        private boolean consistent = true;
        private boolean awaitingAck;
        boolean attempted;
        boolean startedDuringDeposit;
        int productBefore = -1;
        boolean awaitingOutputSnapshot;
        int wait;

        Solid(InventoryPlayer player, Kind kind, Slot machine, ItemStack stack, ItemKey key, int requested, int reserved) {
            this.kind = kind;
            this.key = key;
            this.sample = stack.copy();
            this.originalRequest = this.requested = requested;
            this.reserved = reserved;
            machineSlot = machine.slotNumber;
            index = machine.getSlotIndex();
            machineBefore = count(machine.getStack(), sample);
            playerBefore = carried(player, sample);
        }

        Slot currentSlot(Container open) {
            if (machineSlot < 0 || machineSlot >= open.inventorySlots.size()) return null;
            Slot slot = open.getSlot(machineSlot);
            return slot != null && slot.slotNumber == machineSlot && slot.getSlotIndex() == index ? slot : null;
        }

        boolean matches(ContainerSlotAdapter slots, Slot slot) {
            if (slot == null || slot.getSlotIndex() != index) return false;
            return switch (kind) {
                case FUEL -> slot == slots.fuelSlot;
                case OVEN_EMPTY -> slot == slots.fluidContainerInSlot;
                case OVEN_FILLED -> slot == slots.fluidContainerOutSlot;
                case OUTPUT -> slots.machineOutputSlots.contains(slot);
                case TOOL_IN, TOOL_OUT, RESTORE_MOLD, REINSTALL, UNMOUNT -> slots.machineInputSlots.contains(slot) || slot == slots.specialSlot;
                default -> slots.machineInputSlots.contains(slot);
            };
        }

        // TaskManager 在下一次进入动作前已核实整个原版事务批次；拒绝或超时直接走 cancel。
        void accepted() { awaitingAck = false; }

        boolean partialInput() {
            return kind == Kind.INPUT && consistent && witnessed > 0 && witnessed < requested;
        }

        boolean onlyTopUpReturnPending() {
            return topUpLimit > 0 && consistent && witnessed == requested;
        }

        int witnessed() { return witnessed; }

        boolean witnessedTransfer(int amount) {
            return consistent && attempted && !awaitingAck && amount > 0 && amount <= requested && witnessed == amount;
        }

        /** A client overestimate can be corrected only by matching both sides of the move.
         * An empty machine slot alone is normal when a recipe starts immediately. */
        int correctedInput(InventoryPlayer inventory, Slot slot, int alreadyConsumed) {
            if (kind != Kind.INPUT || !witnessedTransfer(witnessed) || reserved != 0
                    || slot == null || slot.slotNumber != machineSlot || slot.getSlotIndex() != index
                    || ContainerSlotAdapter.isPlayerInventorySlot(slot)
                    || slot.getHasStack() && !MachineInputCheck.sameStack(sample, slot.getStack())) return -1;
            int actual = playerBefore - carried(inventory, sample);
            if (actual < 0 || actual >= witnessed || alreadyConsumed < 0) return -1;
            return new TransferBalance(requested, actual,
                    (long) count(slot.getStack(), sample) - machineBefore + alreadyConsumed).paired();
        }

        void dispatch(Minecraft mc, Container open, GuiClickDriver clicks) {
            Slot slot = open.getSlot(machineSlot);
            int before = count(slot.getStack(), sample);
            if (kind.loading && slot.getHasStack() && before == 0 && clicks.hasQueuedOps()) {
                if (kind == Kind.INPUT && inputSource != null) { clicks.cancelInputForRetry(); return; }
                throw new ClickReceipts.Hold("机器目标格物品已变化，请核对投料");
            }
            int player = carried(mc.thePlayer.inventory, sample);
            // 尚未从玩家格拿起就中断时，机器格不可能已经收到材料。
            int onCursor = count(mc.thePlayer.inventory.getItemStack(), sample);
            // enqueueMoveExact 在超过半组时先把多余物品放回来源格。
            boolean splittingAtSource = requested > sample.stackSize - requested && onCursor > requested;
            boolean mayTransfer = !kind.loading || (onCursor > 0 && !splittingAtSource);
            long beforeDispatch = clicks.dispatchCount();
            try {
                if (!clicks.tick(mc)) return;
            } finally {
                if (clicks.dispatchCount() != beforeDispatch) {
                    attempted |= mayTransfer;
                    awaitingAck = true;
                }
            }
            int sign = kind.loading ? 1 : -1;
            int moved = sign * (count(slot.getStack(), sample) - before);
            InventoryPlayer inventory = mc.thePlayer.inventory;
            int after = carried(inventory, sample);
            int spent = sign * (player - after);
            // 连点时 before 取自拿起前，分拍时取自放下前。两种情况都要看到同一目标格补满，
            // 用落下前已知的缺口核对预测，服务端在途再吃掉的数量只影响最终退回量。
            int predicted = originalRequest + clicks.extraInput();
            if (kind == Kind.INPUT && witnessed == 0 && clicks.topUpLimit() > 0
                    && clicks.dispatchCount() != beforeDispatch && player == playerBefore
                    && before + moved == machineBefore + originalRequest
                    && moved >= originalRequest && moved <= predicted
                    && spent >= predicted && spent <= clicks.topUpLimit()) {
                topUpLimit = clicks.topUpLimit();
                requested = witnessed = predicted;
            } else {
                if (moved != spent) consistent = false;
                witnessed += moved;
                if (kind == Kind.INPUT && consistent && moved > 0 && witnessed == predicted
                        && playerBefore - after == witnessed) requested = predicted;
            }
            if (moved != 0) attempted = true;
            // 两端在派发时等量转移，整窗回包前机器可能已经吃掉原料。仅放宽目标格的减少。
            if (kind == Kind.INPUT && consistent && moved > 0 && witnessed <= requested
                    && playerBefore - after == witnessed && !ContainerSlotAdapter.isPlayerInventorySlot(slot)) {
                int deposited = before + moved;
                ClickReceipts.live().allowConsumedInput(open, machineSlot, () -> {
                    if (currentSlot(open) != slot || carried(inventory, sample) != after) return false;
                    ItemStack rest = slot.getStack();
                    return rest == null || ClickPrediction.sameKind(rest, sample)
                            && rest.stackSize > 0 && rest.stackSize < deposited;
                });
            }
        }

        /** The rejected prediction is not a receipt. Count the actual cursor on the player
         * side, so returning unspent input can never count as feeding the machine twice. */
        CursorReturn recoverCursor(Minecraft mc, Container open, GuiClickDriver clicks,
                                   BooleanSupplier permitted, IntConsumer settle) {
            if (machineSlot < 0 || machineSlot >= open.inventorySlots.size() || !permitted.getAsBoolean()) return null;
            Slot slot = open.getSlot(machineSlot);
            InventoryPlayer inventory = mc.thePlayer.inventory;
            int held = count(inventory.getItemStack(), sample);
            if (held <= 0 || slot.getSlotIndex() != index || ContainerSlotAdapter.isPlayerInventorySlot(slot)
                    || slot.getHasStack() && count(slot.getStack(), sample) == 0) return null;
            int sign = kind.loading ? 1 : -1;
            int moved = sign * (playerBefore - carried(inventory, sample));
            int machine = sign * (count(slot.getStack(), sample) - machineBefore);
            boolean consumed = partialInput() && witnessedTransfer(moved) && machine < moved;
            if (moved < 0 || moved != machine && !consumed || kind.loading && (moved > requested || moved + held > sample.stackSize)
                    || !kind.loading && (moved < held || moved - held > requested || !attempted)) return null;

            int keep = kind.loading ? held : requested - (moved - held);
            Slot origin = kind == Kind.OUTPUT && slot.isItemValid(sample) ? slot : null;
            clicks.clear();
            return new CursorReturn(mc, open, keep, origin,
                    () -> permitted.getAsBoolean() && open.getSlot(machineSlot) == slot, () -> {
                int actual = sign * (playerBefore - carried(inventory, sample));
                // The machine can start or make more while we're putting items away.
                // Only a return to the machine itself can change the proven quantity.
                if (actual < 0 || actual > requested || actual != moved && (origin == null
                        || actual < moved - held || actual > moved
                        || machineBefore - count(slot.getStack(), sample) != actual))
                    throw new ClickReceipts.Hold("光标归位后机器与背包数量不符，请核对物料");
                settle.accept(actual);
            });
        }

        int gain(InventoryPlayer inventory) {
            return carried(inventory, sample) - playerBefore;
        }

        boolean needsOutputSnapshot(InventoryPlayer inventory, Slot slot) {
            return kind == Kind.OUTPUT && output != null && !awaitingOutputSnapshot
                    && inventory.getItemStack() == null && !slot.getHasStack()
                    && rereadOutput(wait, requested, witnessed, machineBefore, gain(inventory), witnessedTransfer(witnessed));
        }

        private int residueGain(InventoryPlayer inventory, Slot slot) {
            if (kind != Kind.RESIDUE || output == null || !attempted || awaitingAck
                    || inventory.getItemStack() != null) return -1;
            return OutputPickup.inputGain(sample, gain(inventory), slot);
        }

        boolean consumedResidue(InventoryPlayer inventory, Slot slot) {
            return residueGain(inventory, slot) == 0;
        }

        int confirmedTopUpLimit(InventoryPlayer inventory, Slot slot) {
            return kind == Kind.INPUT && witnessedTransfer(requested) && inventory.getItemStack() == null
                    && slot.slotNumber == machineSlot && slot.getSlotIndex() == index
                    && !ContainerSlotAdapter.isPlayerInventorySlot(slot)
                    && (!slot.getHasStack() || ClickPrediction.sameKind(slot.getStack(), sample)) ? topUpLimit : 0;
        }

        int received(InventoryPlayer inventory, Slot slot) {
            if (kind == Kind.RESIDUE && output != null) return Math.max(0, residueGain(inventory, slot));
            int sign = kind.loading ? 1 : -1;
            int player = -sign * gain(inventory);
            if ((kind == Kind.OUTPUT || kind == Kind.OVEN_FILLED) && output != null) {
                if (awaitingAck || output.received() > 0 && player != output.received()) return 0;
                // S32 只确认点击。机器已经补货时，来源格的减少量不能代表实收。
                return output.received() > 0 || player >= machineBefore || slot.getHasStack()
                        ? outputGain(inventory, slot, player) : 0;
            }
            if ((kind == Kind.STORE_INPUT || kind == Kind.RETURN_INPUT)
                    && (!witnessedTransfer(player) || slot.slotNumber != machineSlot || slot.getSlotIndex() != index
                    || slot.getHasStack() && count(slot.getStack(), sample) == 0)) return 0;
            if (kind == Kind.INPUT && slot.getHasStack() && !ClickPrediction.sameKind(slot.getStack(), sample)) return 0;
            int machine = sign * (count(slot.getStack(), sample) - machineBefore);
            boolean dynamic = kind != Kind.TOOL_IN && kind != Kind.TOOL_OUT
                    && kind != Kind.RESTORE_MOLD && kind != Kind.RESIDUE && kind != Kind.UNMOUNT && kind != Kind.REINSTALL
                    && kind != Kind.STORE_INPUT && kind != Kind.RETURN_INPUT;
            int limit = machine <= originalRequest ? confirmedTopUpLimit(inventory, slot) : 0;
            return solidAmount(requested, player, machine, witnessed, consistent && !awaitingAck, dynamic, limit);
        }

        int receivedOnReopen(InventoryPlayer inventory, Slot slot) {
            // 旧窗口的回执不会再到，重开后仍可核销已入包的部分产物。
            if ((kind == Kind.OUTPUT || kind == Kind.OVEN_FILLED) && output != null)
                return outputGain(inventory, slot, gain(inventory));
            return received(inventory, slot);
        }

        // A tiny batch can finish between the click and the next full window snapshot.
        // Only settle the input. The new output still has to be collected normally.
        int processedOnReopen(InventoryPlayer inventory, Slot slot, int products, int perInput, int perOutput) {
            if (kind != Kind.INPUT || !attempted || productBefore < 0 || products <= productBefore
                    || perInput <= 0 || perOutput <= 0 || inventory.getItemStack() != null
                    || slot.slotNumber != machineSlot || slot.getSlotIndex() != index
                    || slot.getHasStack() && !ClickPrediction.sameKind(slot.getStack(), sample)) return 0;
            var balance = new TransferBalance(requested, -gain(inventory), count(slot.getStack(), sample) - machineBefore);
            return balance.processed(witnessed, perInput, perOutput, products - productBefore);
        }

        boolean pendingOutputShift() {
            return kind == Kind.OUTPUT && output != null && attempted && awaitingAck && consistent
                    && output.received() == 0 && witnessed == requested && requested == machineBefore
                    && output.matchesPickup(sample, witnessed);
        }

        // 只撤销丢失回执的整组 Shift 预测。已接受的点击、拆堆和来源减少均不能据零增量重发。
        boolean rolledBackOutput(InventoryPlayer inventory, Slot slot) {
            if (!pendingOutputShift() || inventory.getItemStack() != null || gain(inventory) != 0) return false;
            int available = count(slot.getStack(), sample);
            return available >= machineBefore && available <= Math.min(sample.getMaxStackSize(), slot.getSlotStackLimit());
        }

        private int outputGain(InventoryPlayer inventory, Slot slot, int gain) {
            return attempted && consistent && inventory.getItemStack() == null
                    && (!slot.getHasStack() || ClickPrediction.sameKind(sample, slot.getStack()))
                    && gain > 0 && gain <= Math.min(sample.getMaxStackSize(), slot.getSlotStackLimit()) ? gain : 0;
        }

        boolean inputUnmoved(Minecraft mc, Slot slot) {
            return kind == Kind.INPUT && !startedDuringDeposit && !ClickReceipts.live().unsettled()
                    && mc.thePlayer.inventory.getItemStack() == null && gain(mc.thePlayer.inventory) == 0
                    && (confirmedNoOp(mc, slot) || correctedInput(mc.thePlayer.inventory, slot, 0) == 0);
        }

        boolean confirmedNoOp(Minecraft mc, Slot slot) {
            return consistent && !awaitingAck && witnessed == 0 && machineBefore == count(slot.getStack(), sample)
                    && playerBefore == carried(mc.thePlayer.inventory, sample);
        }

        @Override public String toString() {
            return kind + " slot=" + machineSlot + " index=" + index + " before=" + machineBefore
                    + " playerBefore=" + playerBefore + " requested=" + requested + " witnessed=" + witnessed;
        }
    }

    record Containers(int original, int converted, long convertedMb, long fluidMb) {
        // 临时只同步了光标、尚未同步背包中的返还容器时，不允许发送下一次点击。
        int transferred(Containers now, boolean pouring, int sourceMb, int sent, int maxPerCell, boolean batch) {
            int spent = original - now.original;
            int gained = now.converted - converted;
            if (spent <= 0 || spent > sent || spent != gained || !batch && spent != sent) return 0;
            long delta = now.convertedMb - convertedMb - (long) sourceMb * spent;
            if (delta != now.fluidMb - fluidMb) return 0;
            long amount = pouring ? -delta : delta;
            return amount > 0 && amount <= (long) spent * maxPerCell && amount <= Integer.MAX_VALUE
                    ? (int) amount : 0;
        }
    }

    // 旧液和借出的余液需要精确槽差。正常生产期间液槽可能持续进出液，
    // 同窗口点击导致的光标换罐与玩家持有的空满容器守恒可以独立证明这次转移。
    static boolean confirmedFluid(int amount, int tankDelta, boolean cursorChanged, boolean strict,
                                  boolean concurrentFlow) {
        // Production outputs may drain to pipes while a cell fills. Old stock and
        // borrowed liquid always require the exact tank delta.
        if (amount <= 0) return false;
        var balance = new TransferBalance(amount, amount, tankDelta);
        return balance.paired() > 0 || !strict && cursorChanged
                && (concurrentFlow || balance.withProcessing(amount, 1) > 0);
    }

    static final class Fluid {
        final ItemKey input;
        final ItemStack source, result;
        final FluidStack fluid;
        final String name;
        final int tankIndex, tankCapacity, sourceMb, maxPerCell, limit;
        int tankBefore;
        final boolean fillable, drainable, batch, strict, returnExcess;
        final Containers before;
        int sent, witnessed, wait, cooldown;
        boolean finishingClicks;
        Slot origin;
        boolean returnCursor(Minecraft mc, Container open, GuiClickDriver clicks) {
            boolean unchanged = sent == 0 || returnUsage != null && consumed == tankBefore;
            return clicks.ensureCursorEmpty(mc, open, false, unchanged || source.stackSize == 1 ? origin : null);
        }

        boolean returningCursor;
        String stopAfterCursorReturn;
        boolean standingSupply;
        boolean watchMold;
        boolean finishCell, canReturnCell;
        boolean reclaimingRemainder;
        boolean displaced, restoring;
        int resultBefore;
        PourThenDrain refill;
        private int usedDuringRefill;
        private boolean drainSent;
        // 仅由已核实归属的高炉输入仓提供，其他机器和输出仓仍按原定量核对。
        FluidDelivery returnUsage;
        ItemStack returnedCarrier;
        int consumed;
        // 仅限已核准的高炉余氧。零仍表示等待，耗尽时没有背包实收。
        static final int CONSUMED = -2;
        private int emptyTicks;
        boolean keepSharedRemainder;

        Fluid(Minecraft mc, Container open, FluidSlotSyncHandler tank, ItemStack stack, FluidStack fluid,
              ItemKey input, ItemStack filled, int unitMb, int limit, boolean batch, boolean strict, boolean returnExcess) {
            this.input = input;
            this.fluid = fluid.copy();
            name = fluid.getFluid().getName();
            source = stack.copy();
            result = filled != null ? filled.copy() : emptied(source, fluid.amount);
            this.limit = Math.min(limit, stack.stackSize);
            this.batch = batch;
            refill = input == null && !ItemKeyAdapter.isEmptyFluidContainer(source)
                    && !FluidGuiHelper.canDrainInto(tank, source) ? FluidGuiHelper.refillPlan(tank, source, unitMb) : null;
            if (refill != null && (refill.gain() != unitMb || !ClickPrediction.same(refill.result(), result)))
                throw new ClickReceipts.Hold("两步续装预演结果已变化 " + name);
            this.strict = strict || refill != null;
            this.returnExcess = returnExcess;
            tankIndex = FluidGuiHelper.findFluidHandlers(open).indexOf(tank);
            tankCapacity = capacity(tank);
            fillable = tank.canFillSlot();
            drainable = tank.canDrainSlot();
            tankBefore = FluidGuiHelper.getFluidAmountInTank(tank, name);
            FluidStack content = ItemKeyAdapter.getContainedFluid(source);
            sourceMb = content == null ? 0 : content.amount;
            maxPerCell = input != null ? sourceMb : ItemKeyAdapter.isPartialFluidContainer(source)
                    ? Math.max(unitMb, ItemKeyAdapter.getContainerCapacity(source) - sourceMb) : unitMb;
            if (result == null || tankIndex < 0 || this.limit <= 0 || maxPerCell <= 0
                    || input != null && tankCapacity <= 0) {
                throw new ClickReceipts.Hold("无法核对流体槽或空满容器配对 " + name);
            }
            before = read(mc);
        }

        int confirmInput(ActiveMachineRun run, BlockPos3 port, TileEntity tile, int amount, ItemKey empty,
                         boolean privateInput) {
            return confirmInput(run, port, tile, amount, empty, privateInput, -1L);
        }

        int confirmInput(ActiveMachineRun run, BlockPos3 port, TileEntity tile, int amount, ItemKey empty,
                         boolean privateInput, long remainingUnreservedInventoryMb) {
            boolean keep = !watchMold && !finishCell && privateInput && tile != null;
            var receipt = run.confirmFluidInput(port, input, amount, empty, keep,
                    keepSharedRemainder ? remainingUnreservedInventoryMb : -1L);
            int retained = finishCell && run.castingSwitch == null ? run.useLastCell() : receipt.retained();
            if (amount > receipt.credited() && retained == 0) {
                var after = amount == sourceMb ? result : carrierAfterPour(amount);
                if (after != null) run.lastPourCarriers.put(name, after.copy());
            }
            if (retained > 0) {
                FluidStack rest = fluid.copy();
                rest.amount = retained;
                ItemStack carrier = carrierAfterPour(amount);
                remainders.computeIfAbsent(tile, k -> new java.util.HashMap<>())
                        .put(tankIndex, new Remainder(rest, tankCapacity, carrier));
            } else if (remainders.containsKey(tile)) {
                remainders.get(tile).remove(tankIndex);
            }
            return receipt.credited();
        }

        void confirmDrain(TileEntity tile, int amount) {
            if (fillable && input == null) reduceRemainder(tile, tankIndex, fluid, amount);
        }

        /** 记住投料后的液量和其他标签。背包里可能同时有多只同型号、同流体的缸。 */
        ItemStack carrierAfterPour(int amount) {
            if (source.stackSize != 1 || sourceMb <= amount || !(source.getItem() instanceof IFluidContainerItem carrier)
                    || !ItemKeyAdapter.isBulkFluidCarrier(source)) return null;
            ItemStack copy = source.copy();
            try {
                var poured = carrier.drain(copy, amount, true);
                return poured != null && poured.amount == amount && poured.isFluidEqual(fluid) ? copy : null;
            } catch (RuntimeException | LinkageError unsupported) {
                return null;
            }
        }

        String transferKind() {
            if (refill != null) return "POUR_THEN_DRAIN";
            if (reclaimingRemainder) return "REMAINDER_RETURN";
            return input == null ? "FLUID_OUT" : "FLUID_IN";
        }

        /** 调用方每刻核对窗口和设备。两次点击共用操作前的背包快照，只结算净增。 */
        int advanceRefill(Minecraft mc, Container open, FluidSlotSyncHandler tank, GuiClickDriver clicks) {
            return advanceRefill(mc, open, tank, clicks, () -> true);
        }

        int advanceRefill(Minecraft mc, Container open, FluidSlotSyncHandler tank, GuiClickDriver clicks,
                          BooleanSupplier mayDrain) {
            if (tank == null || reopen(open) != tank || !sameFluid(tank)) {
                if (sent == 0) return -1;
                throw new ClickReceipts.Hold("续装液槽已变化 " + name);
            }
            var held = mc.thePlayer.inventory.getItemStack();
            int level = FluidGuiHelper.getFluidAmountInTank(tank, name);
            if (returningCursor) {
                if (!returnCursor(mc, open, clicks)) {
                    clicks.tick(mc);
                    return 0;
                }
                int net = received(mc, tank, false);
                if (net == CONSUMED || net > 0 && net == witnessed) return net;
            } else if (sent == 0) {
                if (!readyForRefill(mc, tank)) return -1;
                sent = 1;
                if (!FluidGuiHelper.clickFluidSlot(tank, false)) throw new ClickReceipts.Hold("未能点击液槽存液");
                wait = 0;
                return 0;
            } else {
                int middle = tankBefore - usedDuringRefill + refill.poured();
                int expected = drainSent ? tankBefore - refill.gain() : middle;
                var next = drainSent ? result : refill.intermediate();
                // 光标与液位分包同步。高炉第二拍以实际容器净增与仓内整批耗用合计核对。
                if (drainSent && returnUsage == null && received(mc, tank, true) > 0) {
                    returningCursor = true;
                    wait = 0;
                    return 0;
                }
                // 第一拍已把原罐倒入。管道可同步抽走一部分，只允许安全地抽回，不能重发第一拍。
                boolean atTarget = level == expected || (returnUsage != null
                        ? drainSent ? level < expected : returnUsage.extraBatches(middle, level) >= 0
                        : !drainSent && level != tankBefore && level > refill.poured()
                            && (level < middle || refill.gain() == maxPerCell && level > middle));
                if (atTarget && tank.getFluidTank().getFluidAmount() == level
                        && (drainSent && returnUsage != null || ClickPrediction.same(held, next))) {
                    if (!drainSent && level > 0) {
                        if (!mayDrain.getAsBoolean() || read(mc).fluidMb() != before.fluidMb() - refill.poured()
                                || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, result))
                            throw new ClickReceipts.Hold("存液后无法安全抽回，请核对液槽和背包 " + name);
                        if (!FluidGuiHelper.canDrainInto(tank, held)) {
                            // 大罐仍有液体时，高炉恰好开工会让下一击变成补满。按新缺口补一次，
                            // 保留最初的背包基线，两次临时倒入都不算作产出。
                            var extra = usedDuringRefill == 0 && returnUsage != null && level < middle
                                    ? FluidGuiHelper.refillPlan(tank, held, level) : null;
                            if (extra == null) {
                                if (++wait < 60) return 0;
                                throw new ClickReceipts.Hold("续装未确认，请核对液槽和背包 " + name);
                            }
                            usedDuringRefill = middle - level;
                            refill = new PourThenDrain(refill.poured() + extra.poured(), refill.gain(),
                                    extra.intermediate(), extra.result());
                            if (!FluidGuiHelper.clickFluidSlot(tank, false))
                                throw new ClickReceipts.Hold("未能补回加工时消耗的液量 " + name);
                            wait = 0;
                            return 0;
                        }
                        drainSent = true;
                        if (!FluidGuiHelper.clickFluidSlot(tank, false)) throw new ClickReceipts.Hold("未能点击液槽抽回");
                        wait = 0;
                        return 0;
                    }
                    if (received(mc, tank, true) != 0) {
                        returningCursor = true;
                        wait = 0;
                        return 0;
                    }
                }
            }
            if (++wait >= 60) throw new ClickReceipts.Hold("续装未确认，请核对液槽和背包 " + name);
            return 0;
        }

        private boolean readyForRefill(Minecraft mc, FluidSlotSyncHandler tank) {
            if (tank == null || !sameFluid(tank) || !sameCapacity(tank) || tank.getFluidTank() == null
                    || tank.getFluidTank().getFluidAmount() != tankBefore
                    || FluidGuiHelper.getFluidAmountInTank(tank, name) != tankBefore) return false;
            var held = mc.thePlayer.inventory.getItemStack();
            return ClickPrediction.same(source, held) && before.equals(read(mc))
                    && HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, result)
                    && canStartRefill(tank, held);
        }

        private boolean canStartRefill(FluidSlotSyncHandler tank, ItemStack held) {
            var live = FluidGuiHelper.refillPlan(tank, held, refill.gain());
            return live != null && live.poured() == refill.poured() && live.gain() == refill.gain()
                    && ClickPrediction.same(live.intermediate(), refill.intermediate())
                    && ClickPrediction.same(live.result(), result);
        }

        static ItemStack returnEmpty(ItemStack source, FluidStack liquid) {
            if (!ItemKeyAdapter.isPartialFluidContainer(source)) return emptied(source, liquid.amount);
            var one = source.copy();
            one.stackSize = 1;
            try {
                var drained = ((IFluidContainerItem) one.getItem()).drain(one, liquid.amount, true);
                return drained != null && drained.amount == liquid.amount && liquid.isFluidEqual(drained)
                        && ItemKeyAdapter.isEmptyFluidContainer(one) ? one : null;
            } catch (RuntimeException | LinkageError unsupported) {
                return null;
            }
        }

        private static ItemStack emptied(ItemStack source, int mb) {
            ItemStack one = source.copy();
            one.stackSize = 1;
            try {
                ItemStack empty = FluidContainerRegistry.drainFluidContainer(one);
                if (empty != null) return empty;
            } catch (LinkageError unavailable) {
                // 可变装量容器可以直接用物品接口在副本上验证空罐，不依赖固定容器注册表。
                if (!(one.getItem() instanceof IFluidContainerItem)) return null;
            } catch (RuntimeException invalid) {
                return null;
            }
            try {
                if (one.getItem() instanceof IFluidContainerItem container) {
                    container.drain(one, mb, true);
                    if (ItemKeyAdapter.isEmptyFluidContainer(one)) return one;
                }
                return one.getItem().hasContainerItem(one) ? one.getItem().getContainerItem(one) : null;
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        private static int capacity(FluidSlotSyncHandler tank) {
            return tank.getFluidTank() == null ? 0 : tank.getFluidTank().getCapacity();
        }

        FluidSlotSyncHandler slotIn(Container open) {
            var tanks = FluidGuiHelper.findFluidHandlers(open);
            return tankIndex < tanks.size() ? tanks.get(tankIndex) : null;
        }

        boolean sameCapacity(FluidSlotSyncHandler tank) {
            return tank != null && tank.canFillSlot() == fillable && tank.canDrainSlot() == drainable
                    && capacity(tank) == tankCapacity;
        }

        FluidSlotSyncHandler reopen(Container open) {
            var tank = slotIn(open);
            return sameCapacity(tank) ? tank : null;
        }

        // Before the first click an operating machine may already have used some of this liquid.
        // Keep the original baseline once a click was sent, or when handling someone else's fluid.
        boolean readyToPour(FluidSlotSyncHandler tank, boolean fedByRun) {
            int live = FluidGuiHelper.getFluidAmountInTank(tank, name);
            if (live != tank.getFluidTank().getFluidAmount() || !sameFluid(tank)) return false;
            if (live == tankBefore) return true;
            if (!fedByRun || sent != 0 || live > tankBefore || input == null || strict || watchMold
                    || restoring || displaced || standingSupply || reclaimingRemainder) return false;
            tankBefore = live;
            return true;
        }

        boolean sameFluid(FluidSlotSyncHandler tank) {
            FluidStack current = tank.getValue();
            return current == null || current.amount <= 0 || fluid.isFluidEqual(current);
        }

        // 只允许同一容器实际发生的装量变化。可变容量罐会保留部分液体和原来的附加 NBT。
        boolean converted(ItemStack stack, int mb) {
            if (count(stack, result) > 0) return true;
            if (source.getItem() != stack.getItem() || !ItemKeyAdapter.isPartialFluidContainer(source)) return false;
            if (input != null && mb == 0 && result.isItemEqual(stack) && ItemKeyAdapter.isEmptyUniversalFluidCell(stack)
                    && (stack.getTagCompound() == null || stack.getTagCompound().hasNoTags())
                    && (result.getTagCompound() == null || result.getTagCompound().hasNoTags())) return true;
            int change = input != null ? sourceMb - mb : mb - sourceMb;
            if (change <= 0 || change > maxPerCell) return false;
            ItemStack one = source.copy();
            one.stackSize = 1;
            IFluidContainerItem item = (IFluidContainerItem) one.getItem();
            try {
                if (input != null) item.drain(one, change, true);
                else {
                    FluidStack added = fluid.copy();
                    added.amount = change;
                    item.fill(one, added, true);
                }
                return count(stack, one) > 0;
            } catch (RuntimeException | LinkageError ignored) {
                return false;
            }
        }

        String diagnostic(Minecraft mc) {
            return "cursor=" + describeStack(mc.thePlayer.inventory.getItemStack())
                    + " fluid.source=" + describeStack(source) + " slot=" + (origin == null ? -1 : origin.slotNumber)
                    + " sent=" + sent + " fluid.before=" + before + " fluid.read(mc)=" + read(mc);
        }

        private static String describeStack(ItemStack stack) {
            if (stack == null) return "empty";
            var held = ItemKeyAdapter.getContainedFluid(stack.copy());
            return ItemKeyAdapter.getCachedRegistryId(stack.getItem()) + "@" + stack.getItemDamage() + "x" + stack.stackSize
                    + (held == null || held.getFluid() == null ? "" : "(" + held.getFluid().getName() + "=" + held.amount + "L)");
        }

        Containers read(Minecraft mc) {
            var inv = mc.thePlayer.inventory;
            int original = 0, converted = 0;
            long convertedMb = 0, all = 0;
            for (int i = -1, n = ProductionInventory.limit(inv.mainInventory); i < n; i++) {
                ItemStack st = i == -1 ? inv.getItemStack() : inv.mainInventory[i];
                if (st == null || st.stackSize <= 0) continue;
                FluidStack held = ItemKeyAdapter.getContainedFluid(st);
                if (held != null && held.amount > 0 && !held.isFluidEqual(fluid)) continue;
                int mb = held == null ? 0 : Math.max(0, held.amount);
                all += (long) mb * st.stackSize;
                if (count(st, source) > 0) original += st.stackSize;
                else if (converted(st, mb)) {
                    converted += st.stackSize;
                    convertedMb += (long) mb * st.stackSize;
                }
            }
            return new Containers(original, converted, convertedMb, all);
        }

        /** 余氧和临时倒入的原罐存量可以一起开完末批。只冲销该口欠退量。 */
        private boolean consumedOnly(Minecraft mc, FluidSlotSyncHandler tank, Containers now, boolean observeCursor) {
            if (tankBefore <= 0 || tank.isPhantom() || FluidGuiHelper.getFluidAmountInTank(tank, name) != 0
                    || tank.getFluidTank().getFluidAmount() != 0) {
                emptyTicks = 0;
                return false;
            }
            long loss = before.fluidMb - now.fluidMb;
            if (loss < 0 || loss > (refill == null ? 0 : refill.poured())
                    || returnUsage.extraBatches(tankBefore + (int) loss, 0) <= 0) return false;
            var expected = loss == 0 ? source : loss == refill.poured() ? refill.intermediate()
                    : carrierAfterPour((int) loss);
            var actual = observeCursor ? mc.thePlayer.inventory.getItemStack() : origin.getStack();
            if (expected == null || !ClickPrediction.same(expected, actual)
                    || !observeCursor && !ClickPrediction.same(returnedCarrier, actual)
                    || now.original != before.original - (loss == 0 ? 0 : 1)
                    || now.converted != before.converted || now.convertedMb != before.convertedMb) return false;
            // 抽液后空槽可能先于满罐到达。原光标没变时沿用开仓的空槽同步期。
            if (observeCursor && (refill == null || drainSent && loss == refill.poured())
                    && ++emptyTicks < 20) return false;
            consumed = tankBefore;
            returnedCarrier = actual.copy();
            return true;
        }

        // 单个右键逐次发送。上一笔已有实物回报时，最后一次没换罐不能抹掉前面成功的部分。
        // 停止发送后才允许按已完成的数量结账，且仅有最后一笔可能尚未返回。
        private int transferred(Containers now, boolean ending) {
            int amount = before.transferred(now, input != null, sourceMb, sent, maxPerCell, batch);
            if (amount > 0 || !ending || batch || sent < 2 || witnessed <= 0 || refill != null) return amount;
            int previous = before.transferred(now, input != null, sourceMb, sent - 1, maxPerCell, false);
            return previous == witnessed ? previous : 0;
        }

        boolean unchangedClick(Minecraft mc, FluidSlotSyncHandler tank) {
            return !strict && !restoring && !displaced && refill == null && returnUsage == null
                    && witnessed == 0 && sent > 0 && sameCapacity(tank) && sameFluid(tank)
                    && before.equals(read(mc)) && FluidGuiHelper.getFluidAmountInTank(tank, name) == tankBefore;
        }

        // 液面包不在本地转换容器。丢窗后只验净变化，先存后抽必须已发出第二拍。
        int afterClose(Minecraft mc) {
            if (mc.thePlayer.inventory.getItemStack() != null || returnUsage != null || strict && refill == null
                    || refill != null && !drainSent || sent <= 0) return 0;
            int amount = transferred(read(mc), true);
            return witnessed == 0 || amount == witnessed || input != null && sent > 1 && !batch
                    && !strict && !displaced && !restoring && amount > witnessed ? amount : 0;
        }

        // 关窗时可能错过了光标换罐，重开时机器又已经用掉了部分投料。
        // 只补认已同步背包中的实际换罐量，不用这条规则推算收液或归还暂存液。
        int reopenedPour(Minecraft mc, FluidSlotSyncHandler tank) {
            if (input == null || restoring || displaced || strict || !sameCapacity(tank) || !sameFluid(tank)) return 0;
            int amount = afterClose(mc);
            return FluidGuiHelper.getFluidAmountInTank(tank, name) - tankBefore < amount ? amount : 0;
        }

        int received(Minecraft mc, FluidSlotSyncHandler tank, boolean observeCursor) {
            if (sent <= 0 || tank == null || !sameFluid(tank)) return 0;
            Containers now = read(mc);
            int mb = transferred(now, finishingClicks && !observeCursor);
            if (mb == 0 && returnUsage != null && consumedOnly(mc, tank, now, observeCursor)) return CONSUMED;
            if (mb <= 0 || mb < witnessed || refill != null && (!drainSent || returnUsage != null && mb > refill.gain())) return 0;
            int changed = before.original - now.original;
            if (observeCursor) {
                ItemStack cursor = mc.thePlayer.inventory.getItemStack();
                FluidStack held = ItemKeyAdapter.getContainedFluid(cursor);
                // 有些容器把成品放回光标，将未使用的原容器送入背包。两种次序都要求完整转换。
                boolean originalsLeft = changed < source.stackSize && count(cursor, source) == source.stackSize - changed;
                boolean returned = cursor != null && cursor.stackSize <= changed
                        && converted(cursor, held == null ? 0 : held.amount);
                if (!originalsLeft && !returned && (cursor != null || changed != source.stackSize)) return 0;
                witnessed = mb;
            }
            if (finishingClicks && !observeCursor && !strict) witnessed = mb;
            int delta = FluidGuiHelper.getFluidAmountInTank(tank, name) - tankBefore;
            if (returnUsage != null) {
                int live = tankBefore + delta;
                if (witnessed != mb || tank.getFluidTank().getFluidAmount() != live
                        || returnUsage.extraBatches(tankBefore - mb, live) < 0) return 0;
                consumed = tankBefore - mb - live;
                if (observeCursor) {
                    var cursor = mc.thePlayer.inventory.getItemStack();
                    if (cursor != null && cursor.stackSize == 1 && ItemKeyAdapter.isBulkFluidCarrier(cursor)
                            && converted(cursor, sourceMb + mb)) returnedCarrier = cursor.copy();
                }
                return mb;
            }
            return confirmedFluid(mb, input != null ? delta : -delta, witnessed == mb, strict && refill == null,
                    input == null || standingSupply || !strict) ? mb : 0;
        }

        @Override public String toString() {
            return name + " tank=" + tankIndex + " before=" + tankBefore + " cells=" + sent + "/" + limit
                    + " witnessed=" + witnessed + " held=" + before;
        }
    }
}
