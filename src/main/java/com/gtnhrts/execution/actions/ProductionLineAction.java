package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.execution.ActiveMachineRun;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.lines.AdaptiveHarvestTracker;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.lines.ProductionLineStore;
import com.gtnhrts.lines.VirtualMachineShadow;
import com.gtnhrts.lines.VirtualMachineShadowManager;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified pure-client execution step for all three {@link ProductionLine} modes:
 * <ul>
 *   <li>{@link ProductionLine.Mode#SINGLE_MACHINE_PROXY}: Feeds inputs into explicit INPUT_PORT(s),
 *       registers work in {@link VirtualMachineShadow}, and harvests early from OUTPUT_PORT(s) with
 *       ground-truth overwrite &amp; automatic {@code speedFactor} calibration.</li>
 *   <li>{@link ProductionLine.Mode#BLACK_BOX}: Feeds multi-inputs into dedicated/generic INPUT_PORT(s)
 *       and harvests multi-outputs via 4-tier zero-manual-timer {@link AdaptiveHarvestTracker}, learning
 *       real observed cycle times automatically.</li>
 *   <li>{@link ProductionLine.Mode#PASSIVE}: Zero-input read-only harvest from explicit OUTPUT_PORT(s)
 *       (or AE2) with 4-tier adaptive polling when passive stock is still accumulating.</li>
 * </ul>
 */
public final class ProductionLineAction implements IExecutionStep {
    public enum Mode {
        LOAD_ONLY,
        COLLECT_OR_TOPUP
    }

    private enum Phase {
        INIT,
        FEED_NEXT_PORT,
        FEED_WALK_AND_OPEN,
        FEED_PUT_ITEMS,
        FEED_CLOSE,
        HARVEST_FINDIT_WAIT,
        HARVEST_NEXT_PORT,
        HARVEST_AE2_PICK_FAST,
        HARVEST_WIRELESS_OPEN,
        HARVEST_WALK_AND_OPEN,
        HARVEST_FROM_DRAWER,
        HARVEST_TAKE_ITEMS,
        HARVEST_CLOSE,
        DONE_OR_FAIL
    }

    private final ActiveMachineRun run;
    private final ProductionPlan.PlannedStage stage;
    private final ProductionLine line;
    private final Mode mode;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private BlockPos3 nextTargetHint;

    private Phase phase = Phase.INIT;
    private WalkAndOpenAction activeWalk;
    private Ae2PickBlockFetchAction activeAe2Pick;
    private BlockPos3 activePortPos;
    private boolean activePortIsAe2;

    /** Grouped feed queue: target input port pos -> (ItemKey -> remaining amount to deposit). */
    private final List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> feedQueue = new ArrayList<>();
    private int feedPortIdx;
    private int feedBatchesLoaded;
    private int unitsFedThisVisit;
    private boolean sawFullInputPort;
    private BlockPos3 lastFullInputPortPos;
    private boolean didTopUpThisVisit;
    private int feedSettleTicks;

    /** Output port harvest queue. */
    private final List<ProductionLine.PortBinding> harvestPorts = new ArrayList<>();
    private int harvestPortIdx;
    private int harvestSettleTicks;
    private int initialTargetInvCount = -1;
    private int visitCollected;
    private int findItWaitTicks;
    private boolean shadowReconciledThisOpen;
    private int wirelessWaitTicks;
    private int wirelessRetries;
    private int ae2RepoWaitTicks;
    private int ae2CooldownTicks;
    private int ae2LastInvCount = -1;
    private int ae2StallTicks;
    private int drawerCooldownTicks;
    private int drawerStallTicks;
    private int drawerLastInvCount = -1;
    private String failureReason = "";

    public ProductionLineAction(ActiveMachineRun run, ProductionLine line, Mode mode) {
        this.run = run;
        this.stage = run.stage;
        this.line = line;
        this.mode = mode;
    }

    public ProductionLineAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.activeWalk != null && !hasNextPortInCurrentPhase()) {
            this.activeWalk.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    private boolean hasNextPortInCurrentPhase() {
        if (phase == Phase.FEED_WALK_AND_OPEN) {
            return feedPortIdx + 1 < feedQueue.size();
        }
        if (phase == Phase.HARVEST_WALK_AND_OPEN) {
            return peekNextPhysicalHarvestPortPos(harvestPortIdx + 1) != null;
        }
        return false;
    }

    public ProductionLine getLine() {
        return line;
    }

    public BlockPos3 getCurrentHighlightPos() {
        if (activePortPos != null && !WorldStation.AE2_WIRELESS_POS.equals(activePortPos)) {
            return activePortPos;
        }
        if (mode == Mode.COLLECT_OR_TOPUP) {
            for (ProductionLine.PortBinding pb : line.findOutputPortsFor(stage.recipe.primaryOutput)) {
                if (!pb.isAe2()) return pb.pos;
            }
            for (ProductionLine.PortBinding pb : line.outputPorts) {
                if (!pb.isAe2()) return pb.pos;
            }
        }
        return line.getAnchorPos();
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                initialTargetInvCount = countTargetInPlayerInv(mc);
                visitCollected = 0;
                unitsFedThisVisit = 0;
                sawFullInputPort = false;
                lastFullInputPortPos = null;
                didTopUpThisVisit = false;

                if (mode == Mode.LOAD_ONLY) {
                    if (line.mode == ProductionLine.Mode.PASSIVE) {
                        // Passive lines have zero inputs -> immediately arm adaptive harvest tracker!
                        initHarvestTracker(mc);
                        run.loadedOnce = true;
                        GtnhRtsMod.LOG.info("[ProdLine] Armed PASSIVE harvest '{}' for {}x {}",
                                line.name, stage.expectedOutputCount, stage.recipe.primaryOutput.displayName);
                        return Status.DONE;
                    }
                    buildFeedQueue(mc);
                    if (feedQueue.isEmpty()) {
                        initHarvestTracker(mc);
                        run.loadedOnce = true;
                        return Status.DONE;
                    }
                    feedPortIdx = 0;
                    phase = Phase.FEED_NEXT_PORT;
                    return Status.RUNNING;
                }

                // Mode.COLLECT_OR_TOPUP: order AE2 ports first (0 walk), then physical output ports nearest-neighbor!
                harvestPorts.clear();
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                harvestPorts.addAll(orderOutputPortsNearestNeighbor(
                        line.findOutputPortsFor(stage.recipe.primaryOutput), feet));
                if (harvestPorts.isEmpty()) {
                    failureReason = "Production line '" + line.name + "' has no OUTPUT_PORT for "
                            + stage.recipe.primaryOutput.displayName;
                    return Status.FAILED;
                }

                // Tier 2 FindIt silent probe: if tracker is in FINDIT_PROBE mode and we don't also have pending top-up inputs,
                // send a single FindIt pulse and ONLY walk/open the chest if our OUTPUT_PORT lights up!
                if (!run.hasRemainingInputsToLoad()
                        && run.harvestTracker != null
                        && run.harvestTracker.getTier() == AdaptiveHarvestTracker.Tier.FINDIT_PROBE
                        && !stage.recipe.primaryOutput.isFluid()) {
                    ItemStack probeStack = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                    if (probeStack != null) {
                        FindItBridge.clearHighlightedPositions();
                        if (FindItBridge.requestFindItem(probeStack)) {
                            findItWaitTicks = 0;
                            phase = Phase.HARVEST_FINDIT_WAIT;
                            return Status.RUNNING;
                        }
                    }
                }

                harvestPortIdx = 0;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            // ======================== FEED INPUT PORTS ========================

            case FEED_NEXT_PORT: {
                if (feedPortIdx >= feedQueue.size()) {
                    Status feedDoneStatus = onFeedComplete(mc);
                    if (feedDoneStatus != Status.DONE) {
                        return feedDoneStatus;
                    }
                    return mode == Mode.COLLECT_OR_TOPUP ? finishHarvestAfterOptionalTopUp(mc) : Status.DONE;
                }
                Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry = feedQueue.get(feedPortIdx);
                activePortPos = entry.getKey();
                activePortIsAe2 = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                if (activePortIsAe2) {
                    failureReason = "INPUT_PORT cannot be virtual AE2 terminal on line '" + line.name + "'";
                    return Status.FAILED;
                }
                BlockPos3 portHint = resolveNextFeedHint(feedPortIdx);
                activeWalk = new WalkAndOpenAction(activePortPos,
                        line.name + RtsI18n.zhEn(" 输入口", " Input Port"), portHint);
                feedSettleTicks = 0;
                phase = Phase.FEED_WALK_AND_OPEN;
                return Status.RUNNING;
            }

            case FEED_WALK_AND_OPEN: {
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.FEED_PUT_ITEMS;
                }
                return Status.RUNNING;
            }

            case FEED_PUT_ITEMS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Input port container closed unexpectedly @" + activePortPos;
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, null, te);
                List<Slot> dstSlots = !slots.storageSlots.isEmpty() ? slots.storageSlots : slots.machineInputSlots;
                if (dstSlots.isEmpty()) {
                    failureReason = "Input port @" + activePortPos + " has no accessible inventory slots";
                    phase = Phase.FEED_CLOSE;
                    return Status.RUNNING;
                }

                Map<ItemKey, Integer> portNeeds = feedQueue.get(feedPortIdx).getValue();
                boolean movedAny = false;
                for (Map.Entry<ItemKey, Integer> req : portNeeds.entrySet()) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    Slot src = findMatchingPlayerSlot(slots.playerSlots, key);
                    if (src == null || !src.getHasStack()) continue;
                    ItemStack st = src.getStack();
                    int perCellMb = key.isFluid() ? resolveFluidPerContainerMb(st) : 1;
                    int itemCountToMove;
                    if (key.isFluid()) {
                        int cellsNeeded = Math.max(1, (need + perCellMb - 1) / perCellMb);
                        itemCountToMove = Math.min(st.stackSize, cellsNeeded);
                    } else {
                        itemCountToMove = Math.min(st.stackSize, need);
                    }
                    Slot dst = findDestinationSlot(dstSlots, st);
                    if (dst == null) {
                        sawFullInputPort = true;
                        lastFullInputPortPos = activePortPos;
                        GtnhRtsMod.LOG.warn("[ProdLine] Input port @{} full while feeding {}x {}",
                                activePortPos, itemCountToMove, key.displayName);
                        continue;
                    }
                    int dstSpace = dst.getHasStack()
                            ? (dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                            : st.getMaxStackSize();
                    int actualMove = Math.min(itemCountToMove, Math.max(1, dstSpace));
                    int actualSatisfied = key.isFluid() ? actualMove * perCellMb : actualMove;
                    clicker.enqueueMoveExact(open, src, dst, actualMove);
                    req.setValue(Math.max(0, need - actualSatisfied));
                    decrementRunRemaining(key, actualSatisfied);
                    feedBatchesLoaded++;
                    unitsFedThisVisit += actualMove;
                    movedAny = true;
                    feedSettleTicks = 0;
                    GtnhRtsMod.LOG.info("[ProdLine] Fed {}x {} into '{}' INPUT_PORT@{}",
                            actualMove, key.displayName, line.name, activePortPos);
                    break;
                }
                if (!movedAny) {
                    feedSettleTicks++;
                    if (feedSettleTicks >= 2) {
                        phase = Phase.FEED_CLOSE;
                    }
                }
                return Status.RUNNING;
            }

            case FEED_CLOSE: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (!failureReason.isEmpty()) return Status.FAILED;
                feedPortIdx++;
                phase = Phase.FEED_NEXT_PORT;
                return Status.RUNNING;
            }

            // ======================== HARVEST OUTPUT PORTS ========================

            case HARVEST_FINDIT_WAIT: {
                findItWaitTicks++;
                if (findItWaitTicks < 8) {
                    return Status.RUNNING;
                }
                List<BlockPos3> hits = FindItBridge.getHighlightedPositions();
                boolean matchedPort = false;
                for (ProductionLine.PortBinding pb : harvestPorts) {
                    if (!pb.isAe2() && hits.contains(pb.pos)) {
                        matchedPort = true;
                        break;
                    }
                }
                if (!matchedPort) {
                    // FindIt confirmed 0 target items in output port -> zero chest opens wasted!
                    if (run.harvestTracker != null) {
                        run.harvestTracker.recordEmptyProbe();
                    }
                    GtnhRtsMod.LOG.debug("[ProdLine] Tier-2 FindIt probe miss for '{}' ({}) -> skipping chest open",
                            line.name, stage.recipe.primaryOutput.displayName);
                    return Status.DONE;
                }
                GtnhRtsMod.LOG.info("[ProdLine] Tier-2 FindIt probe HIT for '{}' -> walking to harvest {}!",
                        line.name, stage.recipe.primaryOutput.displayName);
                harvestPortIdx = 0;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            case HARVEST_NEXT_PORT: {
                updateCollectedDelta(mc);
                if (run.isComplete() || harvestPortIdx >= harvestPorts.size()) {
                    return finishHarvestVisit(mc);
                }
                ProductionLine.PortBinding pb = harvestPorts.get(harvestPortIdx);
                activePortPos = pb.pos;
                activePortIsAe2 = pb.isAe2()
                        || com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                shadowReconciledThisOpen = false;
                harvestSettleTicks = 0;

                if (activePortIsAe2) {
                    activeWalk = null;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    int remNeed = Math.max(1, stage.expectedOutputCount - run.collectedOutput);
                    // Zero-GUI pick-block fast-path for PASSIVE solid single-stack AE2 wireless pulls when not already in inv
                    if (line.mode == ProductionLine.Mode.PASSIVE
                            && !stage.recipe.primaryOutput.isFluid()
                            && countTargetInPlayerInv(mc) <= 0
                            && remNeed <= Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(stage.recipe.primaryOutput))
                            && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                            && UnifiedStorageBridge.isAe2PickBlockSupported()) {
                        ItemStack proto = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                        if (proto != null && proto.getItem() != null) {
                            activeAe2Pick = new Ae2PickBlockFetchAction(stage.recipe.primaryOutput, proto);
                            phase = Phase.HARVEST_AE2_PICK_FAST;
                            return Status.RUNNING;
                        }
                    }
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }

                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                if (te != null && StorageDrawerBridge.isStorageDrawer(te)) {
                    // Direct zero-GUI click harvest from Storage Drawer!
                    Map<ItemKey, Integer> liveContents = StorageDrawerBridge.readContents(te);
                    reconcileShadowIfProxy(liveContents);
                    int liveCount = countMatching(liveContents, stage.recipe.primaryOutput);
                    int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                    int remNeed = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                    int clampable = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveCount, baseline);
                    if (clampable <= 0) {
                        harvestPortIdx++;
                        return Status.RUNNING;
                    }
                    activeWalk = null;
                    com.gtnhrts.baritone.BaritoneEngine.get().setGoalAndPath(
                            com.gtnhrts.baritone.api.Goals.near(activePortPos, 2));
                    drawerCooldownTicks = 0;
                    drawerStallTicks = 0;
                    drawerLastInvCount = -1;
                    phase = Phase.HARVEST_WALK_AND_OPEN;
                    return Status.RUNNING;
                }

                BlockPos3 portHint = resolveNextHarvestHint(harvestPortIdx);
                activeWalk = new WalkAndOpenAction(activePortPos,
                        line.name + RtsI18n.zhEn(" 输出口", " Output Port"), portHint);
                phase = Phase.HARVEST_WALK_AND_OPEN;
                return Status.RUNNING;
            }

            case HARVEST_AE2_PICK_FAST: {
                if (activeAe2Pick == null) {
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                Status ps = activeAe2Pick.tick(mc);
                if (ps == Status.DONE) {
                    activeAe2Pick = null;
                    updateCollectedDelta(mc);
                    if (run.isComplete()) {
                        return finishHarvestVisit(mc);
                    }
                    // If partial stack was pulled and more is needed, open wireless terminal for remaining items
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                if (ps == Status.FAILED) {
                    activeAe2Pick = null;
                    // Fall back to opening the wireless terminal directly (e.g. if item was already in inv or repo needed check)
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case HARVEST_WIRELESS_OPEN: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    phase = Phase.HARVEST_TAKE_ITEMS;
                    return Status.RUNNING;
                }
                if (wirelessWaitTicks > 0) {
                    wirelessWaitTicks--;
                    return Status.RUNNING;
                }
                if (wirelessRetries >= 6) {
                    HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int res = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
                if (res < 0) {
                    failureReason = "Missing linked AE2 Wireless Terminal in inventory for line '" + line.name + "'";
                    return Status.FAILED;
                }
                if (res > 0) {
                    HeadlessContainerHelper.markAutoContainerOpenRequested();
                }
                wirelessRetries++;
                wirelessWaitTicks = (res == 0) ? 3 : 12;
                return Status.RUNNING;
            }

            case HARVEST_WALK_AND_OPEN: {
                if (activeWalk == null) {
                    // Walking to a Storage Drawer (no GUI open needed!)
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (activePortPos.distSq(feet) <= 16.0D) {
                        com.gtnhrts.baritone.BaritoneEngine.get().cancel();
                        phase = Phase.HARVEST_FROM_DRAWER;
                        return Status.RUNNING;
                    }
                    com.gtnhrts.baritone.BaritoneEngine.State bst = com.gtnhrts.baritone.BaritoneEngine.get().getState();
                    if (bst == com.gtnhrts.baritone.BaritoneEngine.State.ARRIVED
                            || bst == com.gtnhrts.baritone.BaritoneEngine.State.IDLE) {
                        phase = Phase.HARVEST_FROM_DRAWER;
                        return Status.RUNNING;
                    }
                    if (bst == com.gtnhrts.baritone.BaritoneEngine.State.FAILED) {
                        failureReason = "Cannot path to Drawer OUTPUT_PORT @" + activePortPos;
                        return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.HARVEST_TAKE_ITEMS;
                }
                return Status.RUNNING;
            }

            case HARVEST_FROM_DRAWER: {
                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                if (run.isComplete()) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int nowInv = countTargetInPlayerInv(mc);
                if (drawerLastInvCount >= 0 && nowInv <= drawerLastInvCount) {
                    drawerStallTicks++;
                    if (drawerStallTicks >= 3) {
                        harvestPortIdx++;
                        phase = Phase.HARVEST_NEXT_PORT;
                        return Status.RUNNING;
                    }
                } else if (drawerLastInvCount >= 0 && nowInv > drawerLastInvCount) {
                    recordShadowHarvested(nowInv - drawerLastInvCount);
                    drawerStallTicks = 0;
                }
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                StorageDrawerBridge.SlotMatch match = StorageDrawerBridge.findMatchingSlot(te, stage.recipe.primaryOutput);
                if (match == null || match.storedCount <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int remNeed = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                boolean isFluidOut = stage.recipe.primaryOutput.isFluid();
                int perCellMb = isFluidOut ? resolveFluidPerContainerMb(match.prototype) : 1;
                int liveUnits = isFluidOut ? match.storedCount * perCellMb : match.storedCount;
                int clampedUnits = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveUnits, baseline);
                if (clampedUnits <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int itemsWanted = isFluidOut ? Math.max(1, (clampedUnits + perCellMb - 1) / perCellMb) : clampedUnits;
                int maxAllowedItems = isFluidOut ? Math.max(0, clampedUnits / perCellMb) : clampedUnits;
                boolean takeStack = itemsWanted >= Math.max(1, match.prototype.getMaxStackSize())
                        && (line.mode != ProductionLine.Mode.BLACK_BOX || maxAllowedItems >= Math.max(1, match.prototype.getMaxStackSize()));
                int side = StorageDrawerBridge.getFrontSide(te);
                float[] hit = StorageDrawerBridge.computeHitCoordsForSlot(mc.theWorld, activePortPos, te, match.slotIndex);
                drawerLastInvCount = nowInv;
                StorageDrawerBridge.sendTakeClick(mc, activePortPos, side, hit[0], hit[1], hit[2], takeStack);
                drawerCooldownTicks = 3;
                return Status.RUNNING;
            }

            case HARVEST_TAKE_ITEMS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                // AE2 Wireless / Wired ME Output Port
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    if (ae2CooldownTicks > 0) {
                        ae2CooldownTicks--;
                        return Status.RUNNING;
                    }
                    updateCollectedDelta(mc);
                    int nowInv = countTargetInPlayerInv(mc);
                    if (ae2LastInvCount >= 0) {
                        if (nowInv > ae2LastInvCount) {
                            recordShadowHarvested(nowInv - ae2LastInvCount);
                            ae2StallTicks = 0;
                        } else {
                            ae2StallTicks++;
                            if (ae2StallTicks >= 3) {
                                phase = Phase.HARVEST_CLOSE;
                                return Status.RUNNING;
                            }
                        }
                        ae2LastInvCount = -1;
                    }
                    if (run.isComplete()) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    List<UnifiedStorageBridge.StoredEntry> aeEntries = UnifiedStorageBridge.readOpenAe2GuiRepo(mc);
                    if (aeEntries.isEmpty() && ae2RepoWaitTicks < 15) {
                        ae2RepoWaitTicks++;
                        return Status.RUNNING;
                    }
                    if (!shadowReconciledThisOpen && !aeEntries.isEmpty()) {
                        shadowReconciledThisOpen = true;
                        Map<ItemKey, Integer> aeMap = new LinkedHashMap<>();
                        for (UnifiedStorageBridge.StoredEntry se : aeEntries) {
                            ItemKey k = ItemKeyAdapter.fromStack(se.template);
                            if (k != null) aeMap.merge(k, se.count, Integer::sum);
                            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(se.template);
                            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                                if (fk != null) aeMap.merge(fk, fs.amount * se.count, Integer::sum);
                            }
                        }
                        reconcileShadowIfProxy(aeMap);
                    }
                    int remNeed = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                    ItemKey target = stage.recipe.primaryOutput;
                    UnifiedStorageBridge.StoredEntry match = null;
                    for (UnifiedStorageBridge.StoredEntry se : aeEntries) {
                        if (se.count > 0 && ItemKeyAdapter.stackMatches(se.template, target)) {
                            match = se;
                            break;
                        }
                    }
                    if (match == null) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int perCellMb = target.isFluid() ? resolveFluidPerContainerMb(match.template) : 1;
                    int liveUnits = target.isFluid() ? match.count * perCellMb : match.count;
                    int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                    int clampedNeed = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveUnits, baseline);
                    if (clampedNeed <= 0) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int itemsNeeded = target.isFluid()
                            ? Math.max(1, (clampedNeed + perCellMb - 1) / perCellMb)
                            : clampedNeed;
                    int maxStack = Math.max(1, match.template.getMaxStackSize());
                    int maxAllowedItems = target.isFluid() ? Math.max(0, clampedNeed / perCellMb) : clampedNeed;
                    boolean takeStack = itemsNeeded >= maxStack
                            && (line.mode != ProductionLine.Mode.BLACK_BOX || maxAllowedItems >= maxStack);
                    ae2LastInvCount = nowInv;
                    if (UnifiedStorageBridge.tryWithdrawFromOpenAe2Terminal(mc, open, target, takeStack)) {
                        ae2CooldownTicks = 4;
                    } else {
                        phase = Phase.HARVEST_CLOSE;
                    }
                    return Status.RUNNING;
                }

                // Normal Chest / Iron Chest / Barrel / Buffer Output Port
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, null, te);
                List<Slot> srcSlots = !slots.storageSlots.isEmpty() ? slots.storageSlots : slots.machineOutputSlots;

                Map<ItemKey, Integer> realMap = snapshotSlots(srcSlots);
                // Ground-truth overwrite & speedFactor auto-calibration BEFORE taking items out!
                if (!shadowReconciledThisOpen) {
                    shadowReconciledThisOpen = true;
                    reconcileShadowIfProxy(realMap);
                }

                updateCollectedDelta(mc);
                ItemKey target = stage.recipe.primaryOutput;
                int remNeed = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                int liveInPort = countMatching(realMap, target);
                int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                int clampedNeed = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveInPort, baseline);
                boolean tookAny = false;
                if (clampedNeed > 0) {
                    for (Slot s : srcSlots) {
                        if (!s.getHasStack()) continue;
                        ItemStack st = s.getStack();
                        if (!ItemKeyAdapter.stackMatches(st, target)) continue;
                        Slot dst = findDestinationSlot(slots.playerSlots, st);
                        if (dst == null) {
                            GtnhRtsMod.LOG.info("[ProdLine] Player inventory full while harvesting from '{}' @{}",
                                    line.name, activePortPos);
                            break;
                        }
                        int dstSpace = dst.getHasStack()
                                ? (dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                                : st.getMaxStackSize();
                        int perCellMb = target.isFluid() ? resolveFluidPerContainerMb(st) : 1;
                        int takeItems;
                        if (target.isFluid()) {
                            int cellsNeeded = Math.max(1, (clampedNeed + perCellMb - 1) / perCellMb);
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), cellsNeeded);
                        } else {
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), clampedNeed);
                        }
                        if (takeItems <= 0) continue;
                        clicker.enqueueMoveExact(open, s, dst, takeItems);
                        recordShadowHarvested(target.isFluid() ? takeItems * perCellMb : takeItems);
                        tookAny = true;
                        harvestSettleTicks = 0;
                        GtnhRtsMod.LOG.info("[ProdLine] Harvesting {}x {} from '{}' OUTPUT_PORT@{}",
                                takeItems, target.displayName, line.name, activePortPos);
                        break;
                    }
                }
                if (!tookAny) {
                    harvestSettleTicks++;
                    if (harvestSettleTicks >= 2) {
                        phase = Phase.HARVEST_CLOSE;
                    }
                }
                return Status.RUNNING;
            }

            case HARVEST_CLOSE: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    StationRegistry.get().recordOpenStorageContainer(activePortPos, open);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                updateCollectedDelta(mc);
                harvestPortIdx++;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            case DONE_OR_FAIL:
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        return Status.RUNNING;
    }

    private static int resolveFluidPerContainerMb(ItemStack st) {
        if (st == null) return 1000;
        net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
        if (fs != null && fs.amount > 0) return fs.amount;
        int cap = ItemKeyAdapter.getContainerCapacity(st);
        return cap > 0 ? cap : 1000;
    }

    private static List<ProductionLine.PortBinding> orderOutputPortsNearestNeighbor(
            List<ProductionLine.PortBinding> ports, BlockPos3 startFeet) {
        if (ports == null || ports.size() <= 1) {
            return ports == null ? java.util.Collections.emptyList() : new ArrayList<>(ports);
        }
        List<ProductionLine.PortBinding> ordered = new ArrayList<>(ports.size());
        List<ProductionLine.PortBinding> physical = new ArrayList<>(ports.size());
        for (ProductionLine.PortBinding pb : ports) {
            if (pb == null) continue;
            if (pb.isAe2() || WorldStation.isZeroWalkVirtualStorage(pb.pos)) {
                ordered.add(pb);
            } else {
                physical.add(pb);
            }
        }
        if (physical.size() <= 1) {
            ordered.addAll(physical);
            return ordered;
        }
        List<BlockPos3> rawPositions = new ArrayList<>(physical.size());
        for (ProductionLine.PortBinding pb : physical) {
            rawPositions.add(pb.pos);
        }
        List<BlockPos3> sortedPos = ChestIndexAction.Routing.sortNearestNeighbor(rawPositions, startFeet);
        boolean[] used = new boolean[physical.size()];
        for (BlockPos3 sp : sortedPos) {
            for (int i = 0; i < physical.size(); i++) {
                if (!used[i] && sp.equals(physical.get(i).pos)) {
                    ordered.add(physical.get(i));
                    used[i] = true;
                }
            }
        }
        for (int i = 0; i < physical.size(); i++) {
            if (!used[i]) ordered.add(physical.get(i));
        }
        return ordered;
    }

    private BlockPos3 resolveNextFeedHint(int currentIdx) {
        for (int i = currentIdx + 1; i < feedQueue.size(); i++) {
            BlockPos3 p = feedQueue.get(i).getKey();
            if (p != null && !WorldStation.isZeroWalkVirtualStorage(p)) return p;
        }
        return nextTargetHint;
    }

    private BlockPos3 peekNextPhysicalHarvestPortPos(int fromIdx) {
        for (int i = fromIdx; i < harvestPorts.size(); i++) {
            ProductionLine.PortBinding pb = harvestPorts.get(i);
            if (pb != null && !pb.isAe2() && !WorldStation.isZeroWalkVirtualStorage(pb.pos)) {
                return pb.pos;
            }
        }
        if (!didTopUpThisVisit && run.hasRemainingInputsToLoad() && line.mode != ProductionLine.Mode.PASSIVE) {
            for (ProductionLine.PortBinding inPort : line.inputPorts) {
                if (inPort != null && !inPort.isAe2()) return inPort.pos;
            }
        }
        return null;
    }

    private BlockPos3 resolveNextHarvestHint(int currentIdx) {
        BlockPos3 nextPort = peekNextPhysicalHarvestPortPos(currentIdx + 1);
        return nextPort != null ? nextPort : nextTargetHint;
    }

    private void buildFeedQueue(Minecraft mc) {
        feedQueue.clear();
        Map<BlockPos3, Map<ItemKey, Integer>> grouped = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            ProductionLine.PortBinding pb = line.findBestInputPortFor(e.getKey());
            if (pb != null) {
                grouped.computeIfAbsent(pb.pos, k -> new LinkedHashMap<>())
                        .merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            ProductionLine.PortBinding pb = line.findBestInputPortFor(e.getKey());
            if (pb != null) {
                grouped.computeIfAbsent(pb.pos, k -> new LinkedHashMap<>())
                        .merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        if (grouped.size() <= 1 || mc == null || mc.thePlayer == null) {
            feedQueue.addAll(grouped.entrySet());
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<BlockPos3> orderedPos = ChestIndexAction.Routing.sortNearestNeighbor(
                new ArrayList<>(grouped.keySet()), feet);
        for (BlockPos3 p : orderedPos) {
            Map<ItemKey, Integer> needs = grouped.remove(p);
            if (needs != null) {
                feedQueue.add(new java.util.AbstractMap.SimpleEntry<>(p, needs));
            }
        }
        feedQueue.addAll(grouped.entrySet());
    }

    private Status onFeedComplete(Minecraft mc) {
        if (unitsFedThisVisit <= 0 && !feedQueue.isEmpty()) {
            if (!run.loadedOnce) {
                if (sawFullInputPort) {
                    failureReason = "Production line '" + line.name + "' INPUT_PORT @"
                            + (lastFullInputPortPos != null ? lastFullInputPortPos : "?") + " is full (0 items loaded)";
                } else {
                    failureReason = "Missing required input items in inventory for production line '" + line.name + "'";
                }
                return Status.FAILED;
            }
            GtnhRtsMod.LOG.info("[ProdLine] Top-up deferred on '{}' (INPUT_PORT currently full; waiting for line to consume buffer)",
                    line.name);
            return Status.DONE;
        }

        boolean firstLoad = !run.loadedOnce;
        run.loadedOnce = true;

        // 1. Register ONLY actually-completed fed batches in VirtualMachineShadow for SINGLE_MACHINE_PROXY!
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            VirtualMachineShadow shadow = VirtualMachineShadowManager.get().getOrCreate(line);
            if (shadow != null) {
                int fullyFedNow = com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                        stage.batches, stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
                // Ensure at least 1 batch is tracked if partial multi-item batch started feeding so shadow monitors progress
                if (fullyFedNow == 0 && unitsFedThisVisit > 0 && run.fedShadowBatches == 0 && !run.hasRemainingInputsToLoad()) {
                    fullyFedNow = Math.max(1, stage.batches);
                }
                int newlyFedBatches = Math.max(0, fullyFedNow - run.fedShadowBatches);
                if (newlyFedBatches > 0) {
                    run.fedShadowBatches = fullyFedNow;
                    int machineTier = run.assignedStation != null ? run.assignedStation.tier : stage.recipe.minTier;
                    int ocDur = VirtualMachineShadow.computeOverclockedDuration(
                            stage.recipe.durationTicks, stage.recipe.minTier, machineTier);
                    shadow.enqueueFedWork(stage.recipe.primaryOutput, stage.recipe.primaryOutputCount,
                            stage.recipe.extraOutputs, ocDur, newlyFedBatches);
                    GtnhRtsMod.LOG.info("[ShadowSim] Enqueued {}x {} (totalFed={}/{}, ocDur={}t, speed={}x) on proxy '{}'",
                            newlyFedBatches, stage.recipe.primaryOutput.displayName, run.fedShadowBatches, stage.batches, ocDur,
                            String.format(java.util.Locale.ROOT, "%.2f", shadow.getSpeedFactor()), line.name);
                }
            }
        }
        // 2. Initialize 4-tier AdaptiveHarvestTracker & output baselines on initial feed!
        if (firstLoad) {
            initHarvestTracker(mc);
        }
        return Status.DONE;
    }

    private void initHarvestTracker(Minecraft mc) {
        if (line.mode != ProductionLine.Mode.BLACK_BOX && line.mode != ProductionLine.Mode.PASSIVE) {
            return;
        }
        List<ProductionLine.PortBinding> outs = line.findOutputPortsFor(stage.recipe.primaryOutput);
        if (outs.isEmpty()) return;

        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        boolean allSynced = true;
        boolean anyAe2 = false;
        int primaryBaseline = 0;

        for (int i = 0; i < outs.size(); i++) {
            ProductionLine.PortBinding port = outs.get(i);
            boolean portAe2 = port.isAe2()
                    || com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(port.pos);
            int base = 0;
            if (portAe2) {
                anyAe2 = true;
                allSynced = false;
                base = countMatching(snap.get(WorldStation.AE2_WIRELESS_POS), stage.recipe.primaryOutput);
            } else if (mc != null && mc.theWorld != null) {
                TileEntity te = mc.theWorld.getTileEntity(port.pos.x, port.pos.y, port.pos.z);
                boolean synced = te != null && StorageDrawerBridge.isClientSyncedStorage(te);
                if (!synced) allSynced = false;
                if (synced) {
                    base = countMatching(StorageDrawerBridge.readContents(te), stage.recipe.primaryOutput);
                } else {
                    base = countMatching(snap.get(port.pos), stage.recipe.primaryOutput);
                }
            } else {
                allSynced = false;
            }
            run.baselineOutputSnapshot.put(port.pos, base);
            if (i == 0) primaryBaseline = base;
        }

        ProductionLine.PortBinding primaryPort = outs.get(0);
        boolean isPrimaryAe2 = primaryPort.isAe2()
                || com.gtnhrts.lines.ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(primaryPort.pos);
        BlockPos3 feet = mc != null && mc.thePlayer != null ? InputOverrideHandler.getPlayerFeet(mc.thePlayer) : primaryPort.pos;
        double distSq = isPrimaryAe2 ? 0.0D : primaryPort.pos.distSq(feet);
        AdaptiveHarvestTracker.Tier tier = AdaptiveHarvestTracker.selectTier(
                anyAe2 && outs.size() == 1, allSynced, primaryBaseline, distSq, FindItBridge.isAvailable());
        String lrId = com.gtnhrts.lines.ProductionLineRecipeBridge.extractLineRecipeId(stage.recipe.recipeId, line.id);
        double learned = ProductionLineStore.get().getLearnedCycleTicks(
                line.id, lrId, Math.max(60.0D, stage.estimatedDurationTicks()));
        run.harvestTracker = new AdaptiveHarvestTracker(tier, learned);
        GtnhRtsMod.LOG.info("[ProdLine] '{}' armed 4-tier harvest: tier={} baseline={} learnedCycle={}t",
                line.name, tier, primaryBaseline, Math.round(learned));
    }

    private Status finishHarvestVisit(Minecraft mc) {
        updateCollectedDelta(mc);
        // If not yet complete and this line still has remaining top-up inputs in inventory, feed them now!
        if (!run.isComplete() && !didTopUpThisVisit && run.hasRemainingInputsToLoad()
                && line.mode != ProductionLine.Mode.PASSIVE) {
            buildFeedQueue(mc);
            if (!feedQueue.isEmpty() && hasAnyFeedableInputInPlayerInv(mc)) {
                didTopUpThisVisit = true;
                unitsFedThisVisit = 0;
                sawFullInputPort = false;
                feedPortIdx = 0;
                phase = Phase.FEED_NEXT_PORT;
                return Status.RUNNING;
            }
        }
        return finishHarvestAfterOptionalTopUp(mc);
    }

    private boolean hasAnyFeedableInputInPlayerInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : feedQueue) {
            for (Map.Entry<ItemKey, Integer> need : entry.getValue().entrySet()) {
                if (need.getValue() <= 0 || need.getKey() == null) continue;
                ItemKey key = need.getKey();
                if (key.isFluid()) {
                    if (com.gtnhrts.execution.gui.FluidGuiHelper.countFluidInPlayerInventory(mc, key.getFluidName()) > 0) {
                        return true;
                    }
                } else {
                    for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                        if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private Status finishHarvestAfterOptionalTopUp(Minecraft mc) {
        updateCollectedDelta(mc);
        if (run.isComplete()) {
            if ((line.mode == ProductionLine.Mode.BLACK_BOX || line.mode == ProductionLine.Mode.PASSIVE)
                    && run.harvestTracker != null) {
                int rawElapsed = run.harvestTracker.getTotalElapsedTicks();
                if (line.mode == ProductionLine.Mode.BLACK_BOX || rawElapsed >= 10) {
                    int elapsed = Math.max(10, rawElapsed);
                    double perBatch = elapsed / (double) Math.max(1, stage.batches);
                    String lrId = com.gtnhrts.lines.ProductionLineRecipeBridge.extractLineRecipeId(stage.recipe.recipeId, line.id);
                    ProductionLineStore.get().recordObservedCycleTicks(line.id, lrId, perBatch);
                }
            }
            if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
                VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
                if (sh != null && !sh.hasPendingWork()) {
                    sh.clearQueuedWork();
                }
            }
            GtnhRtsMod.LOG.info("[ProdLine] Completed '{}' ({}/{} {})",
                    line.name, run.collectedOutput, stage.expectedOutputCount,
                    stage.recipe.primaryOutput.displayName);
            return Status.DONE;
        }
        if (visitCollected > 0 || unitsFedThisVisit > 0) {
            run.emptyCollectVisits = 0;
            if (visitCollected > 0 && run.harvestTracker != null) {
                run.harvestTracker.recordPartialProgress();
            }
            return Status.DONE;
        }
        if (run.harvestTracker != null) {
            run.harvestTracker.recordEmptyProbe();
        }
        // Check if single-machine proxy is still active -> never count active ticks as stall!
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && line.machinePos != null) {
            TileEntity mte = mc.theWorld.getTileEntity(line.machinePos.x, line.machinePos.y, line.machinePos.z);
            if (VirtualMachineShadowManager.readClientMachineActive(mte)) {
                run.emptyCollectVisits = 0;
                return Status.DONE;
            }
        }
        run.emptyCollectVisits++;
        int maxEmpty = (line.mode == ProductionLine.Mode.PASSIVE) ? 24 : 12;
        if (run.emptyCollectVisits >= maxEmpty) {
            failureReason = "Production line '" + line.name + "' stalled (" + run.collectedOutput + "/"
                    + stage.expectedOutputCount + " " + stage.recipe.primaryOutput.displayName + ")";
            return Status.FAILED;
        }
        return Status.DONE;
    }

    private void reconcileShadowIfProxy(Map<ItemKey, Integer> realContents) {
        if (line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || realContents == null) return;
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getOrCreate(line);
        if (sh != null) {
            sh.reconcileWithRealOutput(realContents, stage.recipe.primaryOutput, stage.recipe.primaryOutputCount);
        }
    }

    private void recordShadowHarvested(int taken) {
        if (line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || taken <= 0) return;
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
        if (sh != null) {
            sh.recordHarvested(stage.recipe.primaryOutput, taken);
        }
    }

    private void decrementRunRemaining(ItemKey key, int amount) {
        if (key == null || amount <= 0) return;
        Map<ItemKey, Integer> map = key.isFluid() ? run.remainingFluidsToLoad : run.remainingItemsToLoad;
        Integer cur = map.get(key);
        if (cur != null) {
            map.put(key, Math.max(0, cur - amount));
            return;
        }
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() > 0 && e.getKey().matches(key)) {
                e.setValue(Math.max(0, e.getValue() - amount));
                return;
            }
        }
    }

    private void updateCollectedDelta(Minecraft mc) {
        if (initialTargetInvCount < 0) return;
        int cur = countTargetInPlayerInv(mc);
        int delta = Math.max(0, cur - initialTargetInvCount);
        if (delta > visitCollected) {
            run.collectedOutput += (delta - visitCollected);
            visitCollected = delta;
            run.emptyCollectVisits = 0;
        }
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        ItemKey out = stage.recipe.primaryOutput;
        if (out.isFluid()) {
            return com.gtnhrts.execution.gui.FluidGuiHelper.countFluidInPlayerInventory(mc, out.getFluidName());
        }
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, out)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static Map<ItemKey, Integer> snapshotSlots(List<Slot> slots) {
        Map<ItemKey, Integer> map = new LinkedHashMap<>();
        for (Slot s : slots) {
            if (!s.getHasStack()) continue;
            ItemStack st = s.getStack();
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k != null) {
                map.merge(k, st.stackSize, Integer::sum);
            }
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) {
                    map.merge(fk, fs.amount * st.stackSize, Integer::sum);
                }
            }
        }
        return map;
    }

    private static int countMatching(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target)) {
                sum += Math.max(0, e.getValue());
            }
        }
        return sum;
    }

    private static Slot findMatchingPlayerSlot(List<Slot> playerSlots, ItemKey key) {
        for (Slot s : playerSlots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    private static Slot findDestinationSlot(List<Slot> dstSlots, ItemStack sample) {
        Slot empty = null;
        for (Slot s : dstSlots) {
            if (!s.isItemValid(sample)) continue;
            ItemStack cur = s.getStack();
            if (cur == null) {
                if (empty == null) empty = s;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize < cur.getMaxStackSize()) {
                return s;
            }
        }
        return empty;
    }

    @Override
    public String getStatusText() {
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
            String shStr = sh != null ? (" [" + sh.getStatusSummary() + "]") : "";
            return RtsI18n.zhEn("外挂桶 ", "Proxy ") + line.name + " -> " + stage.recipe.primaryOutput.displayName
                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")" + shStr;
        }
        return (line.mode == ProductionLine.Mode.PASSIVE
                ? RtsI18n.zhEn("被动产线 ", "Passive Line ")
                : RtsI18n.zhEn("黑箱产线 ", "Black-Box Line "))
                + line.name + " -> " + stage.recipe.primaryOutput.displayName
                + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (activeWalk != null) {
            activeWalk.cancel(mc);
            activeWalk = null;
        }
        if (activeAe2Pick != null) {
            activeAe2Pick.cancel(mc);
            activeAe2Pick = null;
        }
        com.gtnhrts.baritone.BaritoneEngine.get().cancel();
        clicker.clear();
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
