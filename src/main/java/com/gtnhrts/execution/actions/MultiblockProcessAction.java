package com.gtnhrts.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.ActiveMachineRun;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.execution.gui.GtCircuitHelper;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Executes a GregTech 5u Multiblock processing stage (EBF, Large Chemical Reactor, etc.) via legit walking and hatch GUIs,
 * supporting asynchronous parallel execution ({@link Mode#LOAD_ONLY} and {@link Mode#COLLECT_OR_TOPUP}).
 */
public final class MultiblockProcessAction implements IExecutionStep {
    public enum Mode {
        FULL,
        LOAD_ONLY,
        COLLECT_OR_TOPUP
    }

    /**
     * Pure-Java headless-testable multiblock bus/hatch traversal ordering and Multi-Input Hatch stay-open policy.
     */
    public static final class HatchOrderPolicy {
        private HatchOrderPolicy() {}

        public static List<BlockPos3> orderNearestNeighbor(List<BlockPos3> positions, BlockPos3 startFeet) {
            if (positions == null || positions.isEmpty()) return java.util.Collections.emptyList();
            if (positions.size() == 1 || startFeet == null) return new ArrayList<>(positions);
            List<BlockPos3> remaining = new ArrayList<>(positions);
            List<BlockPos3> ordered = new ArrayList<>(remaining.size());
            BlockPos3 cur = startFeet;
            while (!remaining.isEmpty()) {
                int bestIdx = 0;
                double bestCost = travelCost(cur, remaining.get(0));
                for (int i = 1; i < remaining.size(); i++) {
                    double c = travelCost(cur, remaining.get(i));
                    if (c < bestCost) {
                        bestCost = c;
                        bestIdx = i;
                    }
                }
                BlockPos3 chosen = remaining.remove(bestIdx);
                ordered.add(chosen);
                cur = chosen;
            }
            return ordered;
        }

        public static double travelCost(BlockPos3 from, BlockPos3 to) {
            if (from == null || to == null) return Double.MAX_VALUE;
            double dx = to.x - from.x;
            double dy = to.y - from.y;
            double dz = to.z - from.z;
            double extraVertical = Math.abs(dy) > 2.0D ? (Math.abs(dy) - 2.0D) * 1.5D : 0.0D;
            return Math.sqrt(dx * dx + dy * dy + dz * dz) + extraVertical;
        }

        public static boolean shouldStayOpenForNextFluid(BlockPos3 activeHatchPos,
                                                         List<BlockPos3> orderedInputHatches,
                                                         int nextFluidIdx,
                                                         int totalFluids,
                                                         int nextOverflowOffset) {
            if (activeHatchPos == null || orderedInputHatches == null || orderedInputHatches.isEmpty()) {
                return false;
            }
            if (nextFluidIdx < 0 || nextFluidIdx >= totalFluids) {
                return false;
            }
            int idx = Math.floorMod(nextFluidIdx + Math.max(0, nextOverflowOffset), orderedInputHatches.size());
            return activeHatchPos.equals(orderedInputHatches.get(idx));
        }

        public static BlockPos3 resolveNextHint(List<BlockPos3> currentSequence,
                                                int currentIdx,
                                                List<BlockPos3> followUpSequence) {
            if (currentSequence != null && currentIdx + 1 < currentSequence.size()) {
                BlockPos3 next = currentSequence.get(currentIdx + 1);
                BlockPos3 cur = currentIdx >= 0 ? currentSequence.get(currentIdx) : null;
                if (next != null && !next.equals(cur)) {
                    return next;
                }
            }
            if (followUpSequence != null && !followUpSequence.isEmpty()) {
                BlockPos3 next = followUpSequence.get(0);
                BlockPos3 cur = (currentSequence != null && currentIdx >= 0 && currentIdx < currentSequence.size())
                        ? currentSequence.get(currentIdx) : null;
                if (next != null && !next.equals(cur)) {
                    return next;
                }
            }
            return null;
        }
    }

    private enum Phase {
        INIT,
        REPAIR_MAINTENANCE_WALK,
        REPAIR_MAINTENANCE_CLICK,
        ENABLE_WORK_WALK,
        ENABLE_WORK_CLICK,
        WALK_AND_OPEN_SUB,
        IN_INPUT_BUS,
        IN_INPUT_HATCH,
        WAIT_PROCESSING,
        IN_OUTPUT_BUS,
        IN_OUTPUT_HATCH,
        IN_RETRIEVE_CATALYSTS,
        IN_RECLAIM_INPUT_HATCHES,
        CLOSE_SUB,
        DONE_OR_FAIL
    }

    private final ActiveMachineRun run;
    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final Mode mode;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.INIT;
    private Phase afterWalkPhase;
    private Phase afterClosePhase;
    private WalkAndOpenAction activeWalk;
    private BlockPos3 activeHatchPos;
    private BlockPos3 loadedCatalystBusPos;

    private List<BlockPos3> activeInputBuses;
    private List<BlockPos3> activeInputHatches;
    private List<BlockPos3> activeOutputBuses;
    private List<BlockPos3> activeOutputHatches;

    private final List<Map.Entry<ItemKey, Integer>> fluidLoadQueue = new ArrayList<>();
    private final List<BlockPos3> reclaimHatchQueue = new ArrayList<>();
    private final java.util.Set<String> creditedInitialHatchFluids = new java.util.HashSet<>();
    private int reclaimHatchIdx;
    private int inputBusIdx;
    private int outputBusIdx;
    private int fluidLoadIdx;
    private int fluidHatchOverflowOffset;
    private int outputHatchIdx;

    private boolean loggedInputBus;
    private int circuitAttempts;
    private int circuitSettle;
    private int circuitReopenRetries;
    private int busSyncWait;
    private int collectSettleTicks;
    private int initialTargetCount = -1;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    private int totalWaitTicks;
    private int pollCooldown;
    private int ticksSinceProgress;

    private FluidSlotSyncHandler pendingFluidTank;
    private boolean pendingFluidBatch;
    private int pendingFluidBurstClicks = 1;
    private int fluidStepDelay;
    private int fluidCursorWait;
    private Map.Entry<ItemKey, Integer> pendingFluidInputEntry;
    private String pendingFluidInputName;
    private int pendingFluidInvBefore;
    private FluidSlotSyncHandler pendingDrainTank;
    private String pendingDrainFluidName;
    private int pendingDrainBeforeMb;
    private int drainZeroAttempts;
    private boolean sawOutputFluidWaitingForCells;
    private int outputShiftAttempts;
    private boolean loggedOutputBus;
    private boolean byproductUnblockPass;
    private int fullByproductHatchIdx = -1;
    private int fullByproductHatchMb;
    private boolean hatchFullThisPass;
    private int hatchCleanAttempts;
    private int maintAttempts;
    private int maintWaitTicks;
    private boolean maintPathStarted;
    private String failureReason = "";

    public MultiblockProcessAction(ProductionPlan.PlannedStage stage) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL);
    }

    public MultiblockProcessAction(ActiveMachineRun run, Mode mode) {
        this.run = run;
        this.stage = run.stage;
        this.station = run.assignedStation;
        this.mode = mode;
        this.activeInputBuses = station.inputBuses;
        this.activeInputHatches = station.inputHatches;
        this.activeOutputBuses = station.outputBuses;
        this.activeOutputHatches = station.outputHatches;
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) {
                fluidLoadQueue.add(e);
            }
        }
    }

    public WorldStation getStation() {
        return station;
    }

    public ActiveMachineRun getRun() {
        return run;
    }

    public Mode getMode() {
        return mode;
    }

    public BlockPos3 getCurrentHighlightPos() {
        return activeHatchPos != null ? activeHatchPos : station.pos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                initialTargetCount = countTargetInPlayerInv(mc);
                visitCollected = 0;
                GtnhRtsMod.LOG.info("[Multiblock] {} {} for {} (remItems={}, remFluids={})",
                        mode, station.displayName, stage, countPositive(run.remainingItemsToLoad), fluidLoadQueue.size());

                if (mode == Mode.COLLECT_OR_TOPUP) {
                    // Top up remaining inputs first if any are still pending and we carry them; otherwise go straight to outputs!
                    if (hasCarryableRemainingItems() && !station.inputBuses.isEmpty()) {
                        refreshOrderedInputPaths(mc);
                        inputBusIdx = 0;
                        startWalkTo(activeInputBuses.get(0), station.displayName + " Input Bus #1",
                                Phase.IN_INPUT_BUS, nextInputBusHint(0));
                    } else if (hasCarryableRemainingFluids() && !station.inputHatches.isEmpty()) {
                        activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(station.inputHatches, playerFeet(mc));
                        fluidLoadIdx = 0;
                        fluidHatchOverflowOffset = 0;
                        startNextFluidHatchLoad(mc);
                    } else {
                        beginOutputCollection(mc);
                    }
                    return Status.RUNNING;
                }

                // Bug #96a: Before loading a multiblock, auto-repair its Maintenance Hatch using Duct Tape or Toolbox
                // whenever maintenance problems exist! (MTEHatchMaintenance.onRightclick applies Duct Tape in 1 click!)
                BlockPos3 maintPos = station.getMaintenanceHatchPos();
                if (maintPos != null
                        && GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, station.pos, maintPos)
                        && findDuctTapeOrToolboxSlot(mc) >= 0) {
                    GtnhRtsMod.LOG.info("[Multiblock] {} needs maintenance -> walking to Maintenance Hatch @{} to apply Duct Tape/Toolbox!",
                            station.displayName, maintPos);
                    activeHatchPos = maintPos;
                    maintAttempts = 0;
                    maintWaitTicks = 0;
                    maintPathStarted = false;
                    phase = Phase.REPAIR_MAINTENANCE_WALK;
                    return Status.RUNNING;
                }

                // LOAD_ONLY or FULL
                return startEnableOrLoading(mc);
            }

            case REPAIR_MAINTENANCE_WALK: {
                BlockPos3 maintPos = activeHatchPos;
                if (maintPos == null || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, station.pos, maintPos)) {
                    com.gtnhrts.baritone.BaritoneEngine.get().cancel();
                    return startEnableOrLoading(mc);
                }
                if (isWithinMaintenanceReach(mc, maintPos)) {
                    com.gtnhrts.baritone.BaritoneEngine.get().cancel();
                    phase = Phase.REPAIR_MAINTENANCE_CLICK;
                    maintWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (!maintPathStarted) {
                    maintPathStarted = true;
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    com.gtnhrts.baritone.BaritoneEngine.get().setGoalAndPath(
                            com.gtnhrts.baritone.api.Goals.near(maintPos.x, maintPos.y, maintPos.z, 2));
                    return Status.RUNNING;
                }
                com.gtnhrts.baritone.BaritoneEngine.State st = com.gtnhrts.baritone.BaritoneEngine.get().getState();
                if (st == com.gtnhrts.baritone.BaritoneEngine.State.ARRIVED
                        || st == com.gtnhrts.baritone.BaritoneEngine.State.IDLE
                        || st == com.gtnhrts.baritone.BaritoneEngine.State.FAILED) {
                    if (isWithinMaintenanceReach(mc, maintPos)) {
                        phase = Phase.REPAIR_MAINTENANCE_CLICK;
                        maintWaitTicks = 0;
                        return Status.RUNNING;
                    }
                    GtnhRtsMod.LOG.warn("[Multiblock] Could not reach Maintenance Hatch @{}; continuing to load", maintPos);
                    return startEnableOrLoading(mc);
                }
                return Status.RUNNING;
            }

            case REPAIR_MAINTENANCE_CLICK: {
                BlockPos3 maintPos = activeHatchPos;
                if (maintPos == null || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, station.pos, maintPos)) {
                    GtnhRtsMod.LOG.info("[Multiblock] Maintenance Hatch @{} verified repaired!", maintPos);
                    return startEnableOrLoading(mc);
                }
                if (maintWaitTicks > 0) {
                    maintWaitTicks--;
                    return Status.RUNNING;
                }
                if (maintAttempts >= 3) {
                    GtnhRtsMod.LOG.warn("[Multiblock] Maintenance Hatch @{} still reports issue after 3 clicks; continuing", maintPos);
                    return startEnableOrLoading(mc);
                }
                int slot = findDuctTapeOrToolboxSlot(mc);
                if (slot < 0) {
                    return startEnableOrLoading(mc);
                }
                if (slot >= 9) {
                    int hb = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) { hb = i; break; }
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hb);
                    maintWaitTicks = 3;
                    return Status.RUNNING;
                }
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                net.minecraftforge.common.util.ForgeDirection front = net.minecraftforge.common.util.ForgeDirection.NORTH;
                TileEntity mteTile = mc.theWorld.getTileEntity(maintPos.x, maintPos.y, maintPos.z);
                if (mteTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    net.minecraftforge.common.util.ForgeDirection f =
                            ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) mteTile).getFrontFacing();
                    if (f != null && f != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) front = f;
                }
                net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                        maintPos.x + 0.5 + front.offsetX * 0.5,
                        maintPos.y + 0.5 + front.offsetY * 0.5,
                        maintPos.z + 0.5 + front.offsetZ * 0.5);
                net.minecraft.util.Vec3 eye = com.gtnhrts.baritone.control.InputOverrideHandler.getEyePosition(mc.thePlayer);
                com.gtnhrts.baritone.api.Rotation rot = com.gtnhrts.baritone.api.Rotation.lookAt(
                        eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
                mc.thePlayer.rotationYaw = rot.yaw;
                mc.thePlayer.rotationPitch = rot.pitch;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, mc.thePlayer.onGround));
                }
                ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        mc.thePlayer, mc.theWorld, held,
                        maintPos.x, maintPos.y, maintPos.z, front.ordinal(), hitVec);
                if (ok) mc.thePlayer.swingItem();
                maintAttempts++;
                maintWaitTicks = 5;
                GtnhRtsMod.LOG.info("[Multiblock] Applied {} to Maintenance Hatch @{} face={} (attempt {}, ok={})",
                        held != null ? held.getDisplayName() : "?", maintPos, front, maintAttempts, ok);
                return Status.RUNNING;
            }

            case ENABLE_WORK_WALK: {
                if (!GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos)) {
                    com.gtnhrts.baritone.BaritoneEngine.get().cancel();
                    return startLoadingAfterMaintenance(mc);
                }
                if (isWithinMaintenanceReach(mc, station.pos)) {
                    com.gtnhrts.baritone.BaritoneEngine.get().cancel();
                    phase = Phase.ENABLE_WORK_CLICK;
                    maintWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (!maintPathStarted) {
                    maintPathStarted = true;
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    com.gtnhrts.baritone.BaritoneEngine.get().setGoalAndPath(
                            com.gtnhrts.baritone.api.Goals.near(station.pos.x, station.pos.y, station.pos.z, 2));
                    return Status.RUNNING;
                }
                com.gtnhrts.baritone.BaritoneEngine.State st = com.gtnhrts.baritone.BaritoneEngine.get().getState();
                if (st == com.gtnhrts.baritone.BaritoneEngine.State.ARRIVED
                        || st == com.gtnhrts.baritone.BaritoneEngine.State.IDLE
                        || st == com.gtnhrts.baritone.BaritoneEngine.State.FAILED) {
                    if (isWithinMaintenanceReach(mc, station.pos)) {
                        phase = Phase.ENABLE_WORK_CLICK;
                        maintWaitTicks = 0;
                        return Status.RUNNING;
                    }
                    return startLoadingAfterMaintenance(mc);
                }
                return Status.RUNNING;
            }

            case ENABLE_WORK_CLICK: {
                if (!GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos)) {
                    GtnhRtsMod.LOG.info("[Multiblock] {} controller @{} verified work-enabled (allowed=true)!",
                            station.displayName, station.pos);
                    return startLoadingAfterMaintenance(mc);
                }
                if (maintWaitTicks > 0) {
                    maintWaitTicks--;
                    return Status.RUNNING;
                }
                if (maintAttempts >= 3) {
                    return startLoadingAfterMaintenance(mc);
                }
                int slot = findSoftMalletSlot(mc);
                if (slot < 0) {
                    return startLoadingAfterMaintenance(mc);
                }
                if (slot >= 9) {
                    int hb = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) { hb = i; break; }
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hb);
                    maintWaitTicks = 3;
                    return Status.RUNNING;
                }
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                net.minecraftforge.common.util.ForgeDirection front = net.minecraftforge.common.util.ForgeDirection.SOUTH;
                TileEntity ctrlTile = mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z);
                if (ctrlTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    net.minecraftforge.common.util.ForgeDirection f =
                            ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) ctrlTile).getFrontFacing();
                    if (f != null && f != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) front = f;
                }
                net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                        station.pos.x + 0.5 + front.offsetX * 0.5,
                        station.pos.y + 0.5 + front.offsetY * 0.5,
                        station.pos.z + 0.5 + front.offsetZ * 0.5);
                net.minecraft.util.Vec3 eye = com.gtnhrts.baritone.control.InputOverrideHandler.getEyePosition(mc.thePlayer);
                com.gtnhrts.baritone.api.Rotation rot = com.gtnhrts.baritone.api.Rotation.lookAt(
                        eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
                mc.thePlayer.rotationYaw = rot.yaw;
                mc.thePlayer.rotationPitch = rot.pitch;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, mc.thePlayer.onGround));
                }
                ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        mc.thePlayer, mc.theWorld, held,
                        station.pos.x, station.pos.y, station.pos.z, front.ordinal(), hitVec);
                if (ok) mc.thePlayer.swingItem();
                maintAttempts++;
                maintWaitTicks = 5;
                GtnhRtsMod.LOG.info("[Multiblock] Soft-mallet enabling {} controller @{} face={} (attempt {}, ok={})",
                        station.displayName, station.pos, front, maintAttempts, ok);
                return Status.RUNNING;
            }

            case WALK_AND_OPEN_SUB: {
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    loggedInputBus = false;
                    loggedOutputBus = false;
                    circuitAttempts = 0;
                    circuitSettle = 0;
                    busSyncWait = 0;
                    collectSettleTicks = 0;
                    hatchCleanAttempts = 0;
                    drainZeroAttempts = 0;
                    outputShiftAttempts = 0;
                    phase = afterWalkPhase;
                }
                return Status.RUNNING;
            }

            case IN_INPUT_BUS: {
                if (!com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (inputBusIdx < activeInputBuses.size()) {
                        startWalkTo(activeInputBuses.get(inputBusIdx),
                                station.displayName + " Input Bus #" + (inputBusIdx + 1),
                                Phase.IN_INPUT_BUS, nextInputBusHint(inputBusIdx));
                    } else if (fluidLoadIdx < fluidLoadQueue.size()) {
                        startNextFluidHatchLoad(mc);
                    } else if (mode == Mode.LOAD_ONLY) {
                        run.loadedOnce = true;
                        phase = Phase.DONE_OR_FAIL;
                    } else {
                        phase = Phase.WAIT_PROCESSING;
                        pollCooldown = 15;
                    }
                    return Status.RUNNING;
                }
                Container open = mc.thePlayer.openContainer;
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (!loggedInputBus) {
                    loggedInputBus = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Opened Input Bus@{} container={} inputs={} playerSlots={} hasGhost={} curCircuit={} reqCircuit={}",
                            activeHatchPos, open.getClass().getSimpleName(),
                            slots.machineInputSlots.size(), slots.playerSlots.size(),
                            GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot),
                            GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot), stage.recipe.requiredCircuit);
                }

                // 1. Configure Ghost Circuit on Input Bus and wait for server-synced confirmation!
                if (GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int req = stage.recipe.requiredCircuit <= 0 ? -1 : stage.recipe.requiredCircuit;
                    int cur = GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot);
                    if (cur != req) {
                        if (circuitSettle > 0) {
                            circuitSettle--;
                            return Status.RUNNING;
                        }
                        if (circuitAttempts < 5) {
                            circuitAttempts++;
                            if (GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, req)) {
                                circuitSettle = 8;
                                return Status.RUNNING;
                            }
                        }
                        if (circuitReopenRetries < 2) {
                            circuitReopenRetries++;
                            circuitAttempts = 0;
                            circuitSettle = 0;
                            GtnhRtsMod.LOG.warn("[Multiblock] Circuit #{} not confirmed on Input Bus@{} (reopen retry {}/2) — closing & reopening",
                                    req, activeHatchPos, circuitReopenRetries);
                            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                            startWalkTo(activeHatchPos, station.displayName + " Input Bus",
                                    Phase.IN_INPUT_BUS, nextInputBusHint(inputBusIdx));
                            return Status.RUNNING;
                        }
                    } else if (circuitAttempts > 0) {
                        GtnhRtsMod.LOG.info("[Multiblock] Server confirmed ghost circuit #{} on Input Bus@{}",
                                cur, activeHatchPos);
                    }
                }

                // 1b. Clear any leftover conflicting items sitting in this Input Bus before loading our new craft!
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                    Slot residualBus = com.gtnhrts.execution.MachineCleanupHelper.findConflictingInputSlot(
                            slots.machineInputSlots, stage.consumedInputs, stage.requiredTools, slots.circuitSlot);
                    if (residualBus != null && com.gtnhrts.execution.MachineCleanupHelper.canPlayerReceive(slots, residualBus.getStack())) {
                        GtnhRtsMod.LOG.info("[Multiblock] Clearing leftover item {}x {} from Input Bus@{} before next craft",
                                residualBus.getStack().stackSize, residualBus.getStack().getDisplayName(), activeHatchPos);
                        clicker.enqueueShiftClick(open, residualBus.slotNumber);
                        return Status.RUNNING;
                    }
                }

                // 2. Insert catalysts
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    Slot src = findMatchingPlayerSlot(slots, cat);
                    Slot dst = findFreeSlot(slots.machineInputSlots, cat);
                    if (src != null && dst != null) {
                        clicker.enqueueMoveExact(open, src, dst, 1);
                        run.catalystsToLoad.remove(cat);
                        if (!run.catalystsLoaded.contains(cat)) run.catalystsLoaded.add(cat);
                        loadedCatalystBusPos = activeHatchPos;
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }

                // 3. Insert solid inputs
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    int need = entry.getValue();
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    Slot src = findMatchingPlayerSlot(slots, key);
                    if (src == null || src.getStack() == null) {
                        int mainInvCount = countInPlayerMainInv(mc, key);
                        if (mainInvCount > 0 && busSyncWait < 20) {
                            busSyncWait++;
                            return Status.RUNNING;
                        }
                        if (mode == Mode.COLLECT_OR_TOPUP) {
                            break;
                        }
                        failureReason = "Missing input in inventory for multiblock: " + need + "x " + key.displayName
                                + " (mainInv=" + mainInvCount + ", playerSlots=" + slots.playerSlots.size() + ")";
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    Slot dst = findFreeInputBusSlot(slots.machineInputSlots, key, countOtherUnloadedBusTypes(slots.machineInputSlots, key));
                    if (dst == null) {
                        continue; // Input Bus full for this item; still try loading other distinct inputs!
                    }
                    int space = dst.getHasStack()
                            ? (dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                            : src.getStack().getMaxStackSize();
                    int move = Math.min(need, Math.min(src.getStack().stackSize, Math.max(1, space)));
                    GtnhRtsMod.LOG.info("[Multiblock] Loading {}x {} into Input Bus@{} (slot {} -> {})",
                            move, key.displayName, activeHatchPos, src.slotNumber, dst.slotNumber);
                    clicker.enqueueMoveExact(open, src, dst, move);
                    entry.setValue(need - move);
                    loadedAnythingThisVisit = true;
                    return Status.RUNNING;
                }

                // If this Input Bus filled up and the multiblock has additional Input Buses, try the next bus!
                if ((countPositive(run.remainingItemsToLoad) > 0 || !run.catalystsToLoad.isEmpty())
                        && inputBusIdx + 1 < activeInputBuses.size()) {
                    inputBusIdx++;
                    closeAndThen(Phase.IN_INPUT_BUS);
                    return Status.RUNNING;
                }

                if (fluidLoadIdx < fluidLoadQueue.size()) {
                    closeAndThen(Phase.IN_INPUT_HATCH);
                } else if (mode == Mode.LOAD_ONLY) {
                    run.loadedOnce = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    closeAndThen(Phase.DONE_OR_FAIL);
                } else if (mode == Mode.COLLECT_OR_TOPUP) {
                    closeAndThen(Phase.WAIT_PROCESSING);
                } else {
                    closeAndThen(Phase.WAIT_PROCESSING);
                }
                return Status.RUNNING;
            }

            case IN_INPUT_HATCH: {
                if (!com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (fluidLoadIdx < fluidLoadQueue.size()) {
                        startNextFluidHatchLoad(mc);
                    } else if (mode == Mode.LOAD_ONLY) {
                        run.loadedOnce = true;
                        GtnhRtsMod.LOG.info("[Multiblock] Loaded {} fluids -> leaving to run asynchronously ({})",
                                station.displayName, stage);
                        phase = Phase.DONE_OR_FAIL;
                    } else if (mode == Mode.COLLECT_OR_TOPUP) {
                        beginOutputCollection(mc);
                    } else {
                        phase = Phase.WAIT_PROCESSING;
                        pollCooldown = 15;
                    }
                    return Status.RUNNING;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                Map.Entry<ItemKey, Integer> req = fluidLoadQueue.get(fluidLoadIdx);
                ItemKey fluidKey = req.getKey();
                int needMb = req.getValue();

                // Drain any conflicting residual fluid ONLY when this hatch has NO matching/empty tank left
                // (preserves coexisting fluids inside Quadruple / Nonuple MTEHatchMultiInput hatches!)
                // and NEVER drain a fluid that another entry in fluidLoadQueue needs!
                if (hatchCleanAttempts < 4 && drainZeroAttempts < 3
                        && FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName()) == null) {
                    boolean blockedByQueuedFluid = false;
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0
                                && !cur.getFluid().getName().equalsIgnoreCase(fluidKey.getFluidName())) {
                            if (isFluidNeededByQueue(cur.getFluid().getName())) {
                                blockedByQueuedFluid = true;
                                continue;
                            }
                            Slot emptyCell = FluidGuiHelper.findPlayerSlotWithEmptyContainer(slots, cur);
                            if (emptyCell != null) {
                                hatchCleanAttempts++;
                                beginFluidDrainClick(open, emptyCell, fh, cur, drainZeroAttempts == 0);
                                return Status.RUNNING;
                            }
                        }
                    }
                    if (blockedByQueuedFluid) {
                        hatchFullThisPass = true;
                    }
                }

                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    if (tank == null) {
                        if (fluidHatchOverflowOffset + 1 < activeInputHatches.size()) {
                            hatchFullThisPass = true;
                        } else {
                            failureReason = "Input Hatch @" + activeHatchPos + " cannot accept " + fluidKey.displayName;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                    } else {
                        // Only credit pre-existing hatch fluid ONCE before we start pouring our own cells into this hatch!
                        String creditKey = activeHatchPos + ":" + fluidKey.getFluidName().toLowerCase();
                        if (!run.loadedOnce && creditedInitialHatchFluids.add(creditKey)) {
                            int alreadyInTank = FluidGuiHelper.getFluidAmountInTank(tank, fluidKey.getFluidName());
                            if (alreadyInTank >= needMb) {
                                GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} already holds {}L {} (satisfies {}L)",
                                        activeHatchPos, alreadyInTank, fluidKey.displayName, needMb);
                                req.setValue(0);
                                needMb = 0;
                            } else if (alreadyInTank > 0) {
                                needMb -= alreadyInTank;
                                req.setValue(needMb);
                            }
                        }
                    }
                }
                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    Slot cellSlot = FluidGuiHelper.findPlayerSlotWithFluid(slots, fluidKey.getFluidName(), needMb);
                    if (cellSlot == null || cellSlot.getStack() == null) {
                        if (mode != Mode.COLLECT_OR_TOPUP) {
                            failureReason = "Missing fluid for multiblock: " + needMb + "L " + fluidKey.displayName;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                    } else {
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        int cellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        int stackCount = cellSlot.getStack().stackSize;
                        boolean batchAll = stackCount == 1 || (needMb >= cellMb * stackCount);
                        int burstClicks = batchAll ? 1 : Math.min(16, Math.min(stackCount, Math.max(1, (needMb + cellMb - 1) / cellMb)));
                        int estMb = batchAll ? cellMb * stackCount : cellMb * burstClicks;
                        GtnhRtsMod.LOG.info("[Multiblock] Pouring up to {}L {} into Input Hatch@{} (need {}L, batch={}, burst={})",
                                estMb, fluidKey.displayName, activeHatchPos, needMb, batchAll, burstClicks);
                        pendingFluidInputEntry = req;
                        pendingFluidInputName = fluidKey.getFluidName();
                        pendingFluidInvBefore = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                        beginFluidSlotClick(open, cellSlot, tank, batchAll, burstClicks);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }
                boolean overflowedToNextHatch = hatchFullThisPass && req.getValue() > 0
                        && fluidHatchOverflowOffset + 1 < activeInputHatches.size();
                hatchFullThisPass = false;
                if (overflowedToNextHatch) {
                    fluidHatchOverflowOffset++;
                    GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} full for {} (remaining {}L) -> overflowing to hatch offset {}",
                            activeHatchPos, fluidKey.displayName, req.getValue(), fluidHatchOverflowOffset);
                    closeAndThen(Phase.IN_INPUT_HATCH);
                    return Status.RUNNING;
                }

                fluidLoadIdx++;
                fluidHatchOverflowOffset = 0;
                if (fluidLoadIdx < fluidLoadQueue.size()) {
                    // Quadruple / Nonuple Multi-Input Hatch optimization: if the next fluid targets the EXACT SAME
                    // currently-open hatch, stay right in IN_INPUT_HATCH and pour immediately without closing/reopening!
                    if (HatchOrderPolicy.shouldStayOpenForNextFluid(
                            activeHatchPos, activeInputHatches, fluidLoadIdx, fluidLoadQueue.size(), fluidHatchOverflowOffset)) {
                        hatchCleanAttempts = 0;
                        drainZeroAttempts = 0;
                        GtnhRtsMod.LOG.info("[Multiblock] Staying open on Multi-Input Hatch@{} for fluid #{}/{}",
                                activeHatchPos, fluidLoadIdx + 1, fluidLoadQueue.size());
                        return Status.RUNNING;
                    }
                    closeAndThen(Phase.IN_INPUT_HATCH);
                } else if (mode == Mode.LOAD_ONLY) {
                    run.loadedOnce = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    closeAndThen(Phase.DONE_OR_FAIL);
                } else if (mode == Mode.COLLECT_OR_TOPUP) {
                    closeAndThen(Phase.WAIT_PROCESSING);
                } else {
                    closeAndThen(Phase.WAIT_PROCESSING);
                }
                return Status.RUNNING;
            }

            case WAIT_PROCESSING: {
                updateCollectedDelta(mc);
                if (run.isComplete()) {
                    GtnhRtsMod.LOG.info("[Multiblock] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    if (!run.catalystsLoaded.isEmpty() && !station.inputBuses.isEmpty()) {
                        BlockPos3 catBus = loadedCatalystBusPos != null ? loadedCatalystBusPos : activeInputBuses.get(0);
                        BlockPos3 reclaimHint = populateReclaimHatchQueue(mc) ? reclaimHatchQueue.get(0) : null;
                        startWalkTo(catBus, station.displayName + " Input Bus", Phase.IN_RETRIEVE_CATALYSTS, reclaimHint);
                        return Status.RUNNING;
                    }
                    if (beginResidualInputHatchReclaim(mc)) {
                        return Status.RUNNING;
                    }
                    return Status.DONE;
                }

                TileEntity controllerTe = mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z);
                boolean active = GtMachineInspector.isMachineActive(controllerTe);
                if (active) {
                    run.sawActive = true;
                    run.emptyCollectVisits = 0;
                    ticksSinceProgress = 0;
                } else {
                    ticksSinceProgress++;
                }

                // In COLLECT_OR_TOPUP mode, we just finished sweeping outputs (or topping up inputs) -> return immediately so player stays parallel!
                if (mode == Mode.COLLECT_OR_TOPUP) {
                    if (visitCollected > 0 || loadedAnythingThisVisit || active || sawOutputFluidWaitingForCells) {
                        run.emptyCollectVisits = 0;
                        return Status.DONE;
                    }
                    run.emptyCollectVisits++;
                    // Bug #107: Chanced-output multiblock stage finished all loaded batches without hitting target -> clean retry/replan
                    if (stage.recipe.outputChance < 10000
                            && run.sawActive
                            && !run.hasRemainingInputsToLoad()
                            && run.emptyCollectVisits >= 2) {
                        run.chancedShortfall = true;
                        GtnhRtsMod.LOG.info("[Multiblock] Chanced stage {} finished batches with {}/{} ({}%) -> requesting auto-retry/replan",
                                station.displayName, run.collectedOutput, stage.expectedOutputCount, stage.recipe.outputChance / 100.0);
                        return Status.DONE;
                    }
                    if (run.emptyCollectVisits >= 5) {
                        failureReason = station.displayName + " stalled (" + run.collectedOutput + "/"
                                + stage.expectedOutputCount + ", check energy/maintenance/coils/hatches)";
                        return Status.FAILED;
                    }
                    return Status.DONE;
                }

                // Legacy Mode.FULL wait loop
                totalWaitTicks++;
                if (pollCooldown > 0) {
                    pollCooldown--;
                    if (run.sawActive && !active) {
                        pollCooldown = 0;
                    }
                }
                if (pollCooldown <= 0) {
                    for (int i = 0; i < fluidLoadQueue.size(); i++) {
                        if (fluidLoadQueue.get(i).getValue() > 0) {
                            fluidLoadIdx = i;
                            fluidHatchOverflowOffset = 0;
                            hatchFullThisPass = false;
                            startNextFluidHatchLoad(mc);
                            return Status.RUNNING;
                        }
                    }
                    beginOutputCollection(mc);
                    return Status.RUNNING;
                }

                int dynamicWaitLimit = Math.max(RtsConfig.machineWaitTimeoutTicks * 2,
                        stage.recipe.durationTicks * Math.max(1, stage.batches) + 2400);
                if (totalWaitTicks > dynamicWaitLimit) {
                    failureReason = "Timed out waiting for multiblock " + station.displayName + " ("
                            + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
                    return Status.FAILED;
                }
                if (ticksSinceProgress > RtsConfig.machineStallTimeoutTicks * 2) {
                    failureReason = station.displayName + " stalled (check energy/maintenance/coils/hatches)";
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case IN_OUTPUT_BUS: {
                if (!com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (outputBusIdx < activeOutputBuses.size()) {
                        BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                                activeOutputBuses, outputBusIdx,
                                stage.recipe.producesFluid() ? activeOutputHatches : java.util.Collections.emptyList());
                        startWalkTo(activeOutputBuses.get(outputBusIdx),
                                station.displayName + " Output Bus #" + (outputBusIdx + 1), Phase.IN_OUTPUT_BUS, hint);
                        return Status.RUNNING;
                    }
                    phase = Phase.WAIT_PROCESSING;
                    pollCooldown = 40;
                    return Status.RUNNING;
                }
                Container open = mc.thePlayer.openContainer;
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (!loggedOutputBus) {
                    loggedOutputBus = true;
                    int nonEmptyOut = 0;
                    for (Slot os : slots.machineOutputSlots) if (os.getHasStack()) nonEmptyOut++;
                    GtnhRtsMod.LOG.info("[Multiblock] Opened Output Bus@{} outputs={} (nonEmpty={}) playerSlots={}",
                            activeHatchPos, slots.machineOutputSlots.size(), nonEmptyOut, slots.playerSlots.size());
                }
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (outSlot.getHasStack()) {
                        ItemStack outSt = outSlot.getStack();
                        Slot dst = findFreeSlot(slots.playerSlots, ItemKeyAdapter.fromStack(outSt));
                        if (dst == null) {
                            GtnhRtsMod.LOG.info("[Multiblock] Player inventory full while collecting {}x {} from Output Bus@{} -> closing to offload",
                                     outSt.stackSize, outSt.getDisplayName(), activeHatchPos);
                            closeAndThen(Phase.WAIT_PROCESSING);
                            return Status.RUNNING;
                        }
                        if (outputShiftAttempts < 2) {
                            outputShiftAttempts++;
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                        } else {
                            clicker.enqueueMoveExact(open, outSlot, dst, outSt.stackSize);
                            outputShiftAttempts = 0;
                        }
                        collectSettleTicks = 2;
                        ticksSinceProgress = 0;
                        return Status.RUNNING;
                    }
                }
                outputShiftAttempts = 0;
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                if (!run.isComplete() && outputBusIdx + 1 < activeOutputBuses.size()) {
                    outputBusIdx++;
                    closeAndThen(Phase.IN_OUTPUT_BUS);
                    return Status.RUNNING;
                }
                boolean alsoFluid = stage.recipe.producesFluid() && !activeOutputHatches.isEmpty();
                pollCooldown = 50;
                closeAndThen(alsoFluid ? Phase.IN_OUTPUT_HATCH : Phase.WAIT_PROCESSING);
                return Status.RUNNING;
            }

            case IN_OUTPUT_HATCH: {
                if (!com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (outputHatchIdx < activeOutputHatches.size()) {
                        BlockPos3 hint = byproductUnblockPass ? null
                                : HatchOrderPolicy.resolveNextHint(
                                        activeOutputHatches, outputHatchIdx, java.util.Collections.emptyList());
                        startWalkTo(activeOutputHatches.get(outputHatchIdx),
                                station.displayName + " Output Hatch #" + (outputHatchIdx + 1), Phase.IN_OUTPUT_HATCH, hint);
                    } else {
                        pollCooldown = 50;
                        phase = Phase.WAIT_PROCESSING;
                    }
                    return Status.RUNNING;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                FluidSlotSyncHandler tank = FluidGuiHelper.findOutputTankWith(open, null);
                String targetFluidName = stage.recipe.primaryOutput.isFluid() ? stage.recipe.primaryOutput.getFluidName() : null;
                if (!run.isComplete() && drainZeroAttempts < 3 && tank != null && tank.getValue() != null && tank.getValue().amount > 0) {
                    FluidStack curOut = tank.getValue();
                    boolean isTargetFluid = targetFluidName == null
                            || (curOut.getFluid() != null && curOut.getFluid().getName().equalsIgnoreCase(targetFluidName));
                    if (!isTargetFluid && !byproductUnblockPass) {
                        // Never burn empty cells draining non-target byproduct fluids before checking all hatches for targetFluid!
                        // Track the fullest byproduct hatch so we can unblock backpressured Distillation Towers if idle.
                        if (curOut.amount >= 8000 && curOut.amount > fullByproductHatchMb) {
                            fullByproductHatchIdx = outputHatchIdx;
                            fullByproductHatchMb = curOut.amount;
                        }
                        GtnhRtsMod.LOG.info("[Multiblock] Output Hatch@{} holds byproduct {}L {} (skipping on target-fluid pass for {})",
                                activeHatchPos, curOut.amount, curOut.getFluid().getName(), targetFluidName);
                    } else {
                        Slot emptyCell = FluidGuiHelper.findPlayerSlotWithEmptyContainer(slots, curOut);
                        if (emptyCell != null) {
                            int emptyStackSize = emptyCell.getStack().stackSize;
                            int cellCap = Math.max(1, ItemKeyAdapter.getContainerCapacity(emptyCell.getStack()));
                            int remNeedMb;
                            if (byproductUnblockPass) {
                                // Drain up to 4 buckets of full byproduct fluid to relieve Distillation Tower backpressure
                                remNeedMb = Math.min(curOut.amount, Math.max(cellCap, 4000));
                                loadedAnythingThisVisit = true;
                            } else {
                                remNeedMb = stage.recipe.primaryOutput.isFluid()
                                        ? Math.max(0, stage.expectedOutputCount - run.collectedOutput)
                                        : curOut.amount;
                            }
                            boolean batchAll = (drainZeroAttempts == 0)
                                    && !byproductUnblockPass
                                    && emptyStackSize > 1
                                    && Math.min(curOut.amount, (long) emptyStackSize * cellCap) <= (long) remNeedMb + cellCap;
                            int burstClicks = batchAll ? 1
                                    : Math.min(16, Math.min(emptyStackSize, Math.max(1, (Math.min(curOut.amount, remNeedMb) + cellCap - 1) / cellCap)));
                            GtnhRtsMod.LOG.info("[Multiblock] {} {}L {} from Output Hatch@{} (need={}L, batch={}, burst={})",
                                    byproductUnblockPass ? "Unblocking byproduct" : "Draining",
                                    curOut.amount, curOut.getFluid().getName(), activeHatchPos, remNeedMb, batchAll, burstClicks);
                            beginFluidDrainClick(open, emptyCell, tank, curOut, batchAll, burstClicks);
                            collectSettleTicks = 2;
                            ticksSinceProgress = 0;
                            return Status.RUNNING;
                        } else if (isTargetFluid) {
                            sawOutputFluidWaitingForCells = true;
                            GtnhRtsMod.LOG.info("[Multiblock] Output Hatch@{} holds {}L {} (waiting for empty Universal Fluid Cells)",
                                    activeHatchPos, curOut.amount, curOut.getFluid().getName());
                        }
                    }
                }
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                if (byproductUnblockPass) {
                    // Unblock pass only visits the single backpressured hatch once, then returns to WAIT_PROCESSING
                    pollCooldown = 50;
                    closeAndThen(Phase.WAIT_PROCESSING);
                    return Status.RUNNING;
                }
                outputHatchIdx++;
                if (outputHatchIdx >= activeOutputHatches.size()
                        && visitCollected == 0
                        && !run.isComplete()
                        && fullByproductHatchIdx >= 0) {
                    TileEntity ctrlTe = mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z);
                    if (!GtMachineInspector.isMachineActive(ctrlTe)) {
                        GtnhRtsMod.LOG.info("[Multiblock] {} idle with full byproduct Output Hatch #{} ({}L) -> unblocking!",
                                station.displayName, fullByproductHatchIdx + 1, fullByproductHatchMb);
                        byproductUnblockPass = true;
                        outputHatchIdx = fullByproductHatchIdx;
                        closeAndThen(Phase.IN_OUTPUT_HATCH);
                        return Status.RUNNING;
                    }
                }
                pollCooldown = 50;
                closeAndThen(outputHatchIdx < activeOutputHatches.size() ? Phase.IN_OUTPUT_HATCH : Phase.WAIT_PROCESSING);
                return Status.RUNNING;
            }

            case IN_RETRIEVE_CATALYSTS: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null || run.catalystsLoaded.isEmpty()) {
                    closeAndThen(Phase.DONE_OR_FAIL);
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                ItemKey cat = run.catalystsLoaded.remove(0);
                for (Slot inSlot : slots.machineInputSlots) {
                    if (inSlot.getHasStack() && ItemKeyAdapter.stackMatches(inSlot.getStack(), cat)) {
                        clicker.enqueueShiftClick(open, inSlot.slotNumber);
                        return Status.RUNNING;
                    }
                }
                if (run.catalystsLoaded.isEmpty()) {
                    closeAndThen(beginResidualInputHatchReclaimAfterClose(mc) ? Phase.IN_RECLAIM_INPUT_HATCHES : Phase.DONE_OR_FAIL);
                }
                return Status.RUNNING;
            }

            case IN_RECLAIM_INPUT_HATCHES: {
                if (reclaimHatchIdx >= reclaimHatchQueue.size()) {
                    phase = Phase.DONE_OR_FAIL;
                    return Status.RUNNING;
                }
                if (!com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                            reclaimHatchQueue, reclaimHatchIdx, java.util.Collections.emptyList());
                    startWalkTo(reclaimHatchQueue.get(reclaimHatchIdx),
                            station.displayName + " Input Hatch (reclaim)", Phase.IN_RECLAIM_INPUT_HATCHES, hint);
                    return Status.RUNNING;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (hatchCleanAttempts < 3 && drainZeroAttempts < 3) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0 && !isRawAbundantFluid(cur.getFluid().getName())) {
                            Slot emptyCell = FluidGuiHelper.findPlayerSlotWithEmptyContainer(slots, cur);
                            if (emptyCell != null) {
                                hatchCleanAttempts++;
                                GtnhRtsMod.LOG.info("[Multiblock] Reclaiming {}L residual {} from Input Hatch@{}",
                                        cur.amount, cur.getFluid().getName(), activeHatchPos);
                                beginFluidDrainClick(open, emptyCell, fh, cur, drainZeroAttempts == 0);
                                return Status.RUNNING;
                            }
                        }
                    }
                }
                reclaimHatchIdx++;
                closeAndThen(reclaimHatchIdx < reclaimHatchQueue.size() ? Phase.IN_RECLAIM_INPUT_HATCHES : Phase.DONE_OR_FAIL);
                return Status.RUNNING;
            }

            case CLOSE_SUB: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (advancePendingFluidClick(mc, open)) {
                        return Status.RUNNING;
                    }
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                phase = afterClosePhase;
                return Status.RUNNING;
            }

            case DONE_OR_FAIL:
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        return Status.RUNNING;
    }

    private static BlockPos3 playerFeet(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return null;
        return new BlockPos3(
                (int) Math.floor(mc.thePlayer.posX),
                (int) Math.floor(mc.thePlayer.posY + 0.52D),
                (int) Math.floor(mc.thePlayer.posZ));
    }

    private void refreshOrderedInputPaths(Minecraft mc) {
        BlockPos3 feet = playerFeet(mc);
        activeInputBuses = HatchOrderPolicy.orderNearestNeighbor(station.inputBuses, feet);
        BlockPos3 hatchOrigin = !activeInputBuses.isEmpty() ? activeInputBuses.get(0) : feet;
        activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(station.inputHatches, hatchOrigin);
    }

    private BlockPos3 nextInputBusHint(int currentIdx) {
        if (currentIdx + 1 < activeInputBuses.size()
                && (countPositive(run.remainingItemsToLoad) > 1 || !run.catalystsToLoad.isEmpty())) {
            return activeInputBuses.get(currentIdx + 1);
        }
        if (fluidLoadIdx < fluidLoadQueue.size() && !activeInputHatches.isEmpty()) {
            BlockPos3 cur = (currentIdx >= 0 && currentIdx < activeInputBuses.size()) ? activeInputBuses.get(currentIdx) : null;
            BlockPos3 nh = activeInputHatches.get(0);
            if (!nh.equals(cur)) return nh;
        }
        return null;
    }

    private void beginOutputCollection(Minecraft mc) {
        outputBusIdx = 0;
        outputHatchIdx = 0;
        byproductUnblockPass = false;
        fullByproductHatchIdx = -1;
        fullByproductHatchMb = 0;
        BlockPos3 feet = playerFeet(mc);
        activeOutputBuses = HatchOrderPolicy.orderNearestNeighbor(station.outputBuses, feet);
        BlockPos3 hatchOrigin = (!stage.recipe.primaryOutput.isFluid() && !activeOutputBuses.isEmpty())
                ? activeOutputBuses.get(activeOutputBuses.size() - 1) : feet;
        activeOutputHatches = HatchOrderPolicy.orderNearestNeighbor(station.outputHatches, hatchOrigin);

        if (!stage.recipe.primaryOutput.isFluid() && !activeOutputBuses.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                    activeOutputBuses, 0,
                    stage.recipe.producesFluid() ? activeOutputHatches : java.util.Collections.emptyList());
            startWalkTo(activeOutputBuses.get(0), station.displayName + " Output Bus #1", Phase.IN_OUTPUT_BUS, hint);
        } else if (!activeOutputHatches.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(activeOutputHatches, 0, java.util.Collections.emptyList());
            startWalkTo(activeOutputHatches.get(0), station.displayName + " Output Hatch #1", Phase.IN_OUTPUT_HATCH, hint);
        } else if (!activeOutputBuses.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(activeOutputBuses, 0, java.util.Collections.emptyList());
            startWalkTo(activeOutputBuses.get(0), station.displayName + " Output Bus #1", Phase.IN_OUTPUT_BUS, hint);
        } else {
            phase = Phase.WAIT_PROCESSING;
        }
    }

    private void updateCollectedDelta(Minecraft mc) {
        if (initialTargetCount < 0) return;
        int cur = countTargetInPlayerInv(mc);
        int delta = Math.max(0, cur - initialTargetCount);
        if (delta > visitCollected) {
            run.collectedOutput += (delta - visitCollected);
            visitCollected = delta;
            run.emptyCollectVisits = 0;
            ticksSinceProgress = 0;
        }
    }

    private boolean hasCarryableRemainingItems() {
        for (int v : run.remainingItemsToLoad.values()) {
            if (v > 0) return true;
        }
        return !run.catalystsToLoad.isEmpty();
    }

    private boolean hasCarryableRemainingFluids() {
        for (Map.Entry<ItemKey, Integer> e : fluidLoadQueue) {
            if (e.getValue() > 0) return true;
        }
        return false;
    }

    private static int countPositive(Map<ItemKey, Integer> map) {
        int c = 0;
        for (int v : map.values()) if (v > 0) c++;
        return c;
    }

    private boolean isFluidNeededByQueue(String fluidName) {
        if (fluidName == null) return false;
        for (Map.Entry<ItemKey, Integer> e : fluidLoadQueue) {
            if (e.getKey() != null && e.getKey().isFluid() && fluidName.equalsIgnoreCase(e.getKey().getFluidName())) {
                return true;
            }
        }
        return false;
    }

    private void startNextFluidHatchLoad(Minecraft mc) {
        if (station.inputHatches.isEmpty()) {
            failureReason = station.displayName + " has no Input Hatches";
            phase = Phase.DONE_OR_FAIL;
            return;
        }
        if (activeInputHatches == null || activeInputHatches.isEmpty()) {
            activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(station.inputHatches, playerFeet(mc));
        }
        int hatchIdx = Math.floorMod(fluidLoadIdx + fluidHatchOverflowOffset, activeInputHatches.size());
        hatchCleanAttempts = 0;
        drainZeroAttempts = 0;
        BlockPos3 hatch = activeInputHatches.get(hatchIdx);
        BlockPos3 nextHint = null;
        if (fluidLoadIdx + 1 < fluidLoadQueue.size() && activeInputHatches.size() > 1) {
            BlockPos3 nh = activeInputHatches.get(Math.floorMod(fluidLoadIdx + 1, activeInputHatches.size()));
            if (!nh.equals(hatch)) {
                nextHint = nh;
            }
        } else if (mode == Mode.FULL) {
            List<BlockPos3> follow = !stage.recipe.primaryOutput.isFluid() && !station.outputBuses.isEmpty()
                    ? HatchOrderPolicy.orderNearestNeighbor(station.outputBuses, hatch)
                    : HatchOrderPolicy.orderNearestNeighbor(station.outputHatches, hatch);
            if (!follow.isEmpty() && !follow.get(0).equals(hatch)) {
                nextHint = follow.get(0);
            }
        }
        startWalkTo(hatch, station.displayName + " Input Hatch #" + (hatchIdx + 1), Phase.IN_INPUT_HATCH, nextHint);
    }

    private boolean beginResidualInputHatchReclaim(Minecraft mc) {
        if (!populateReclaimHatchQueue(mc)) return false;
        reclaimHatchIdx = 0;
        BlockPos3 hint = HatchOrderPolicy.resolveNextHint(reclaimHatchQueue, 0, java.util.Collections.emptyList());
        startWalkTo(reclaimHatchQueue.get(0), station.displayName + " Input Hatch (reclaim)",
                Phase.IN_RECLAIM_INPUT_HATCHES, hint);
        return true;
    }

    private boolean beginResidualInputHatchReclaimAfterClose(Minecraft mc) {
        if (!populateReclaimHatchQueue(mc)) return false;
        reclaimHatchIdx = 0;
        return true;
    }

    private boolean populateReclaimHatchQueue(Minecraft mc) {
        reclaimHatchQueue.clear();
        if (station.inputHatches.isEmpty()) return false;
        if (FluidGuiHelper.countEmptyFluidContainersInInventory(mc) <= 0) return false;
        List<BlockPos3> sourceHatches = (activeInputHatches != null && !activeInputHatches.isEmpty())
                ? activeInputHatches : station.inputHatches;
        List<BlockPos3> raw = new ArrayList<>();
        int fluidIdx = 0;
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (!e.getKey().isFluid() || e.getValue() <= 0) continue;
            String fn = e.getKey().getFluidName();
            if ((e.getValue() % 1000 != 0) && !isRawAbundantFluid(fn)) {
                BlockPos3 h = sourceHatches.get(fluidIdx % sourceHatches.size());
                if (!raw.contains(h)) {
                    raw.add(h);
                }
            }
            fluidIdx++;
        }
        if (raw.isEmpty()) return false;
        reclaimHatchQueue.addAll(HatchOrderPolicy.orderNearestNeighbor(raw, playerFeet(mc)));
        return !reclaimHatchQueue.isEmpty();
    }

    private static boolean isRawAbundantFluid(String fName) {
        return "water".equalsIgnoreCase(fName) || "oil".equalsIgnoreCase(fName) || "oil_heavy".equalsIgnoreCase(fName);
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase) {
        startWalkTo(pos, label, nextPhase, null);
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase, BlockPos3 nextTargetHint) {
        activeHatchPos = pos;
        activeWalk = new WalkAndOpenAction(pos, label, nextTargetHint);
        afterWalkPhase = nextPhase;
        phase = Phase.WALK_AND_OPEN_SUB;
    }

    private void closeAndThen(Phase next) {
        afterClosePhase = next;
        phase = Phase.CLOSE_SUB;
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack) {
        beginFluidSlotClick(open, cellSlot, targetTank, batchFullStack, 1);
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack, int burstClicks) {
        clicker.enqueueLeftClick(open, cellSlot.slotNumber);
        pendingFluidTank = targetTank;
        pendingFluidBatch = batchFullStack;
        pendingFluidBurstClicks = Math.max(1, burstClicks);
        fluidStepDelay = 1;
        fluidCursorWait = 0;
    }

    private void beginFluidDrainClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank,
                                      FluidStack curFluid, boolean batchFullStack) {
        beginFluidDrainClick(open, cellSlot, targetTank, curFluid, batchFullStack, 1);
    }

    private void beginFluidDrainClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank,
                                      FluidStack curFluid, boolean batchFullStack, int burstClicks) {
        pendingDrainTank = targetTank;
        pendingDrainFluidName = (curFluid != null && curFluid.getFluid() != null) ? curFluid.getFluid().getName() : null;
        pendingDrainBeforeMb = curFluid != null ? curFluid.amount : 0;
        beginFluidSlotClick(open, cellSlot, targetTank, batchFullStack, burstClicks);
    }

    private boolean advancePendingFluidClick(Minecraft mc, Container open) {
        if (pendingFluidTank != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return true;
            }
            if (fluidStepDelay > 0) {
                fluidStepDelay--;
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && fluidCursorWait < 4) {
                fluidCursorWait++;
                return true;
            }
            if (cursor != null) {
                if (pendingFluidBatch) {
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, true);
                    pendingFluidTank = null;
                    pendingFluidBurstClicks = 0;
                    fluidStepDelay = 3;
                } else {
                    // Tick-paced: send at most 1 SYNC_CLICK per tick so server syncs cursor & tank cleanly
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, false);
                    pendingFluidBurstClicks--;
                    if (pendingFluidBurstClicks <= 0 || cursor.stackSize <= 1) {
                        pendingFluidTank = null;
                        pendingFluidBurstClicks = 0;
                        fluidStepDelay = 3;
                    } else {
                        fluidStepDelay = 1;
                    }
                }
            } else {
                GtnhRtsMod.LOG.warn("[Multiblock] Cursor stayed empty before clicking fluid slot @{}", activeHatchPos);
                if (pendingDrainTank != null) {
                    drainZeroAttempts++;
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
                pendingFluidTank = null;
                pendingFluidBurstClicks = 0;
                fluidStepDelay = 3;
            }
            return true;
        }
        if (fluidStepDelay > 0) {
            fluidStepDelay--;
            if (fluidStepDelay == 0) {
                if (pendingFluidInputEntry != null) {
                    int after = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                    int actualPoured = Math.max(0, pendingFluidInvBefore - after);
                    if (actualPoured > 0) {
                        int rem = Math.max(0, pendingFluidInputEntry.getValue() - actualPoured);
                        pendingFluidInputEntry.setValue(rem);
                        GtnhRtsMod.LOG.info("[Multiblock] Verified {}L {} poured (remaining {}L)",
                                actualPoured, pendingFluidInputName, rem);
                    } else {
                        hatchFullThisPass = true;
                        GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} full for {} (0L poured)",
                                activeHatchPos, pendingFluidInputName);
                    }
                    pendingFluidInputEntry = null;
                    pendingFluidInputName = null;
                }
                if (pendingDrainTank != null) {
                    int afterMb = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, pendingDrainFluidName);
                    int actualDrained = Math.max(0, pendingDrainBeforeMb - afterMb);
                    if (actualDrained > 0) {
                        drainZeroAttempts = 0;
                        GtnhRtsMod.LOG.info("[Multiblock] Verified drained {}L {} from Hatch@{} ({} -> {})",
                                actualDrained, pendingDrainFluidName, activeHatchPos, pendingDrainBeforeMb, afterMb);
                    } else {
                        drainZeroAttempts++;
                        GtnhRtsMod.LOG.warn("[Multiblock] Fluid drain yielded 0L for {} at Hatch@{} (attempt {}/3, batch={})",
                                pendingDrainFluidName, activeHatchPos, drainZeroAttempts, pendingFluidBatch);
                    }
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
            }
            return true;
        }
        return false;
    }

    private Status startEnableOrLoading(Minecraft mc) {
        if (GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos) && findSoftMalletSlot(mc) >= 0) {
            GtnhRtsMod.LOG.info("[Multiblock] {} controller @{} has work disabled -> tapping with Soft Mallet!",
                    station.displayName, station.pos);
            activeHatchPos = station.pos;
            maintAttempts = 0;
            maintWaitTicks = 0;
            maintPathStarted = false;
            phase = Phase.ENABLE_WORK_WALK;
            return Status.RUNNING;
        }
        return startLoadingAfterMaintenance(mc);
    }

    public static int findSoftMalletSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(st.getItem());
            if ("gregtech:gt.metatool.01".equals(reg) && st.getItemDamage() == 14) {
                return i;
            }
            try {
                int[] ids = net.minecraftforge.oredict.OreDictionary.getOreIDs(st);
                if (ids != null) {
                    for (int id : ids) {
                        if ("craftingToolSoftHammer".equals(net.minecraftforge.oredict.OreDictionary.getOreName(id))) {
                            return i;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private Status startLoadingAfterMaintenance(Minecraft mc) {
        if (stage.recipe.requiredCircuit >= 0 && station.inputBuses.isEmpty()) {
            failureReason = station.displayName + " requires an Input Bus to configure Programmed Circuit #" + stage.recipe.requiredCircuit;
            phase = Phase.DONE_OR_FAIL;
            return Status.FAILED;
        }
        refreshOrderedInputPaths(mc);
        if ((!run.remainingItemsToLoad.isEmpty() || !run.catalystsToLoad.isEmpty() || stage.recipe.requiredCircuit >= 0)
                && !activeInputBuses.isEmpty()) {
            inputBusIdx = 0;
            startWalkTo(activeInputBuses.get(0), station.displayName + " Input Bus #1",
                    Phase.IN_INPUT_BUS, nextInputBusHint(0));
        } else if (!fluidLoadQueue.isEmpty()) {
            fluidLoadIdx = 0;
            fluidHatchOverflowOffset = 0;
            startNextFluidHatchLoad(mc);
        } else if (mode == Mode.LOAD_ONLY) {
            run.loadedOnce = true;
            return Status.DONE;
        } else {
            phase = Phase.WAIT_PROCESSING;
            pollCooldown = 10;
        }
        return Status.RUNNING;
    }

    private static boolean isWithinMaintenanceReach(Minecraft mc, BlockPos3 pos) {
        net.minecraft.util.Vec3 eye = com.gtnhrts.baritone.control.InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = (pos.x + 0.5) - eye.xCoord;
        double dy = (pos.y + 0.5) - eye.yCoord;
        double dz = (pos.z + 0.5) - eye.zCoord;
        double reach = Math.max(3.5, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.35);
        return dx * dx + dy * dy + dz * dz <= reach * reach;
    }

    /**
     * Finds a reusable Maintenance Toolbox ({@code ItemGTToolbox} / {@code ItemToolbox}) STRICTLY BEFORE falling back
     * to consumable Duct Tape, honoring reusable tool maintenance first!
     */
    public static int findDuctTapeOrToolboxSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        // Pass 1: Strictly prefer reusable GT Maintenance Toolbox / IC2 Toolbox (must have NBT tools stored!)
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String cls = st.getItem().getClass().getSimpleName();
            if ("ItemGTToolbox".equals(cls) || "ItemToolbox".equals(cls)) {
                if (st.hasTagCompound() && !st.getTagCompound().hasNoTags()) {
                    return i;
                }
            }
        }
        // Pass 2: Fallback to Duct Tape only if no populated Toolbox is carried
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(st.getItem());
            if ("gregtech:gt.metaitem.01".equals(reg) && st.getItemDamage() == 32764) {
                return i;
            }
            try {
                int[] ids = net.minecraftforge.oredict.OreDictionary.getOreIDs(st);
                if (ids != null) {
                    for (int id : ids) {
                        if ("craftingDuctTape".equals(net.minecraftforge.oredict.OreDictionary.getOreName(id))) {
                            return i;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private static int countFluidInPlayerIncludingCursor(Minecraft mc, String fluidName) {
        int sum = FluidGuiHelper.countFluidInPlayerInventory(mc, fluidName);
        ItemStack cursor = mc.thePlayer != null ? mc.thePlayer.inventory.getItemStack() : null;
        if (cursor != null && cursor.stackSize > 0) {
            FluidStack fs = ItemKeyAdapter.getContainedFluid(cursor);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum += fs.amount * cursor.stackSize;
            }
        }
        return sum;
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        ItemKey out = stage.recipe.primaryOutput;
        if (out.isFluid()) {
            return FluidGuiHelper.countFluidInPlayerInventory(mc, out.getFluidName());
        }
        return countInPlayerMainInv(mc, out);
    }

    private static int countInPlayerMainInv(Minecraft mc, ItemKey key) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static Slot findMatchingPlayerSlot(ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    private int countOtherUnloadedBusTypes(List<Slot> busSlots, ItemKey currentKey) {
        int other = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0 || e.getKey().equals(currentKey)) continue;
            boolean present = false;
            for (Slot s : busSlots) {
                if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), e.getKey())) {
                    present = true;
                    break;
                }
            }
            if (!present) other++;
        }
        return other + run.catalystsToLoad.size();
    }

    private static Slot findFreeInputBusSlot(List<Slot> targetSlots, ItemKey key, int reserveEmptyForOtherTypes) {
        for (Slot s : targetSlots) {
            ItemStack st = s.getStack();
            if (st != null && ItemKeyAdapter.stackMatches(st, key) && st.stackSize < st.getMaxStackSize()) {
                return s;
            }
        }
        boolean alreadyPresent = false;
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : targetSlots) {
            if (!s.getHasStack()) {
                emptyCount++;
                if (firstEmpty == null) firstEmpty = s;
            } else if (ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                alreadyPresent = true;
            }
        }
        if (firstEmpty == null) return null;
        if (alreadyPresent && emptyCount <= reserveEmptyForOtherTypes) return null;
        return firstEmpty;
    }

    private static Slot findFreeSlot(List<Slot> targetSlots, ItemKey key) {
        for (Slot s : targetSlots) {
            ItemStack st = s.getStack();
            if (st != null && ItemKeyAdapter.stackMatches(st, key) && st.stackSize < st.getMaxStackSize()) {
                return s;
            }
        }
        for (Slot s : targetSlots) {
            if (!s.getHasStack()) return s;
        }
        return null;
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN_SUB && activeWalk != null) {
            return activeWalk.getStatusText();
        }
        String verb = mode == Mode.LOAD_ONLY
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.loading_mb", "Loading MB ")
                : (mode == Mode.COLLECT_OR_TOPUP
                        ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.collecting_mb", "Collecting MB ")
                        : com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.processing_mb", "Multiblock "));
        String unit = stage.recipe.primaryOutput.isFluid() ? "L " : "x ";
        return verb + station.displayName + " (" + run.collectedOutput + "/"
                + stage.expectedOutputCount + unit + stage.recipe.primaryOutput.displayName + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (activeWalk != null) activeWalk.cancel(mc);
        clicker.clear();
        pendingFluidTank = null;
        pendingFluidInputEntry = null;
        pendingFluidInputName = null;
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
