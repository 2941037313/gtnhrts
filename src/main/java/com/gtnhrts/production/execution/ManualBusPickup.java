package com.gtnhrts.production.execution;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 玩家操作时调度器会让出窗口。在同一个实际输出总线上核对取走的成品，全程只读。 */
final class ManualBusPickup {
    /** 总线和背包槽位可能分两个包到达。两边都确认后才移动基线，单边变化只等几刻。 */
    static final class Transfer {
        private int busBefore, playerBefore, unmatchedTicks;

        Transfer(int bus, int player) {
            busBefore = bus;
            playerBefore = player;
        }

        // 先核对整条总线的实际可见数量，再把确认收货量限制在订单余量内。
        int sampleForRun(ActiveMachineRun run, BlockPos3 pos, int bus, int player) {
            int visible = Math.max(busBefore, bus);
            if (visible > 0 && !run.canCollectWholeStack(pos, visible)) {
                busBefore = bus;
                playerBefore = player;
                unmatchedTicks = 0;
                return 0;
            }
            return sample(bus, player, run.stage.expectedOutputCount - run.collectedOutput);
        }

        int sample(int bus, int player, int remaining) {
            int removed = busBefore - bus;
            int received = player - playerBefore;
            int amount = confirmed(removed, received, remaining);
            if (removed == 0 && received == 0) {
                unmatchedTicks = 0;
            } else if (amount > 0 || removed < 0 || received < 0 || ++unmatchedTicks >= 6) {
                busBefore = bus;
                playerBefore = player;
                unmatchedTicks = 0;
            }
            return amount;
        }
    }

    static int confirmed(int removed, int received, int remaining) {
        int moved = new TransferBalance(Integer.MAX_VALUE, received, removed).paired();
        return Math.max(0, Math.min(moved, remaining));
    }

    static WorldStation owner(ActiveMachineRun run, BlockPos3 bus) {
        if (run.boundLine != null || !run.isMultiblock() || run.isComplete()
                || (!run.loadedOnce && run.uncollectedFedOutput() == 0)
                || run.stage.recipe.primaryOutput.isFluid()) return null;
        if (run.assignedStation.outputBuses.contains(bus)) return run.assignedStation;
        if (run.parallel != null) {
            for (var member : run.parallel.members) if (member.outputBuses.contains(bus)) return member;
        }
        return null;
    }

    private final Map<ItemKey, Transfer> moves = new LinkedHashMap<>();
    void forget(ItemKey key) { moves.remove(key); }

    // A visible stack explicitly identified as pre-existing or above this feed's yield
    // must not silently reappear in the cross-window bag delta.
    private record OutsideFeed(ItemKey item, int visible, int bag, boolean prior) {}
    private OutsideFeed outside;
    private Container open;
    private net.minecraft.tileentity.TileEntity host;
    private ActiveMachineRun active;

    /** Bind only to the player's own GT window. A slot move inside either inventory changes neither total. */
    boolean observe(Minecraft mc, Collection<ActiveMachineRun> running, ProductionJob job) {
        Container current = HeadlessContainerHelper.isPlayerOwnedWindow(mc) ? mc.thePlayer.openContainer : null;
        if (current != open) {
            boolean last = open != null && current == null && sample(mc, running, job);
            moves.clear();
            outside = null;
            open = current;
            host = null;
            active = null;
            if (open == null) return last;
        }
        return open != null && sample(mc, running, job);
    }

    private boolean sample(Minecraft mc, Collection<ActiveMachineRun> running, ProductionJob job) {
        if (!(open instanceof ModularContainer mui) || !(mui.getGuiData() instanceof PosGuiData data)
                || data instanceof gregtech.api.modularui2.CoverGuiData || mc.thePlayer.inventory.getItemStack() != null)
            return false;
        var tile = data.getTileEntity();
        if (tile == null || tile.isInvalid() || tile != mc.theWorld.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord)
                || host != null && host != tile) return false;
        var pos = new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
        var access = com.gtnhrts.world.StorageAccessConfig.get();
        for (var run : running) {
            if (run.boundLine != null || run.checkingOldOutputs || run.isComplete()
                    || run.interruptedTransfer != null || run.outputDrainReceipt != null
                    || run.otherRunPorts.contains(pos) || run.assignedStation == null) continue;
            for (var station : MachinePorts.controllers(run)) {
                boolean single = station.type == com.gtnhrts.world.StationType.GT_SINGLEBLOCK && pos.equals(station.pos)
                        && tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt
                        && gt.getMetaTileID() == station.metaTileId;
                boolean feed = station.inputBuses.contains(pos) || station.inputHatches.contains(pos);
                boolean tank = station.inputHatches.contains(pos) || station.outputHatches.contains(pos);
                if (!single && !feed && !station.outputBuses.contains(pos) && !tank) continue;
                if (!access.canOperateDirectly(station) || !single && (access.portAccess(station, pos)
                        != com.gtnhrts.world.StorageAccessConfig.Access.ALLOWED || !(tank
                        ? GtMachineInspector.liveFluidHatch(mc.theWorld, station, pos, feed)
                        : GtMachineInspector.liveItemBus(mc.theWorld, station, pos, feed)))
                        || run.activeExternalController(mc.theWorld) != null || active != null && active != run) {
                    moves.clear();
                    return false;
                }
                host = tile;
                active = run;
                var slots = ContainerSlotAdapter.inspect(open, single ? station : null, tile);
                if (!single) com.gtnhrts.world.WorkshopObservations.get().window(pos, open,
                        feed ? slots.machineInputSlots : slots.machineOutputSlots);
                boolean changed = false;
                int available = run.uncollectedFedOutput();
                if (single || feed) {
                    for (var needs : List.of(run.remainingItemsToLoad, run.remainingFluidsToLoad)) {
                        for (var e : needs.entrySet()) {
                            var key = e.getKey();
                            if (e.getValue() <= 0 || !single && tank != key.isFluid()
                                    || key.matches(run.stage.recipe.primaryOutput)) continue;
                            changed |= read(mc, job, pos, key, true, single, slots.machineInputSlots, e.getValue());
                        }
                    }
                }
                var product = run.stage.recipe.primaryOutput;
                if (single || !feed && tank == product.isFluid()) {
                    changed |= read(mc, job, pos, product, false, single, slots.machineOutputSlots, available);
                }
                return changed;
            }
        }
        moves.clear();
        return false;
    }

    private boolean read(Minecraft mc, ProductionJob job, BlockPos3 pos, ItemKey key, boolean input,
                         boolean single, List<Slot> slots, int limit) {
        int total = 0;
        boolean empty = true;
        if (key.isFluid()) {
            for (var tank : FluidGuiHelper.findFluidHandlers(open)) {
                if (input ? !tank.canFillSlot() : !tank.canDrainSlot() || single && tank.canFillSlot()) continue;
                total = StageSupplies.add(total, FluidGuiHelper.getFluidAmountInTank(tank, key.getFluidName()));
            }
        } else {
            if (slots.isEmpty()) return false;
            for (var slot : slots) {
                if (!slot.getHasStack()) continue;
                empty = false;
                if (ItemKeyAdapter.stackMatches(slot.getStack(), key))
                    total = StageSupplies.add(total, slot.getStack().stackSize);
            }
        }
        int bag = JobRecoveryManager.countTargetInInventory(mc, key);
        if (!input) {
            if (outside != null && outside.item.equals(key)) {
                int moved = Math.min(outside.visible - total, bag - outside.bag);
                if (moved > 0) job.excludePriorPickup(active, key, moved, bag, outside.prior);
                outside = null;
            }
            // Preserve stock seen before the first feed across a window close. Never attribute
            // a withdrawal crossing that floor, or a stack larger than the fed quota, to this run.
            int floor = active.manualOutputFloor.getOrDefault(pos, 0);
            boolean prior = limit == 0 || total <= floor;
            if (total > 0 && (prior || total - floor > limit)) outside = new OutsideFeed(key, total, bag, prior);
            if (limit == 0 || total < floor || total - floor > limit) {
                active.manualOutputFloor.put(pos, limit == 0 ? total : Math.min(floor, total));
                moves.remove(key);
                return false;
            }
            total -= floor;
            limit = Math.min(limit, active.stage.expectedOutputCount - active.collectedOutput);
        }
        int from = input ? bag : total, to = input ? total : bag;
        var move = moves.get(key);
        if (move == null) {
            moves.put(key, new Transfer(from, to));
            return false;
        }
        int n = !input && !single && !key.isFluid() ? move.sampleForRun(active, pos, total, bag)
                : move.sample(from, to, input ? Integer.MAX_VALUE : limit);
        if (n <= 0) return false;
        if (input) {
            if (!active.manualInput(pos, key, n, total)) return false;
        } else {
            active.collectedOutput += n;
            active.reconcilePlayerOutput();
            if (!single && !key.isFluid() && empty) active.confirmCollectedBuses(java.util.Set.of(pos));
        }
        job.manualTransfer(active, pos, key, n, input);
        return true;
    }
}
