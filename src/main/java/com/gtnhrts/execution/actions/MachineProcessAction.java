package com.gtnhrts.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.execution.ActiveMachineRun;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.execution.gui.GtCircuitHelper;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Executes a singleblock machine stage (GT5u Singleblock or Vanilla Furnace) in one of three modes:
 * <ul>
 *   <li>{@link Mode#LOAD_ONLY}: Walk -> open -> configure Ghost Circuit -> load catalysts/items/fluids/fuel -> close immediately so the player can service other machines in parallel!</li>
 *   <li>{@link Mode#COLLECT_OR_TOPUP}: Walk back -> open -> collect finished outputs -> top up remaining inputs if needed -> retrieve catalysts &amp; clean tanks once complete -> close!</li>
 *   <li>{@link Mode#FULL}: Inline single-visit mode for very fast recipes (&lt;= 40 ticks).</li>
 * </ul>
 */
public final class MachineProcessAction implements IExecutionStep {
    public enum Mode {
        FULL,
        LOAD_ONLY,
        COLLECT_OR_TOPUP
    }

    /**
     * Pure-Java headless-safe vanilla furnace fuel math (zero Minecraft imports).
     * Handles GTNH nerfed plank/wood burn times (e.g. 75 ticks instead of clamping >= 100)
     * and accounts for live burn ticks remaining + already-loaded fuel slot count.
     */
    public static final class FurnaceFuelLogic {
        private FurnaceFuelLogic() {}

        public static int computeNeededBurnTicks(int remainingItems) {
            return Math.max(0, remainingItems) * 200;
        }

        public static int computeDeficitBurnTicks(int remainingItems,
                                                  int activeBurnTicks,
                                                  int loadedFuelCount,
                                                  int loadedFuelBurnPerItem) {
            int needed = computeNeededBurnTicks(remainingItems);
            long covered = Math.max(0L, activeBurnTicks)
                    + (long) Math.max(0, loadedFuelCount) * Math.max(0, loadedFuelBurnPerItem);
            return (int) Math.max(0L, needed - covered);
        }

        public static int computeFuelItemsToLoad(int deficitBurnTicks,
                                                 int burnPerItem,
                                                 int maxAvailableInSlot,
                                                 int maxFitInFuelSlot) {
            if (deficitBurnTicks <= 0 || burnPerItem <= 0 || maxAvailableInSlot <= 0 || maxFitInFuelSlot <= 0) {
                return 0;
            }
            int itemsNeeded = (deficitBurnTicks + burnPerItem - 1) / burnPerItem;
            return Math.min(itemsNeeded, Math.min(maxAvailableInSlot, maxFitInFuelSlot));
        }
    }

    /**
     * Pure-Java headless-safe solid input top-up helper (zero Minecraft imports).
     * Allows topping up matching partial stacks ({@code stackSize < maxStackSize}, e.g. 72 Ingots in a
     * Compressor or Alloy Smelter leaving a 1-Ingot partial stack) even when zero machine input slots are empty!
     */
    public static final class InputTopUpLogic {
        private InputTopUpLogic() {}

        public static boolean hasPartialStackSpace(int currentStackSize, int maxStackSize) {
            return currentStackSize > 0 && maxStackSize > 1 && currentStackSize < maxStackSize;
        }

        public static boolean canUseEmptyInputSlot(int emptySlotCount,
                                                   boolean alreadyPresentInMachine,
                                                   int reserveEmptyForOtherTypes) {
            if (emptySlotCount <= 0) return false;
            if (alreadyPresentInMachine && emptySlotCount <= Math.max(0, reserveEmptyForOtherTypes)) {
                return false;
            }
            return true;
        }

        public static boolean canInsertSolidInput(int remainingNeed,
                                                  boolean hasMatchingPartialSlot,
                                                  int emptySlotCount,
                                                  boolean alreadyPresentInMachine,
                                                  int reserveEmptyForOtherTypes) {
            if (remainingNeed <= 0) return false;
            if (hasMatchingPartialSlot) return true;
            return canUseEmptyInputSlot(emptySlotCount, alreadyPresentInMachine, reserveEmptyForOtherTypes);
        }
    }

    private enum Phase {
        WALK_AND_OPEN,
        CONFIGURE_CIRCUIT,
        INSERT_INPUTS,
        WAIT_AND_COLLECT,
        RETRIEVE_AND_CLEANUP,
        CLOSING
    }

    private final ActiveMachineRun run;
    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final Mode mode;
    private final boolean allowLeaveEarly;
    private final Map<ItemKey, Integer> protectedIngredients;
    private com.gtnhrts.baritone.api.BlockPos3 nextTargetHint;
    private WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.WALK_AND_OPEN;
    private int initialTargetCount = -1;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    private boolean triedTopUpThisVisit;
    private int collectSettleTicks;
    private int inlineWaitTicks;
    private int idleGraceTicks;
    private int totalWaitTicks;
    private int ticksSinceProgress;
    private int circuitSettleTicks;
    private int circuitAttempts;
    private int circuitReopenRetries;
    private boolean loggedOpen;
    private int outputShiftAttempts;
    private int cleanupDrainAttempts;
    private int missingInputSyncTicks;

    // Pending fluid-slot click transaction with exact verified delta accounting (both pour & drain)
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
    private boolean fluidTankFullThisPass;
    private final java.util.Set<String> creditedInitialTankFluids = new java.util.HashSet<>();
    private String failureReason = "";

    public MachineProcessAction(ProductionPlan.PlannedStage stage) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL, false, Collections.emptyMap());
    }

    public MachineProcessAction(ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> protectedIngredients) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL, false, protectedIngredients);
    }

    public MachineProcessAction(ActiveMachineRun run, Mode mode, boolean allowLeaveEarly,
                                Map<ItemKey, Integer> protectedIngredients) {
        this.run = run;
        this.stage = run.stage;
        this.station = run.assignedStation;
        this.mode = mode;
        this.allowLeaveEarly = allowLeaveEarly;
        this.protectedIngredients = protectedIngredients != null ? protectedIngredients : Collections.emptyMap();
        this.walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
    }

    public MachineProcessAction withNextTargetHint(com.gtnhrts.baritone.api.BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public com.gtnhrts.baritone.api.BlockPos3 getNextTargetHint() {
        return nextTargetHint;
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

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    initialTargetCount = countTargetInPlayerInv(mc);
                    visitCollected = 0;
                    phase = (mode == Mode.COLLECT_OR_TOPUP) ? Phase.WAIT_AND_COLLECT : Phase.CONFIGURE_CIRCUIT;
                }
                return Status.RUNNING;
            }

            case CONFIGURE_CIRCUIT: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = station.displayName + " GUI closed during circuit setup";
                    return Status.FAILED;
                }
                com.gtnhrts.baritone.api.BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (!loggedOpen) {
                    loggedOpen = true;
                    int curCirc = GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot);
                    GtnhRtsMod.LOG.info("[MachineProcess] Opened {} ({}) container={} inputs={} outputs={} fluids={} playerSlots={} hasGhost={} curCircuit={} reqCircuit={}",
                            station.displayName, mode, open.getClass().getSimpleName(),
                            slots.machineInputSlots.size(), slots.machineOutputSlots.size(),
                            FluidGuiHelper.findFluidHandlers(open).size(), slots.playerSlots.size(),
                            GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot), curCirc, stage.recipe.requiredCircuit);
                }

                int reqCircInit = GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit);
                if (station.type == StationType.GT_SINGLEBLOCK && GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int cur = GtCircuitHelper.normalizeRequiredCircuit(GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot));
                    if (cur != reqCircInit) {
                        if (circuitSettleTicks > 0) {
                            circuitSettleTicks--;
                            return Status.RUNNING;
                        }
                        if (circuitAttempts < 5) {
                            circuitAttempts++;
                            if (GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, reqCircInit)) {
                                circuitSettleTicks = 8;
                                return Status.RUNNING;
                            }
                        }
                        // If a server dimension-unload invalidated the open MUI2 container,
                        // close and re-open the machine cleanly to get a fresh live ModularContainer!
                        if (circuitReopenRetries < 2) {
                            circuitReopenRetries++;
                            circuitAttempts = 0;
                            circuitSettleTicks = 0;
                            loggedOpen = false;
                            GtnhRtsMod.LOG.warn("[MachineProcess] Circuit #{} not confirmed on {} (reopen retry {}/2) — closing & reopening GUI",
                                    reqCircInit, station.displayName, circuitReopenRetries);
                            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                            walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
                            phase = Phase.WALK_AND_OPEN;
                            return Status.RUNNING;
                        }
                        if (reqCircInit >= 0 && !GtCircuitHelper.isCircuitSatisfied(station, te, slots.circuitSlot, reqCircInit)) {
                            failureReason = station.displayName + " requires Programmed Circuit #" + reqCircInit
                                    + " (currently " + (cur >= 0 ? "#" + cur : "unset") + ")";
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                    } else if (circuitAttempts > 0) {
                        GtnhRtsMod.LOG.info("[MachineProcess] Server confirmed ghost circuit #{} on {}",
                                cur, station.displayName);
                    }
                } else if (station.type == StationType.GT_SINGLEBLOCK && reqCircInit > 0) {
                    failureReason = station.displayName + " does not support Programmed Circuit #" + reqCircInit;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                phase = Phase.INSERT_INPUTS;
                return Status.RUNNING;
            }

            case INSERT_INPUTS: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = station.displayName + " GUI closed during input loading";
                    return Status.FAILED;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                com.gtnhrts.baritone.api.BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (slots.machineInputSlots.isEmpty() && slots.specialSlot == null && run.remainingFluidsToLoad.isEmpty()) {
                    failureReason = "Could not detect input slots on " + station.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // 0. Clear any residual solid outputs AND conflicting leftover input items before loading our first input!
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                    for (Slot outSlot : slots.machineOutputSlots) {
                        if (outSlot.getHasStack() && com.gtnhrts.execution.MachineCleanupHelper.canPlayerReceive(slots, outSlot.getStack())) {
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                            return Status.RUNNING;
                        }
                    }
                    Slot residualIn = com.gtnhrts.execution.MachineCleanupHelper.findConflictingInputSlot(
                            slots.machineInputSlots, stage.consumedInputs, stage.requiredTools, slots.circuitSlot);
                    if (residualIn != null && com.gtnhrts.execution.MachineCleanupHelper.canPlayerReceive(slots, residualIn.getStack())) {
                        GtnhRtsMod.LOG.info("[MachineProcess] Clearing leftover input {}x {} from {} before next craft",
                                residualIn.getStack().stackSize, residualIn.getStack().getDisplayName(), station.displayName);
                        clicker.enqueueShiftClick(open, residualIn.slotNumber);
                        return Status.RUNNING;
                    }
                }

                // 1. Clear any conflicting residual fluid in the input tank before loading (even when new recipe takes no fluid!)
                ItemKey firstWantFluid = firstRemainingFluid();
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit && drainZeroAttempts < 3) {
                    String wantInName = firstWantFluid != null ? firstWantFluid.getFluidName() : null;
                    FluidSlotSyncHandler conflictIn = com.gtnhrts.execution.MachineCleanupHelper.findConflictingInputFluidTank(open, wantInName);
                    if (conflictIn != null && conflictIn.getValue() != null && conflictIn.getValue().amount > 0) {
                        FluidStack cur = conflictIn.getValue();
                        Slot emptyCell = findSafeEmptyContainer(slots, cur);
                        if (emptyCell != null) {
                            GtnhRtsMod.LOG.info("[MachineProcess] Clearing leftover input fluid {}L {} from {} before next craft",
                                    cur.amount, cur.getFluid().getName(), station.displayName);
                            beginFluidDrainClick(open, emptyCell, conflictIn, cur, drainZeroAttempts == 0);
                            return Status.RUNNING;
                        }
                    }
                } else if (firstWantFluid != null && drainZeroAttempts < 3) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        if (!fh.canFillSlot() || !fh.canDrainSlot()) continue;
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0
                                && !cur.getFluid().getName().equalsIgnoreCase(firstWantFluid.getFluidName())) {
                            Slot emptyCell = findSafeEmptyContainer(slots, cur);
                            if (emptyCell != null) {
                                beginFluidDrainClick(open, emptyCell, fh, cur, drainZeroAttempts == 0);
                                return Status.RUNNING;
                            }
                        }
                    }
                }
                // 1b. Clear any conflicting residual fluid in the output tank ONLY before starting a NEW fluid-producing stage
                //     (accurately detecting byproduct tank fluids like Hydrogen in Water + Empty Cell -> Oxygen Cell + Hydrogen!)
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit && drainZeroAttempts < 3) {
                    String wantTankFluid = getActualOutputTankFluid(stage.recipe);
                    int expectedTankFluidMb = getExpectedOutputTankFluidMb(stage.recipe, stage.batches);
                    if (wantTankFluid != null && expectedTankFluidMb > 0) {
                        FluidSlotSyncHandler conflictingOut = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (conflictingOut != null && conflictingOut.getValue() != null && conflictingOut.getValue().amount > 0) {
                            FluidStack curOut = conflictingOut.getValue();
                            boolean differentFluid = !curOut.getFluid().getName().equalsIgnoreCase(wantTankFluid);
                            boolean isByproductTankFluid = !stage.recipe.primaryOutput.isFluid()
                                    || !wantTankFluid.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
                            int tankCap = 32000;
                            try {
                                if (conflictingOut.getFluidTank() != null && conflictingOut.getFluidTank().getCapacity() > 0) {
                                    tankCap = conflictingOut.getFluidTank().getCapacity();
                                }
                            } catch (Throwable ignored) {}
                            boolean wouldOverflowByproduct = !differentFluid && isByproductTankFluid
                                    && (curOut.amount + expectedTankFluidMb > tankCap);
                            if (differentFluid || wouldOverflowByproduct) {
                                Slot emptyCell = findSafeEmptyContainer(slots, curOut);
                                if (emptyCell != null) {
                                    GtnhRtsMod.LOG.info("[MachineProcess] Clearing {} {}L {} from {} output tank (want={} +{}L, cap={}L)",
                                            differentFluid ? "conflicting" : "overflowing",
                                            curOut.amount, curOut.getFluid().getName(), station.displayName,
                                            wantTankFluid, expectedTankFluidMb, tankCap);
                                    beginFluidDrainClick(open, emptyCell, conflictingOut, curOut, drainZeroAttempts == 0);
                                    return Status.RUNNING;
                                }
                            }
                        }
                    }
                }

                // 2. Insert any required non-consumed mold/catalyst/lens/data-stick not already inside machine inputs or specialSlot
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    if (findLoadedCatalystSlot(slots, cat) != null) {
                        run.catalystsToLoad.remove(cat);
                        if (!run.catalystsLoaded.contains(cat)) run.catalystsLoaded.add(cat);
                        continue;
                    }
                    Slot src = findMatchingPlayerSlot(slots, cat);
                    Slot dst = findCatalystDestinationSlot(slots, cat, src != null ? src.getStack() : null);
                    if (src != null && dst != null) {
                        clicker.enqueueMoveExact(open, src, dst, 1);
                        run.catalystsToLoad.remove(cat);
                        if (!run.catalystsLoaded.contains(cat)) run.catalystsLoaded.add(cat);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }

                // 3. Insert exact consumed item inputs
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    int need = entry.getValue();
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    Slot src = findMatchingPlayerSlot(slots, key);
                    if (src == null || src.getStack() == null) {
                        if (missingInputSyncTicks < 6) {
                            missingInputSyncTicks++;
                            return Status.RUNNING;
                        }
                        if (mode == Mode.COLLECT_OR_TOPUP || (mode == Mode.LOAD_ONLY && loadedAnythingThisVisit)) {
                            // Top-up item will be fetched/loaded on next visit while machine runs
                            missingInputSyncTicks = 0;
                            break;
                        }
                        failureReason = "Missing input in inventory: " + need + "x " + key.displayName;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    missingInputSyncTicks = 0;
                    Slot dst = findFreeMachineInputSlot(slots, key, countOtherUnloadedItemTypes(slots, key));
                    if (dst == null) {
                        continue; // Input slot full for this item; still try loading other distinct inputs!
                    }
                    int dstSpace = dst.getHasStack()
                            ? (dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                            : src.getStack().getMaxStackSize();
                    int toMove = Math.min(need, Math.min(src.getStack().stackSize, Math.max(1, dstSpace)));
                    GtnhRtsMod.LOG.info("[MachineProcess] Loading {}x {} into {} (slot {} -> {})",
                            toMove, key.displayName, station.displayName, src.slotNumber, dst.slotNumber);
                    clicker.enqueueMoveExact(open, src, dst, toMove);
                    entry.setValue(need - toMove);
                    loadedAnythingThisVisit = true;
                    return Status.RUNNING;
                }

                // 4. Insert consumed fluid inputs via MUI2 FluidSlotSyncHandler with verified delta
                if (!fluidTankFullThisPass) {
                    for (Map.Entry<ItemKey, Integer> entry : run.remainingFluidsToLoad.entrySet()) {
                        int needMb = entry.getValue();
                        if (needMb <= 0) continue;
                        ItemKey fluidKey = entry.getKey();
                        FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                        if (tank == null) {
                            failureReason = "No compatible input fluid tank on " + station.displayName + " for " + fluidKey.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        // Only credit pre-existing tank fluid ONCE before we start pouring our own cells!
                        String fnLower = fluidKey.getFluidName().toLowerCase();
                        if (!run.loadedOnce && creditedInitialTankFluids.add(fnLower)) {
                            int alreadyInTank = FluidGuiHelper.getFluidAmountInTank(tank, fluidKey.getFluidName());
                            if (alreadyInTank >= needMb) {
                                entry.setValue(0);
                                continue;
                            }
                            if (alreadyInTank > 0) {
                                needMb -= alreadyInTank;
                                entry.setValue(needMb);
                            }
                        }
                        Slot cellSlot = FluidGuiHelper.findPlayerSlotWithFluid(slots, fluidKey.getFluidName(), needMb);
                        if (cellSlot == null || cellSlot.getStack() == null) {
                            if (mode == Mode.COLLECT_OR_TOPUP) {
                                break;
                            }
                            failureReason = "Missing fluid in inventory: " + needMb + "L " + fluidKey.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        int cellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        int stackCount = cellSlot.getStack().stackSize;
                        boolean batchAll = stackCount == 1 || (needMb >= cellMb * stackCount);
                        int burstClicks = batchAll ? 1 : Math.min(16, Math.min(stackCount, Math.max(1, (needMb + cellMb - 1) / cellMb)));
                        int estMb = batchAll ? cellMb * stackCount : cellMb * burstClicks;
                        GtnhRtsMod.LOG.info("[MachineProcess] Pouring up to {}L {} into {} (need {}L, batch={}, burst={})",
                                estMb, fluidKey.displayName, station.displayName, needMb, batchAll, burstClicks);
                        pendingFluidInputEntry = entry;
                        pendingFluidInputName = fluidKey.getFluidName();
                        pendingFluidInvBefore = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                        beginFluidSlotClick(open, cellSlot, tank, batchAll, burstClicks);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }
                fluidTankFullThisPass = false;

                // 5. For Vanilla Furnace: load enough burn ticks using ACTUAL GTNH burn times (zero >=100 clamp!)
                //    and stack across multiple fuel slots if deficit remains.
                if (station.type == StationType.VANILLA_FURNACE && slots.fuelSlot != null) {
                    int remainingItems = Math.max(1, stage.expectedOutputCount - run.collectedOutput);
                    int activeBurnTicks = (te instanceof TileEntityFurnace) ? ((TileEntityFurnace) te).furnaceBurnTime : 0;
                    ItemStack curFuel = slots.fuelSlot.getStack();
                    int loadedCount = (curFuel != null && curFuel.stackSize > 0) ? curFuel.stackSize : 0;
                    int loadedBurnPerItem = loadedCount > 0 ? TileEntityFurnace.getItemBurnTime(curFuel) : 0;
                    int deficitBurn = FurnaceFuelLogic.computeDeficitBurnTicks(
                            remainingItems, activeBurnTicks, loadedCount, loadedBurnPerItem);
                    if (deficitBurn > 0) {
                        Slot fuelSrc = findSafeFuelInPlayerSlots(mc, slots, curFuel);
                        if (fuelSrc != null) {
                            int burnPerItem = TileEntityFurnace.getItemBurnTime(fuelSrc.getStack());
                            int safeAvail = Math.min(fuelSrc.getStack().stackSize,
                                    availableUnprotectedCount(mc, fuelSrc.getStack()));
                            int maxFit = (curFuel == null)
                                    ? fuelSrc.getStack().getMaxStackSize()
                                    : Math.max(0, curFuel.getMaxStackSize() - curFuel.stackSize);
                            int moveCount = FurnaceFuelLogic.computeFuelItemsToLoad(
                                    deficitBurn, burnPerItem, safeAvail, maxFit);
                            if (moveCount > 0) {
                                clicker.enqueueMoveExact(open, fuelSrc, slots.fuelSlot, moveCount);
                                loadedAnythingThisVisit = true;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                run.loadedOnce = true;

                // PARALLEL LOAD-AND-LEAVE: close GUI immediately and let machine run asynchronously!
                if (mode == Mode.LOAD_ONLY) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (mode == Mode.COLLECT_OR_TOPUP && allowLeaveEarly) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                totalWaitTicks = 0;
                ticksSinceProgress = 0;
                phase = Phase.WAIT_AND_COLLECT;
                return Status.RUNNING;
            }

            case WAIT_AND_COLLECT: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = station.displayName + " GUI closed while waiting for processing";
                    return Status.FAILED;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                com.gtnhrts.baritone.api.BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                // 0b. Precision mold-pull guard for fluid-only catalyst machines (e.g. Fluid Solidifier):
                //     The exact tick (collected + outputs sitting in machine) >= expectedOutputCount, pull the Mold FIRST
                //     so the machine cannot start an extra unwanted batch on excess fluid in the input tank!
                if (mode == Mode.FULL && !run.catalystsLoaded.isEmpty() && !stage.recipe.primaryOutput.isFluid()) {
                    int outInMachine = 0;
                    for (Slot os : slots.machineOutputSlots) {
                        if (os.getHasStack() && ItemKeyAdapter.stackMatches(os.getStack(), stage.recipe.primaryOutput)) {
                            outInMachine += os.getStack().stackSize;
                        }
                    }
                    int invNow = countTargetInPlayerInv(mc);
                    int invDelta = Math.max(0, invNow - initialTargetCount);
                    int totalProducedNow = run.collectedOutput + Math.max(0, invDelta - visitCollected) + outInMachine;
                    if (totalProducedNow >= stage.expectedOutputCount) {
                        for (ItemKey cat : new ArrayList<>(run.catalystsLoaded)) {
                            Slot catSlot = findLoadedCatalystSlot(slots, cat);
                            if (catSlot != null && com.gtnhrts.execution.MachineCleanupHelper.canPlayerReceive(slots, catSlot.getStack())) {
                                GtnhRtsMod.LOG.info("[MachineProcess] Precision-pulling {} from {} at {}/{} to prevent excess fluid consumption",
                                        cat.displayName, station.displayName, totalProducedNow, stage.expectedOutputCount);
                                clicker.enqueueShiftClick(open, catSlot.slotNumber);
                                run.catalystsLoaded.remove(cat);
                                ticksSinceProgress = 0;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                // 1. Collect finished item outputs (if player inventory is completely full, close cleanly to offload!)
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (outSlot.getHasStack()) {
                        ItemStack outSt = outSlot.getStack();
                        Slot dst = findPlayerDestinationSlot(slots, outSt);
                        if (dst == null) {
                            GtnhRtsMod.LOG.info("[MachineProcess] Player inventory full while collecting {}x {} from {} -> closing to offload",
                                    outSt.stackSize, outSt.getDisplayName(), station.displayName);
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        if (outputShiftAttempts < 2) {
                            outputShiftAttempts++;
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                        } else {
                            clicker.enqueueMoveExact(open, outSlot, dst, outSt.stackSize);
                            outputShiftAttempts = 0;
                        }
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                }
                outputShiftAttempts = 0;

                // 2. Update cumulative collected count BEFORE draining fluids so we never over-drain once stage is complete
                int preInv = countTargetInPlayerInv(mc);
                int preDelta = Math.max(0, preInv - initialTargetCount);
                if (preDelta > visitCollected) {
                    run.collectedOutput += (preDelta - visitCollected);
                    visitCollected = preDelta;
                    ticksSinceProgress = 0;
                    run.emptyCollectVisits = 0;
                }
                if (run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                // 2b. Collect finished fluid outputs ONLY from dedicated output-only fluid tanks (never over-draining excess!)
                if (stage.recipe.producesFluid() && station.type == StationType.RAILCRAFT_COKE_OVEN) {
                    if (slots.fluidContainerOutSlot != null && slots.fluidContainerOutSlot.getHasStack()) {
                        clicker.enqueueShiftClick(open, slots.fluidContainerOutSlot.slotNumber);
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                    if (slots.fluidContainerInSlot != null && !slots.fluidContainerInSlot.getHasStack()) {
                        Slot emptyCell = findSafeEmptyContainer(slots, null);
                        if (emptyCell != null) {
                            clicker.enqueueMoveExact(open, emptyCell, slots.fluidContainerInSlot, 1);
                            collectSettleTicks = 4;
                            ticksSinceProgress = 0;
                            idleGraceTicks = 0;
                            return Status.RUNNING;
                        } else {
                            sawOutputFluidWaitingForCells = true;
                        }
                    }
                } else if (stage.recipe.producesFluid() && drainZeroAttempts < 3) {
                    String wantOutFluid = stage.recipe.primaryOutput.isFluid() ? stage.recipe.primaryOutput.getFluidName() : null;
                    FluidSlotSyncHandler outTank = wantOutFluid != null
                            ? FluidGuiHelper.findSingleblockOutputTankWith(open, wantOutFluid)
                            : null;
                    if (outTank == null) {
                        FluidSlotSyncHandler byTank = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (byTank != null && byTank.getValue() != null && byTank.getValue().amount >= 4000) {
                            outTank = byTank;
                        }
                    }
                    if (outTank != null) {
                        FluidStack curOut = outTank.getValue();
                        if (curOut != null && curOut.amount > 0) {
                            Slot emptyCell = findSafeEmptyContainer(slots, curOut);
                            if (emptyCell != null) {
                                int emptyStackSize = emptyCell.getStack().stackSize;
                                int cellCap = Math.max(1, ItemKeyAdapter.getContainerCapacity(emptyCell.getStack()));
                                int remNeedMb = stage.recipe.primaryOutput.isFluid()
                                        ? Math.max(0, stage.expectedOutputCount - run.collectedOutput)
                                        : curOut.amount;
                                // Only batch-drain full cursor stack if draining won't overshoot our needed fluid (fixes Fluid Heater 63kL Steam!)
                                boolean batchAll = (drainZeroAttempts == 0)
                                        && emptyStackSize > 1
                                        && Math.min(curOut.amount, (long) emptyStackSize * cellCap) <= (long) remNeedMb + cellCap;
                                int burstClicks = batchAll ? 1
                                        : Math.min(16, Math.min(emptyStackSize, Math.max(1, (Math.min(curOut.amount, remNeedMb) + cellCap - 1) / cellCap)));
                                GtnhRtsMod.LOG.info("[MachineProcess] Draining {}L {} from {} (need={}L, batch={}, burst={}, cell={}x{}, freeSlots={})",
                                        curOut.amount, curOut.getFluid().getName(), station.displayName, remNeedMb,
                                        batchAll, burstClicks, emptyCell.getStack().getDisplayName(), emptyStackSize,
                                        FluidGuiHelper.countFreePlayerSlots(slots));
                                beginFluidDrainClick(open, emptyCell, outTank, curOut, batchAll, burstClicks);
                                collectSettleTicks = 2;
                                ticksSinceProgress = 0;
                                idleGraceTicks = 0;
                                return Status.RUNNING;
                            } else {
                                // Machine already produced fluid in output tank, just waiting for empty Universal Fluid Cells!
                                sawOutputFluidWaitingForCells = true;
                            }
                        }
                    }
                }

                // Wait briefly after last extraction so player inventory counts sync
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }

                // 3. Update exact cumulative collected count
                int currentInv = countTargetInPlayerInv(mc);
                int visitDelta = Math.max(0, currentInv - initialTargetCount);
                if (visitDelta > visitCollected) {
                    run.collectedOutput += (visitDelta - visitCollected);
                    visitCollected = visitDelta;
                    ticksSinceProgress = 0;
                    run.emptyCollectVisits = 0;
                }
                if (run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                // 4. Top up remaining inputs if space freed up (including partial stack space < maxStackSize!)
                if (run.hasRemainingInputsToLoad() && !triedTopUpThisVisit
                        && (canInsertAnyRemainingSolid(slots) || hasRemainingFluids())) {
                    triedTopUpThisVisit = true;
                    fluidTankFullThisPass = false;
                    phase = Phase.INSERT_INPUTS;
                    return Status.RUNNING;
                }

                boolean active = isStationWorking(te);
                if (active) {
                    run.sawActive = true;
                    run.emptyCollectVisits = 0;
                    ticksSinceProgress = 0;
                } else {
                    ticksSinceProgress++;
                    // Bug #5: Mid-smelt furnace refuel if input slot 0 still holds unsmelted items but fuel burned out!
                    if (station.type == StationType.VANILLA_FURNACE && te instanceof TileEntityFurnace
                            && slots.fuelSlot != null) {
                        TileEntityFurnace fur = (TileEntityFurnace) te;
                        ItemStack inStack = fur.getStackInSlot(0);
                        ItemStack curFuel = slots.fuelSlot.getStack();
                        boolean hasSpace = curFuel == null || curFuel.stackSize < curFuel.getMaxStackSize();
                        if (!fur.isBurning() && inStack != null && inStack.stackSize > 0 && hasSpace
                                && findSafeFuelInPlayerSlots(mc, slots, curFuel) != null) {
                            phase = Phase.INSERT_INPUTS;
                            return Status.RUNNING;
                        }
                    }
                }

                // Self-heal Ghost Circuit if a machine was opened idle with mismatched or stale circuit
                // (normalizes raw 0 -> -1 so 0 never misfires AND stale #24 is cleared when requiredCircuit == -1!)
                int reqCirc = GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit);
                if (!active && station.type == StationType.GT_SINGLEBLOCK
                        && GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int curCirc = GtCircuitHelper.normalizeRequiredCircuit(
                            GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot));
                    if (curCirc != reqCirc && circuitAttempts < 4) {
                        if (circuitSettleTicks > 0) {
                            circuitSettleTicks--;
                            return Status.RUNNING;
                        }
                        circuitAttempts++;
                        GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, reqCirc);
                        circuitSettleTicks = 6;
                        idleGraceTicks = 0;
                        run.emptyCollectVisits = 0;
                        return Status.RUNNING;
                    }
                }

                // Async COLLECT_OR_TOPUP exit logic: don't block the player while the machine is still busy or when other work is ready!
                if (mode == Mode.COLLECT_OR_TOPUP) {
                    boolean slowMachine = station.isBronzeSteam()
                            || station.type == StationType.RAILCRAFT_COKE_OVEN
                            || station.machineId.contains("cokeoven")
                            || station.machineId.contains("coke_oven")
                            || station.machineId.contains("primitiveblast");
                    int maxInlineWait = slowMachine ? 120 : 60;
                    int maxEmptyVisits = slowMachine ? 8 : 4;
                    if (active) {
                        if (allowLeaveEarly) {
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        inlineWaitTicks++;
                        if (inlineWaitTicks >= maxInlineWait) {
                            phase = Phase.CLOSING;
                        }
                        return Status.RUNNING;
                    }
                    // If we already collected a full stack or topped up inputs and other machines need us -> leave immediately!
                    if (allowLeaveEarly && (visitCollected > 0 || loadedAnythingThisVisit)) {
                        run.emptyCollectVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    // Machine is not active right now: give 20 ticks grace in case it's between batches
                    idleGraceTicks++;
                    if (idleGraceTicks < 20) {
                        return Status.RUNNING;
                    }
                    if (visitCollected > 0 || loadedAnythingThisVisit || sawOutputFluidWaitingForCells) {
                        if (sawOutputFluidWaitingForCells) {
                            GtnhRtsMod.LOG.info("[MachineProcess] {} output tank has finished fluid; waiting for empty Universal Fluid Cells",
                                    station.displayName);
                        }
                        run.emptyCollectVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    run.emptyCollectVisits++;
                    // Bug #107: If a chanced-output recipe (<100%) has finished all loaded batches (input slots empty)
                    // and still fell short due to RNG, signal clean chancedShortfall instead of failing with 'stalled'!
                    if (stage.recipe.outputChance < 10000
                            && run.sawActive
                            && !run.hasRemainingInputsToLoad()
                            && !hasAnyNonCatalystInputInSlots(slots.machineInputSlots)
                            && run.emptyCollectVisits >= 1) {
                        run.chancedShortfall = true;
                        GtnhRtsMod.LOG.info("[MachineProcess] Chanced stage {} finished batches with {}/{} ({}%) -> requesting auto-retry/replan",
                                station.displayName, run.collectedOutput, stage.expectedOutputCount, stage.recipe.outputChance / 100.0);
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (run.emptyCollectVisits >= maxEmptyVisits) {
                        failureReason = station.displayName + " stalled (" + run.collectedOutput + "/"
                                + stage.expectedOutputCount + ", check EU/steam/cleanroom/fluid/circuit #"
                                + reqCirc + ")";
                        phase = Phase.RETRIEVE_AND_CLEANUP;
                        return Status.RUNNING;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // Legacy Mode.FULL wait loop
                if (run.hasRemainingInputsToLoad() && (canInsertAnyRemainingSolid(slots)
                        || (hasRemainingFluids() && totalWaitTicks % 20 == 0))) {
                    triedTopUpThisVisit = true;
                    fluidTankFullThisPass = false;
                    phase = Phase.INSERT_INPUTS;
                    return Status.RUNNING;
                }

                if (!active && stage.recipe.outputChance < 10000 && run.sawActive
                        && !run.hasRemainingInputsToLoad()
                        && !hasAnyNonCatalystInputInSlots(slots.machineInputSlots)
                        && ticksSinceProgress >= 40) {
                    run.chancedShortfall = true;
                    failureReason = "CHANCED_SHORTFALL[" + stage.recipe.primaryOutput.displayName
                            + " " + run.collectedOutput + "/" + stage.expectedOutputCount + "]";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                totalWaitTicks++;
                int dynamicWaitLimit = Math.max(RtsConfig.machineWaitTimeoutTicks,
                        stage.recipe.durationTicks * Math.max(1, stage.batches) + 1200);
                if (totalWaitTicks > dynamicWaitLimit) {
                    failureReason = "Timed out waiting for " + station.displayName + " (" + run.collectedOutput
                            + "/" + stage.expectedOutputCount + " produced)";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                if (ticksSinceProgress > RtsConfig.machineStallTimeoutTicks) {
                    failureReason = station.displayName + " stalled (check EU/steam, cleanroom, fluid, or circuit #"
                            + reqCirc + ")";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case RETRIEVE_AND_CLEANUP: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                com.gtnhrts.baritone.api.BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                // Retrieve inserted non-consumed molds/lenses/catalysts (from machineInputSlots OR specialSlot),
                // strictly verifying MachineCleanupHelper.canPlayerReceive BEFORE removing from run.catalystsLoaded!
                if (!run.catalystsLoaded.isEmpty()) {
                    for (int i = 0; i < run.catalystsLoaded.size(); i++) {
                        ItemKey cat = run.catalystsLoaded.get(i);
                        Slot foundSlot = findLoadedCatalystSlot(slots, cat);
                        if (foundSlot == null) {
                            run.catalystsLoaded.remove(i);
                            return Status.RUNNING;
                        }
                        if (com.gtnhrts.execution.MachineCleanupHelper.canPlayerReceive(slots, foundSlot.getStack())) {
                            run.catalystsLoaded.remove(i);
                            clicker.enqueueShiftClick(open, foundSlot.slotNumber);
                            return Status.RUNNING;
                        }
                    }
                    GtnhRtsMod.LOG.info("[MachineProcess] Player inventory full while retrieving catalyst(s) {} from {} — retaining in catalystsLoaded",
                            run.catalystsLoaded, station.displayName);
                }

                // Reclaim residual INPUT fluid, guaranteed extra OUTPUT fluids (Bug #119: e.g. 6000L Hydrogen from
                // Water -> Oxygen Cell + Hydrogen electrolysis!), and small <=4000L residual output fluids:
                if (cleanupDrainAttempts < 8 && drainZeroAttempts < 3) {
                    int invEmptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
                    FluidSlotSyncHandler leftover = FluidGuiHelper.findAnyNonEmptyInputTank(open);
                    boolean mustCollectExtraFluid = false;
                    if (leftover == null) {
                        FluidSlotSyncHandler outLeft = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (outLeft != null && outLeft.getValue() != null && outLeft.getValue().amount > 0) {
                            String outFn = outLeft.getValue().getFluid() != null ? outLeft.getValue().getFluid().getName() : "";
                            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : stage.recipe.extraOutputs) {
                                if (ex.item != null && ex.item.isFluid()
                                        && ex.item.getFluidName() != null
                                        && ex.item.getFluidName().equalsIgnoreCase(outFn)) {
                                    mustCollectExtraFluid = true;
                                    break;
                                }
                            }
                            if (mustCollectExtraFluid || outLeft.getValue().amount <= 4000) {
                                leftover = outLeft;
                            }
                        }
                    }
                    if (leftover != null && leftover.getValue() != null && leftover.getValue().amount > 0) {
                        FluidStack lf = leftover.getValue();
                        String fName = lf.getFluid() != null ? lf.getFluid().getName() : "";
                        boolean isRawAbundant = !mustCollectExtraFluid && ("water".equalsIgnoreCase(fName)
                                || "oil".equalsIgnoreCase(fName)
                                || "oil_heavy".equalsIgnoreCase(fName));
                        if (invEmptyCells >= 12 || (invEmptyCells >= 1 && !isRawAbundant)) {
                            Slot emptyCell = findSafeEmptyContainer(slots, lf);
                            // Bug #117: Never split a multi-cell stack when player inventory has 0 free slots!
                            boolean hasFreeInv = false;
                            for (Slot ps : slots.playerSlots) {
                                if (!ps.getHasStack()) { hasFreeInv = true; break; }
                            }
                            if (emptyCell != null && (hasFreeInv || emptyCell.getStack().stackSize == 1)) {
                                cleanupDrainAttempts++;
                                beginFluidDrainClick(open, emptyCell, leftover, lf, drainZeroAttempts == 0);
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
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
                if (initialTargetCount >= 0) {
                    int currentInv = countTargetInPlayerInv(mc);
                    int visitDelta = Math.max(0, currentInv - initialTargetCount);
                    if (visitDelta > visitCollected) {
                        run.collectedOutput += (visitDelta - visitCollected);
                        visitCollected = visitDelta;
                    }
                }
                if (mode == Mode.COLLECT_OR_TOPUP && !run.isComplete()
                        && (visitCollected > 0 || loadedAnythingThisVisit)) {
                    // Reset sawActive after partial collect / top-up so ActiveMachineRun doesn't rubberband-reopen 5 ticks later
                    run.sawActive = false;
                }
                if (mode == Mode.COLLECT_OR_TOPUP && visitCollected > 0 && !run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Partial collect from {} (+{}, total {}/{})",
                            station.displayName, visitCollected, run.collectedOutput, stage.expectedOutputCount);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private ItemKey firstRemainingFluid() {
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) return e.getKey();
        }
        return null;
    }

    private boolean hasAnyNonCatalystInputInSlots(List<Slot> inputSlots) {
        if (inputSlots == null) return false;
        for (Slot s : inputSlots) {
            if (s == null || !s.getHasStack()) continue;
            ItemStack st = s.getStack();
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k == null) continue;
            if (k.registryId != null && k.registryId.contains("integrated_circuit")) continue;
            boolean isCatalyst = false;
            for (ItemKey cat : run.catalystsLoaded) {
                if (cat != null && (cat.matches(k) || k.matches(cat))) {
                    isCatalyst = true;
                    break;
                }
            }
            if (!isCatalyst) return true;
        }
        return false;
    }

    private boolean hasRemainingFluids() {
        return firstRemainingFluid() != null;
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
                GtnhRtsMod.LOG.warn("[MachineProcess] Cursor stayed empty before clicking fluid slot on {}",
                        station.displayName);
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
                        GtnhRtsMod.LOG.info("[MachineProcess] Verified {}L {} poured (remaining {}L)",
                                actualPoured, pendingFluidInputName, rem);
                    } else {
                        fluidTankFullThisPass = true;
                        GtnhRtsMod.LOG.info("[MachineProcess] Input tank full for {} (0L poured)", pendingFluidInputName);
                    }
                    pendingFluidInputEntry = null;
                    pendingFluidInputName = null;
                }
                if (pendingDrainTank != null) {
                    int afterMb = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, pendingDrainFluidName);
                    int actualDrained = Math.max(0, pendingDrainBeforeMb - afterMb);
                    if (actualDrained > 0) {
                        drainZeroAttempts = 0;
                        GtnhRtsMod.LOG.info("[MachineProcess] Verified drained {}L {} from {} ({} -> {})",
                                actualDrained, pendingDrainFluidName, station.displayName, pendingDrainBeforeMb, afterMb);
                    } else {
                        drainZeroAttempts++;
                        ItemStack cur = mc.thePlayer.inventory.getItemStack();
                        GtnhRtsMod.LOG.warn("[MachineProcess] Fluid drain yielded 0L for {} on {} (attempt {}/3, batch={}, cursor={})",
                                pendingDrainFluidName, station.displayName, drainZeroAttempts, pendingFluidBatch,
                                cur != null ? (cur.getDisplayName() + "x" + cur.stackSize) : "null");
                    }
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
            }
            return true;
        }
        return false;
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

    private Slot findSafeEmptyContainer(ContainerSlotAdapter slots, FluidStack targetFluid) {
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        Slot partial = null;
        Slot exact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (!FluidGuiHelper.canContainerAcceptFluid(st, targetFluid)) continue;
            if (!FluidGuiHelper.hasInventoryRoomForDrainResult(slots, s, targetFluid)) continue;
            boolean reservedAsInput = false;
            for (Map.Entry<ItemKey, Integer> req : run.remainingItemsToLoad.entrySet()) {
                if (req.getValue() > 0 && ItemKeyAdapter.stackMatches(st, req.getKey())) {
                    reservedAsInput = true;
                    break;
                }
            }
            if (reservedAsInput) continue;
            if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                if (partial == null) partial = s;
            } else {
                if (exact1000 == null) exact1000 = s;
            }
        }
        return partial != null ? partial : exact1000;
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        ItemKey out = stage.recipe.primaryOutput;
        if (out.isFluid()) {
            return FluidGuiHelper.countFluidInPlayerInventory(mc, out.getFluidName());
        }
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, out)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private boolean isStationWorking(TileEntity te) {
        if (station.type == StationType.RAILCRAFT_COKE_OVEN && te != null) {
            return isRailcraftCokeOvenCooking(te);
        }
        if (te instanceof TileEntityFurnace) {
            return ((TileEntityFurnace) te).isBurning();
        }
        return GtMachineInspector.isMachineActive(te);
    }

    public static boolean isRailcraftCokeOvenCooking(TileEntity te) {
        if (te == null) return false;
        try {
            Object cooking = te.getClass().getMethod("isCooking").invoke(te);
            if (cooking instanceof Boolean) {
                return (Boolean) cooking;
            }
        } catch (Throwable ignored) {}
        try {
            Object ct = te.getClass().getMethod("getCookTime").invoke(te);
            if (ct instanceof Number) {
                return ((Number) ct).intValue() > 0;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean canInsertAnyRemainingSolid(ContainerSlotAdapter slots) {
        if (slots == null) return false;
        for (ItemKey cat : run.catalystsToLoad) {
            if (findLoadedCatalystSlot(slots, cat) != null) {
                return true;
            }
            Slot src = findMatchingPlayerSlot(slots, cat);
            if ((mode != Mode.FULL || src != null || !triedTopUpThisVisit)
                    && findCatalystDestinationSlot(slots, cat, src != null ? src.getStack() : null) != null) {
                return true;
            }
        }
        int emptyCount = countEmptySlots(slots.machineInputSlots);
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            int need = e.getValue();
            if (need <= 0) continue;
            ItemKey key = e.getKey();
            if (mode == Mode.FULL && findMatchingPlayerSlot(slots, key) == null && triedTopUpThisVisit) {
                continue;
            }
            boolean hasPartial = false;
            for (Slot s : slots.machineInputSlots) {
                ItemStack st = s.getStack();
                if (st != null && ItemKeyAdapter.stackMatches(st, key)
                        && InputTopUpLogic.hasPartialStackSpace(st.stackSize, st.getMaxStackSize())) {
                    hasPartial = true;
                    break;
                }
            }
            boolean alreadyPresent = containsInSlots(slots.machineInputSlots, key);
            int reserve = countOtherUnloadedItemTypes(slots, key);
            if (InputTopUpLogic.canInsertSolidInput(need, hasPartial, emptyCount, alreadyPresent, reserve)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findLoadedCatalystSlot(ContainerSlotAdapter slots, ItemKey cat) {
        if (slots == null || cat == null) return null;
        for (Slot inSlot : slots.machineInputSlots) {
            if (inSlot != null && inSlot.getHasStack() && ItemKeyAdapter.stackMatches(inSlot.getStack(), cat)) {
                return inSlot;
            }
        }
        if (slots.specialSlot != null && slots.specialSlot.getHasStack()
                && ItemKeyAdapter.stackMatches(slots.specialSlot.getStack(), cat)) {
            return slots.specialSlot;
        }
        return null;
    }

    private Slot findCatalystDestinationSlot(ContainerSlotAdapter slots, ItemKey cat, ItemStack srcStack) {
        if (slots == null || cat == null) return null;
        if (prefersSpecialSlotForCatalyst(cat) && canPlaceInSpecialSlot(slots.specialSlot, srcStack)) {
            return slots.specialSlot;
        }
        int unloadedConsumedTypes = countUnloadedConsumedItemTypes(slots);
        int reserve = slots.specialSlot != null ? unloadedConsumedTypes : 0;
        Slot inDst = findFreeMachineInputSlot(slots, cat, reserve);
        if (inDst != null && (srcStack == null || inDst.isItemValid(srcStack))) {
            return inDst;
        }
        if (canPlaceInSpecialSlot(slots.specialSlot, srcStack)) {
            return slots.specialSlot;
        }
        Slot fallbackIn = findFreeMachineInputSlot(slots, cat, 0);
        if (fallbackIn != null && (srcStack == null || fallbackIn.isItemValid(srcStack))) {
            return fallbackIn;
        }
        return null;
    }

    private static boolean prefersSpecialSlotForCatalyst(ItemKey cat) {
        if (cat == null) return false;
        String reg = cat.registryId != null ? cat.registryId.toLowerCase() : "";
        String disp = cat.displayName != null ? cat.displayName.toLowerCase() : "";
        if (reg.contains("gt.metaitem.01") && (cat.meta == 32707 || cat.meta == 32708)) {
            return true;
        }
        for (String tag : cat.oreTags) {
            if ("toolDataStick".equals(tag) || "toolDataOrb".equals(tag)) return true;
        }
        return disp.contains("data stick") || disp.contains("data orb") || disp.contains("闪存") || disp.contains("数据球");
    }

    private static boolean canPlaceInSpecialSlot(Slot specialSlot, ItemStack srcStack) {
        if (specialSlot == null || specialSlot.getHasStack()) return false;
        return srcStack == null || specialSlot.isItemValid(srcStack);
    }

    private int countUnloadedConsumedItemTypes(ContainerSlotAdapter slots) {
        int unloaded = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (!containsInSlots(slots.machineInputSlots, e.getKey())) {
                unloaded++;
            }
        }
        return unloaded;
    }

    private static int countEmptySlots(List<Slot> slots) {
        int empty = 0;
        for (Slot s : slots) {
            if (!s.getHasStack()) empty++;
        }
        return empty;
    }

    private static boolean containsInSlots(List<Slot> slots, ItemKey key) {
        for (Slot s : slots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findMatchingPlayerSlot(ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    private static Slot findPlayerDestinationSlot(ContainerSlotAdapter slots, ItemStack sample) {
        Slot empty = null;
        for (Slot s : slots.playerSlots) {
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

    private int countOtherUnloadedItemTypes(ContainerSlotAdapter slots, ItemKey currentKey) {
        int other = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (e.getKey().equals(currentKey)) continue;
            if (!containsInSlots(slots.machineInputSlots, e.getKey())) {
                other++;
            }
        }
        int inputCatalysts = 0;
        for (ItemKey cat : run.catalystsToLoad) {
            if (!prefersSpecialSlotForCatalyst(cat)) {
                inputCatalysts++;
            }
        }
        return other + inputCatalysts;
    }

    private static Slot findFreeMachineInputSlot(ContainerSlotAdapter slots, ItemKey key, int reserveEmptyForOtherTypes) {
        for (Slot s : slots.machineInputSlots) {
            ItemStack st = s.getStack();
            if (st != null && ItemKeyAdapter.stackMatches(st, key)
                    && InputTopUpLogic.hasPartialStackSpace(st.stackSize, st.getMaxStackSize())) {
                return s;
            }
        }
        boolean alreadyPresent = containsInSlots(slots.machineInputSlots, key);
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : slots.machineInputSlots) {
            if (!s.getHasStack()) {
                emptyCount++;
                if (firstEmpty == null) firstEmpty = s;
            }
        }
        if (firstEmpty == null) return null;
        // Never steal the last empty input slot(s) for a 2nd stack of an item already in the machine
        // when other distinct recipe inputs still need an empty slot!
        if (!InputTopUpLogic.canUseEmptyInputSlot(emptyCount, alreadyPresent, reserveEmptyForOtherTypes)) {
            return null;
        }
        return firstEmpty;
    }

    private Slot findSafeFuelInPlayerSlots(Minecraft mc, ContainerSlotAdapter slots) {
        return findSafeFuelInPlayerSlots(mc, slots, null);
    }

    private Slot findSafeFuelInPlayerSlots(Minecraft mc, ContainerSlotAdapter slots, ItemStack existingFuel) {
        if (existingFuel != null && existingFuel.stackSize >= existingFuel.getMaxStackSize()) {
            return null;
        }
        // Priority 1: Dedicated fuels (Coal, Charcoal, Coal Coke, Blaze Rod, Lava Bucket)
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !TileEntityFurnace.isItemFuel(st)) continue;
            if (existingFuel != null && !canStacksMerge(existingFuel, st)) continue;
            if (isDedicatedFuel(st) && availableUnprotectedCount(mc, st) > 0) {
                return s;
            }
        }
        // Priority 2: Plain bulk logs/planks ONLY (never burn ladders, tools, stairs, saplings, doors, shields, chests!)
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !TileEntityFurnace.isItemFuel(st)) continue;
            if (existingFuel != null && !canStacksMerge(existingFuel, st)) continue;
            if (isSafeFallbackWoodFuel(st) && availableUnprotectedCount(mc, st) > 0) {
                return s;
            }
        }
        return null;
    }

    private static boolean canStacksMerge(ItemStack a, ItemStack b) {
        return a != null && b != null && a.getItem() == b.getItem()
                && (!a.getHasSubtypes() || a.getItemDamage() == b.getItemDamage())
                && ItemStack.areItemStackTagsEqual(a, b);
    }

    public static boolean isSafeFurnaceFuelStack(ItemStack stack) {
        return stack != null && TileEntityFurnace.isItemFuel(stack)
                && (isDedicatedFuel(stack) || isSafeFallbackWoodFuel(stack));
    }

    private static boolean isSafeFallbackWoodFuel(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = String.valueOf(net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase();
        return "minecraft:log".equals(reg) || "minecraft:log2".equals(reg) || "minecraft:planks".equals(reg);
    }

    private int availableUnprotectedCount(Minecraft mc, ItemStack sample) {
        ItemKey key = ItemKeyAdapter.fromStack(sample);
        if (key == null) return 0;
        int total = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                total += st.stackSize;
            }
        }
        int reserved = 0;
        for (Map.Entry<ItemKey, Integer> e : protectedIngredients.entrySet()) {
            if (key.matches(e.getKey()) || e.getKey().matches(key)) {
                reserved += e.getValue();
            }
        }
        return Math.max(0, total - reserved);
    }

    private static boolean isDedicatedFuel(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc == null) return false;
        String lower = unloc.toLowerCase();
        return lower.contains("coal") || lower.contains("charcoal") || lower.contains("coke")
                || lower.contains("blaze") || lower.contains("lava");
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN) return walkAction.getStatusText();
        String verb = mode == Mode.LOAD_ONLY
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.loading", "Loading ")
                : (mode == Mode.COLLECT_OR_TOPUP
                        ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.collecting", "Collecting from ")
                        : com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.processing", "Processing in "));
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
        walkAction.cancel(mc);
        clicker.clear();
        pendingFluidTank = null;
        pendingFluidInputEntry = null;
        pendingFluidInputName = null;
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    /**
     * Returns the actual fluid name that enters a singleblock machine's fluid output tank for {@code recipe}.
     * Distinguishes cell-output recipes (e.g. Water + Empty Cell -> Oxygen Cell [item slot] + 2000L Hydrogen [fluid tank])
     * from direct fluid-output recipes (e.g. Salt -> Sodium + Chlorine [fluid tank]).
     */
    public static String getActualOutputTankFluid(com.gtnhrts.recipe.RecipeStep recipe) {
        if (recipe == null) return null;
        boolean consumesEmptyCell = false;
        for (com.gtnhrts.recipe.IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit || spec.nonConsumed) continue;
            for (ItemKey alt : spec.alternatives) {
                if (!alt.isFluid()) {
                    String id = alt.registryId.toLowerCase();
                    String dn = alt.displayName.toLowerCase();
                    if (id.contains("itemfluidcell") || (id.contains("gt.metaitem.01") && alt.meta == 32405)
                            || dn.contains("empty cell") || dn.contains("fluid cell")) {
                        consumesEmptyCell = true;
                        break;
                    }
                }
            }
            if (consumesEmptyCell) break;
        }
        if (consumesEmptyCell) {
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    return ex.item.getFluidName();
                }
            }
        }
        if (recipe.primaryOutput.isFluid()) {
            return recipe.primaryOutput.getFluidName();
        }
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex.item.isFluid() && ex.count > 0) {
                return ex.item.getFluidName();
            }
        }
        return null;
    }

    /** Returns the total millibuckets entering a singleblock's output fluid tank across {@code batches}. */
    public static int getExpectedOutputTankFluidMb(com.gtnhrts.recipe.RecipeStep recipe, int batches) {
        if (recipe == null || batches <= 0) return 0;
        String tankFluid = getActualOutputTankFluid(recipe);
        if (tankFluid == null) return 0;
        if (recipe.primaryOutput.isFluid() && tankFluid.equalsIgnoreCase(recipe.primaryOutput.getFluidName())) {
            return recipe.primaryOutputCount * batches;
        }
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex.item.isFluid() && tankFluid.equalsIgnoreCase(ex.item.getFluidName())) {
                return ex.count * batches;
            }
        }
        return 0;
    }
}
