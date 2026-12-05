package com.gtnhrts.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.execution.MachineCleanupHelper;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-purpose machine harvest &amp; cleanup step used by:
 * <ul>
 *   <li><b>Interruption Recovery</b>: visits previously in-flight machines/multiblocks, collects any
 *       finished outputs/catalysts and leftover items/fluids so replanning counts real world progress;</li>
 *   <li><b>On-Demand Machine Cleanup</b>: purges all non-circuit residual items &amp; fluids from a
 *       singleblock, multiblock (input/output buses &amp; hatches), or crafting station.</li>
 * </ul>
 */
public final class MachineRecoveryHarvestAction implements IExecutionStep {
    private enum Phase {
        NEXT_TARGET,
        WALK_AND_OPEN,
        CLEAN_OPEN_GUI,
        CLOSING,
        DONE
    }

    private final List<BlockPos3> targets = new ArrayList<>();
    private final boolean harvestOutputsOnlyIfWorking;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private WalkAndOpenAction walkAction;
    private Phase phase = Phase.NEXT_TARGET;
    private boolean orderedTargets;
    private int targetIdx;
    private BlockPos3 currentPos;
    private WorldStation currentStation;
    private int drainAttempts;
    private int fluidDelay;
    private FluidSlotSyncHandler pendingDrainTank;
    private int waitWorkingTicks;
    private int itemsExtracted;
    private String failureReason = "";

    public MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, boolean harvestOutputsOnlyIfWorking) {
        this.harvestOutputsOnlyIfWorking = harvestOutputsOnlyIfWorking;
        expandTargets(machinePositions);
    }

    /** Greedy nearest-neighbor tour ordering starting from {@code origin} (pure, deterministic). */
    public static List<BlockPos3> orderTargetsNearestNeighbor(List<BlockPos3> raw, BlockPos3 origin) {
        if (raw == null || raw.size() <= 1) {
            return raw == null ? new ArrayList<>() : new ArrayList<>(raw);
        }
        List<BlockPos3> remaining = new ArrayList<>();
        for (BlockPos3 p : raw) {
            if (p != null) remaining.add(p);
        }
        List<BlockPos3> ordered = new ArrayList<>(remaining.size());
        BlockPos3 cur = origin != null ? origin : (remaining.isEmpty() ? null : remaining.get(0));
        while (!remaining.isEmpty()) {
            int bestIdx = 0;
            double bestDist = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                BlockPos3 cand = remaining.get(i);
                double d = cur != null ? cand.distSq(cur) : 0.0;
                if (d < bestDist) {
                    bestDist = d;
                    bestIdx = i;
                }
            }
            cur = remaining.remove(bestIdx);
            ordered.add(cur);
        }
        return ordered;
    }

    private void expandTargets(List<BlockPos3> rawPositions) {
        if (rawPositions == null) return;
        for (BlockPos3 p : rawPositions) {
            if (p == null) continue;
            WorldStation st = StationRegistry.get().getStationAt(p);
            if (st != null && st.type == StationType.GT_MULTIBLOCK) {
                for (BlockPos3 ob : st.outputBuses) addUniquePos(ob);
                for (BlockPos3 oh : st.outputHatches) addUniquePos(oh);
                for (BlockPos3 ib : st.inputBuses) addUniquePos(ib);
                for (BlockPos3 ih : st.inputHatches) addUniquePos(ih);
            } else {
                addUniquePos(p);
            }
        }
    }

    private void addUniquePos(BlockPos3 p) {
        if (p != null && !targets.contains(p)) {
            targets.add(p);
        }
    }

    public int getItemsExtracted() {
        return itemsExtracted;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case NEXT_TARGET: {
                if (!orderedTargets) {
                    orderedTargets = true;
                    BlockPos3 feet = com.gtnhrts.baritone.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    List<BlockPos3> sorted = orderTargetsNearestNeighbor(targets, feet);
                    targets.clear();
                    targets.addAll(sorted);
                }
                while (targetIdx < targets.size()) {
                    BlockPos3 cand = targets.get(targetIdx++);
                    TileEntity te = mc.theWorld.getTileEntity(cand.x, cand.y, cand.z);
                    if (te != null) {
                        currentPos = cand;
                        currentStation = StationRegistry.get().getStationAt(currentPos);
                        BlockPos3 nextHint = peekNextValidTarget(mc, targetIdx);
                        String label = currentStation != null ? currentStation.displayName : ("Machine@" + currentPos);
                        walkAction = new WalkAndOpenAction(currentPos, label, nextHint);
                        drainAttempts = 0;
                        waitWorkingTicks = 0;
                        pendingDrainTank = null;
                        fluidDelay = 0;
                        phase = Phase.WALK_AND_OPEN;
                        return Status.RUNNING;
                    }
                }
                phase = Phase.DONE;
                return Status.DONE;
            }

            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    // Skip unreachable target during recovery/cleanup rather than aborting entire recovery
                    GtnhRtsMod.LOG.warn("[MachineCleanup] Skipping unreachable {}: {}", currentPos, walkAction.getFailureReason());
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (st == Status.DONE) {
                    phase = Phase.CLEAN_OPEN_GUI;
                }
                return Status.RUNNING;
            }

            case CLEAN_OPEN_GUI: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (advancePendingDrain(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                TileEntity te = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
                boolean working = isStationWorking(mc, currentPos, currentStation, te);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, currentStation, te);

                // 1. Always collect finished outputs first
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (outSlot.getHasStack() && MachineCleanupHelper.canPlayerReceive(slots, outSlot.getStack())) {
                        clicker.enqueueShiftClick(open, outSlot.slotNumber);
                        itemsExtracted += outSlot.getStack().stackSize;
                        return Status.RUNNING;
                    }
                }

                // 2. If recovery mode and machine is actively finishing a short cycle, wait up to 5s to harvest its result
                if (harvestOutputsOnlyIfWorking && working && waitWorkingTicks < 100) {
                    waitWorkingTicks++;
                    return Status.RUNNING;
                }

                // 3. Extract residual non-circuit input items (and crafting grid items) when machine is idle or in full cleanup mode
                if (!harvestOutputsOnlyIfWorking || !working) {
                    Slot residualIn = MachineCleanupHelper.findAnyNonCircuitItemSlot(slots.machineInputSlots, slots.circuitSlot);
                    if (residualIn != null && MachineCleanupHelper.canPlayerReceive(slots, residualIn.getStack())) {
                        clicker.enqueueShiftClick(open, residualIn.slotNumber);
                        itemsExtracted += residualIn.getStack().stackSize;
                        return Status.RUNNING;
                    }
                    Slot residualGrid = MachineCleanupHelper.findAnyNonCircuitItemSlot(slots.craftGridSlots, slots.circuitSlot);
                    if (residualGrid != null && MachineCleanupHelper.canPlayerReceive(slots, residualGrid.getStack())) {
                        clicker.enqueueShiftClick(open, residualGrid.slotNumber);
                        itemsExtracted += residualGrid.getStack().stackSize;
                        return Status.RUNNING;
                    }
                }

                // 4. Drain any residual fluids into player's empty Universal Fluid Cells
                if (drainAttempts < 4) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0 && fh.canDrainSlot()) {
                            Slot emptyCell = FluidGuiHelper.findPlayerSlotWithEmptyContainer(slots, cur);
                            if (emptyCell != null) {
                                drainAttempts++;
                                clicker.enqueueLeftClick(open, emptyCell.slotNumber);
                                pendingDrainTank = fh;
                                fluidDelay = 1;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                phase = Phase.NEXT_TARGET;
                return Status.RUNNING;
            }

            case DONE:
                return Status.DONE;
        }
        return Status.RUNNING;
    }

    private boolean advancePendingDrain(Minecraft mc, Container open) {
        if (pendingDrainTank != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return true;
            }
            if (fluidDelay > 0) {
                fluidDelay--;
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor != null) {
                FluidGuiHelper.clickFluidSlot(pendingDrainTank, true);
            }
            pendingDrainTank = null;
            fluidDelay = 3;
            return true;
        }
        if (fluidDelay > 0) {
            fluidDelay--;
            return true;
        }
        return false;
    }

    private BlockPos3 peekNextValidTarget(Minecraft mc, int fromIdx) {
        for (int i = fromIdx; i < targets.size(); i++) {
            BlockPos3 cand = targets.get(i);
            if (cand == null) continue;
            if (!mc.theWorld.blockExists(cand.x, cand.y, cand.z)
                    || mc.theWorld.getTileEntity(cand.x, cand.y, cand.z) != null) {
                return cand;
            }
        }
        return null;
    }

    private static boolean isStationWorking(Minecraft mc, BlockPos3 pos, WorldStation station, TileEntity te) {
        if (te == null) return false;
        if (te instanceof net.minecraft.tileentity.TileEntityFurnace) {
            if (((net.minecraft.tileentity.TileEntityFurnace) te).isBurning()) return true;
            if (mc != null && mc.theWorld != null && pos != null
                    && mc.theWorld.getBlock(pos.x, pos.y, pos.z) == net.minecraft.init.Blocks.lit_furnace) {
                return true;
            }
        }
        if ((station != null && station.type == StationType.RAILCRAFT_COKE_OVEN)
                || te.getClass().getName().contains("CokeOven")) {
            if (MachineProcessAction.isRailcraftCokeOvenCooking(te)) {
                return true;
            }
        }
        return GtMachineInspector.isMachineActive(te);
    }

    @Override
    public String getStatusText() {
        return RtsI18n.trf("gtnhrts.action.recovery_cleanup", "Harvesting/cleaning station (%d/%d)...",
                Math.min(targetIdx, targets.size()), Math.max(1, targets.size()));
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (walkAction != null) walkAction.cancel(mc);
        clicker.clear();
        pendingDrainTank = null;
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
