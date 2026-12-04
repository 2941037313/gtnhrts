package com.gtnhrts.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.actions.CraftStationAction;
import com.gtnhrts.execution.actions.FluidDisposeAction;
import com.gtnhrts.execution.actions.IExecutionStep;
import com.gtnhrts.execution.actions.MachineProcessAction;
import com.gtnhrts.execution.actions.MultiblockProcessAction;
import com.gtnhrts.execution.actions.StorageDepositAction;
import com.gtnhrts.execution.actions.StorageFetchAction;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parallel asynchronous multi-machine RTS job orchestrator.
 *
 * <p>Instead of standing idle at one machine while it processes, this scheduler uses the exact
 * producer-consumer dependency DAG ({@link ProductionPlan.PlannedStage#dependsOn}) to:
 * <ol>
 *   <li>Load inputs into a machine / multiblock and immediately close its GUI ({@code LOAD_ONLY}),</li>
 *   <li>Walk straight to the next independent ready machine (EBF, LCR, Bender, Lathe, Macerator, Alloy Smelter, etc.)
 *       so up to {@value #MAX_CONCURRENT_MACHINES} machines run simultaneously in parallel,</li>
 *   <li>Monitor every running TileEntity live and swing back to collect outputs ({@code COLLECT_OR_TOPUP})
 *       the moment each machine finishes!</li>
 * </ol>
 */
public final class ProductionJob {
    public enum State {
        RUNNING,
        COMPLETED,
        FAILED,
        CANCELED
    }

    private static final int MAX_CONCURRENT_MACHINES = 32;
    /** Machine stages estimated longer than this many ticks are dispatched asynchronously (load-and-leave). */
    private static final int ASYNC_DISPATCH_THRESHOLD_TICKS = 15;
    /** Always preserve at least this many free inventory slots when batch pre-fetching from chests/AE2. */
    private static final int MIN_FREE_SLOTS_AFTER_PREFETCH = 6;

    private final ProductionPlan plan;
    private final boolean[] completedStages;
    private int completedCount;
    private final Map<Integer, ActiveMachineRun> runningStages = new LinkedHashMap<>();
    /** Async parallel multi-item Tinkers' Smeltery melts currently melting inside a Smeltery tank. */
    private final Map<Integer, ActiveSmelteryMelt> activeSmelteryMelts = new LinkedHashMap<>();
    private final Set<BlockPos3> fullDepositChests = new HashSet<>();

    private static final class ActiveSmelteryMelt {
        final ProductionPlan.PlannedStage stage;
        final BlockPos3 smelteryPos;
        final String fluidName;
        final int expectedPerItemMb;
        int itemsLoadedTotal;
        int currentWaveItems;
        int fluidBeforeWave;
        int totalLiquidBeforeWave;
        int lastObservedTotalLiquid;
        Map<String, Integer> fluidsSnapshotBefore = Collections.emptyMap();
        long waveStartTick;
        int noFuelTicks;
        boolean waveMelting;

        ActiveSmelteryMelt(ProductionPlan.PlannedStage stage, BlockPos3 smelteryPos, String fluidName) {
            this.stage = stage;
            this.smelteryPos = smelteryPos;
            this.fluidName = fluidName;
            this.expectedPerItemMb = Math.max(1, stage.recipe.primaryOutputCount);
        }
    }
    /** Tracks the last fluid placed into each singleblock station's output tank for fluid-tank affinity scheduling. */
    private final Map<BlockPos3, String> stationLastOutputFluid = new java.util.HashMap<>();
    /** Unneeded fluids that could not be disposed at a trash block (prevents infinite recycle loops). */
    private final Set<String> undisposableFluids = new HashSet<>();
    private long lastDepositZeroTick = -1000L;

    private IExecutionStep activeStep;
    private int activeStepStageIdx = -1;
    private boolean activeStepIsLoad;
    private boolean activeStepIsCollect;
    private BlockPos3 highlightedTarget;
    private long jobTick;
    private int idleZeroRunningTicks;
    private int idleFinishedRunningTicks;
    private boolean pauseNewDispatches;
    /** Bug #15: User explicitly paused via F6 / KEY_STOP_ALL (keeps running furnaces alive, resumes on next F6). */
    private boolean userPaused;
    /** Bug #15: Auto-suspended while waiting for furnace/machine smelting so player regains full control until ready. */
    private boolean furnaceSuspended;
    private boolean furnaceReadyNotified;
    private int furnaceWaitIdleTicks;
    private int consecutiveZeroFetchTicks;
    private BlockPos3 openCraftingStationPos;
    private State state = State.RUNNING;
    private String failureReason = "";

    /**
     * Pure-Java headless-testable state machine for Bug #15 (furnace suspend & completion reminder + F6 toggle).
     */
    public static final class FurnaceSuspendPolicy {
        public static final int MIN_SUSPEND_REMAINING_TICKS = 60;
        public static final int IDLE_WAIT_CONFIRM_TICKS = 5;

        private FurnaceSuspendPolicy() {}

        public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep,
                                                          boolean hasRunningFurnaceOrSmelter,
                                                          long maxRemainingTicks,
                                                          int idleWaitTicks) {
            return !hasActiveStep && hasRunningFurnaceOrSmelter
                    && maxRemainingTicks >= MIN_SUSPEND_REMAINING_TICKS
                    && idleWaitTicks >= IDLE_WAIT_CONFIRM_TICKS;
        }

        public static boolean isCookingComplete(boolean hasAnyStillWorking) {
            return !hasAnyStillWorking;
        }
    }

    public void setPauseNewDispatches(boolean pause) {
        this.pauseNewDispatches = pause;
    }

    public boolean isPauseNewDispatches() {
        return pauseNewDispatches;
    }

    /** True when the player paused via F6 or the job auto-suspended waiting for furnace smelting (Bug #15). */
    public boolean isPausedOrSuspended() {
        return state == State.RUNNING && (userPaused || furnaceSuspended);
    }

    public boolean isUserPaused() {
        return userPaused;
    }

    public boolean isFurnaceSuspended() {
        return furnaceSuspended;
    }

    public boolean isFurnaceReadyForResume() {
        return furnaceSuspended && furnaceReadyNotified;
    }

    /** Pauses active movement/GUI actions without discarding progress or in-flight furnaces (Bug #15). */
    public void pauseByUser(Minecraft mc) {
        if (state != State.RUNNING) return;
        userPaused = true;
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
        }
        closeOpenCraftingStationIfAny(mc);
        highlightedTarget = null;
        com.gtnhrts.baritone.BaritoneEngine.get().cancel();
    }

    /** Resumes from either F6 user-pause or furnace-smelting background suspend (Bug #15). */
    public void resumeFromPause() {
        userPaused = false;
        furnaceSuspended = false;
        furnaceReadyNotified = false;
        furnaceWaitIdleTicks = 0;
        consecutiveZeroFetchTicks = 0;
    }

    public ProductionJob(ProductionPlan plan) {
        this.plan = plan;
        this.completedStages = new boolean[plan.stages.size()];
        if (!plan.success) {
            this.state = State.FAILED;
            this.failureReason = plan.summary;
        } else if (plan.stages.isEmpty()) {
            this.state = State.COMPLETED;
        }
    }

    public ProductionPlan getPlan() {
        return plan;
    }

    /** Returns count of completed stages (for backwards compatibility with progress indicators). */
    public int getCurrentStageIndex() {
        return completedCount;
    }

    public int getCompletedStageCount() {
        return completedCount;
    }

    public int getRunningMachineCount() {
        return runningStages.size();
    }

    public List<ActiveMachineRun> getRunningRunsSnapshot() {
        return new ArrayList<>(runningStages.values());
    }

    public boolean isStageCompleted(int stageIdx) {
        return stageIdx >= 0 && stageIdx < completedStages.length && completedStages[stageIdx];
    }

    public boolean isStageRunning(int stageIdx) {
        return runningStages.containsKey(stageIdx) || activeSmelteryMelts.containsKey(stageIdx);
    }

    private int countCurrentlyMeltingItemsOn(BlockPos3 smelteryPos) {
        int sum = 0;
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos)) {
                sum += m.currentWaveItems;
            }
        }
        return sum;
    }

    public State getState() {
        return state;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public BlockPos3 getHighlightedTarget() {
        return highlightedTarget;
    }

    public String getCurrentStepText() {
        if (state == State.COMPLETED) {
            return RtsI18n.trf("gtnhrts.job.completed", "Completed: %dx %s", plan.targetCount, plan.target.displayName);
        }
        if (state == State.FAILED) {
            return RtsI18n.trf("gtnhrts.job.failed", "Failed: %s", failureReason);
        }
        if (state == State.CANCELED) {
            return RtsI18n.tr("gtnhrts.job.canceled", "Canceled");
        }
        if (activeStep != null) {
            return activeStep.getStatusText();
        }
        if (!runningStages.isEmpty()) {
            StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.job.parallel_prefix", "Parallel (%d running): ", runningStages.size()));
            int shown = 0;
            for (ActiveMachineRun r : runningStages.values()) {
                if (shown > 0) sb.append(", ");
                sb.append(r.stage.station != null ? r.stage.station.displayName : "#" + (r.stage.stageIndex + 1));
                if (++shown >= 3) break;
            }
            return sb.toString();
        }
        if (!activeSmelteryMelts.isEmpty()) {
            StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.job.smeltery_parallel", "Smeltery melting (%d in parallel): ", activeSmelteryMelts.size()));
            int shown = 0;
            for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
                if (shown > 0) sb.append(", ");
                sb.append(m.stage.recipe.primaryOutput.displayName);
                if (++shown >= 3) break;
            }
            return sb.toString();
        }
        return RtsI18n.tr("gtnhrts.job.dispatching", "Dispatching next stage...");
    }

    public void tick(Minecraft mc) {
        if (state != State.RUNNING) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        jobTick++;

        // Continuously observe live TileEntity active state for every asynchronously running machine & Smeltery melt
        for (ActiveMachineRun run : runningStages.values()) {
            run.updateActivity(mc);
        }
        if (!updateActiveSmelteryMelts(mc)) {
            return;
        }

        if (activeStep == null) {
            if (completedCount >= plan.stages.size()) {
                closeOpenCraftingStationIfAny(mc);
                highlightedTarget = null;
                state = State.COMPLETED;
                return;
            }
            // Bug #107: If a chanced stage fell short while waiting for sibling parallel stages, and all siblings are now done,
            // trigger clean deficit replanning now so every already-crafted parallel branch is preserved!
            if (runningStages.size() == 1 && activeSmelteryMelts.isEmpty()) {
                ActiveMachineRun only = runningStages.values().iterator().next();
                if (only != null && only.chancedShortfall && !only.isComplete()) {
                    triggerChancedDeficitReplan(only);
                    return;
                }
            }
            // Bug #15: When user-paused (F6) or auto-suspended waiting on a cooking furnace, keep lightweight
            // background monitoring alive WITHOUT moving, clicking, or locking the player's camera!
            if (userPaused || furnaceSuspended) {
                monitorSuspendedFurnaces(mc);
                return;
            }
            dispatchNextAction(mc);
            if (activeStep == null) {
                if (runningStages.isEmpty() && activeSmelteryMelts.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks++;
                    idleFinishedRunningTicks = 0;
                    furnaceWaitIdleTicks = 0;
                    if (idleZeroRunningTicks >= 60) {
                        diagnoseAndFailIdleStall(mc);
                    }
                } else if (!runningStages.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks = 0;
                    boolean anyStillWorking = false;
                    boolean anyFluidOutputStage = false;
                    boolean anyFurnaceOrSmelter = false;
                    long maxRemainingTicks = 0L;
                    for (ActiveMachineRun r : runningStages.values()) {
                        boolean working = r.isWorkingInWorld(mc) || r.isProductionLineRun();
                        if (working) {
                            anyStillWorking = true;
                        }
                        if (r.stage != null && r.stage.recipe.primaryOutput.isFluid()) {
                            anyFluidOutputStage = true;
                        }
                        if (r.stage != null && (r.stage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.SMELTING
                                || (r.assignedStation != null && r.assignedStation.type == StationType.VANILLA_FURNACE))) {
                            anyFurnaceOrSmelter = true;
                            long rem = r.estimateRemainingTicks(jobTick);
                            if (rem > maxRemainingTicks) maxRemainingTicks = rem;
                        }
                    }
                    // Bug #15: Auto-suspend when waiting purely on slow furnace smelting so player is free to play
                    // and gets notified to press [F6] once smelting completes!
                    if (anyFurnaceOrSmelter && anyStillWorking && !anyFluidOutputStage) {
                        furnaceWaitIdleTicks++;
                        if (FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(
                                false, true, maxRemainingTicks, furnaceWaitIdleTicks)) {
                            furnaceSuspended = true;
                            furnaceReadyNotified = false;
                            closeOpenCraftingStationIfAny(mc);
                            long secs = Math.max(1L, (maxRemainingTicks + 19L) / 20L);
                            String keyLbl = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
                            String msg = "熔炉烧制中（约 " + secs + " 秒），任务已挂起释放视角 · 烧好后提醒，按 [" + keyLbl + "] 可继续";
                            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice("熔炉挂起", "约 " + secs + " 秒 · 按[" + keyLbl + "]继续", "info");
                            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(msg);
                            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.AQUA + "[GTNH-RTS] " + msg);
                            return;
                        }
                    } else {
                        furnaceWaitIdleTicks = 0;
                    }
                    if (anyFluidOutputStage && !anyStillWorking && countTotalEmptyUniversalCells(mc) <= 0) {
                        idleFinishedRunningTicks++;
                        if (idleFinishedRunningTicks >= 300) {
                            closeOpenCraftingStationIfAny(mc);
                            failureReason = "Deadlocked with 0 empty fluid cells while " + runningStages.size()
                                    + " finished fluid stage(s) wait to drain (tip: add more Universal Fluid Cells or a Fluid Trash Can)";
                            GtnhRtsMod.LOG.error("[ParallelJob] ZERO-CELL DEADLOCK: {}", failureReason);
                            state = State.FAILED;
                        }
                    } else {
                        idleFinishedRunningTicks = 0;
                    }
                } else {
                    idleZeroRunningTicks = 0;
                    idleFinishedRunningTicks = 0;
                    furnaceWaitIdleTicks = 0;
                }
                // All pending stages depend on currently-running machines that are still actively processing
                return;
            }
            idleZeroRunningTicks = 0;
            idleFinishedRunningTicks = 0;
            furnaceWaitIdleTicks = 0;
        }

        IExecutionStep.Status st = activeStep.tick(mc);
        if (st == IExecutionStep.Status.DONE) {
            onActiveStepDone(mc);
        } else if (st == IExecutionStep.Status.FAILED) {
            failureReason = activeStep.getFailureReason();
            GtnhRtsMod.LOG.error("[ParallelJob] Active step FAILED (stageIdx={}): {}", activeStepStageIdx, failureReason);
            activeStep.cancel(mc);
            closeOpenCraftingStationIfAny(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
            highlightedTarget = null;
            state = State.FAILED;
        }
    }

    private boolean updateActiveSmelteryMelts(Minecraft mc) {
        if (activeSmelteryMelts.isEmpty()) return true;
        List<Integer> completedNow = null;
        for (Map.Entry<Integer, ActiveSmelteryMelt> entry : activeSmelteryMelts.entrySet()) {
            ActiveSmelteryMelt melt = entry.getValue();
            if (!melt.waveMelting) continue;
            TileEntity te = mc.theWorld.getTileEntity(melt.smelteryPos.x, melt.smelteryPos.y, melt.smelteryPos.z);
            if (te == null || !com.gtnhrts.tinkers.TinkersRecipeBridge.isValidSmeltery(te)) {
                failureReason = "Smeltery @" + melt.smelteryPos + " is no longer valid during melting";
                GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                state = State.FAILED;
                return false;
            }
            long elapsed = jobTick - melt.waveStartTick;
            int curFluid = com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFluidAmount(te, melt.fluidName);
            int curTotal = com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryTotalLiquid(te);
            int expectedDelta = melt.currentWaveItems * melt.expectedPerItemMb;

            boolean fluidReached = curFluid >= melt.fluidBeforeWave + expectedDelta;
            boolean hasUnmelted = com.gtnhrts.tinkers.TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
            boolean anyFluidChanged = (curFluid != melt.fluidBeforeWave)
                    || (curTotal != melt.totalLiquidBeforeWave)
                    || smelteryFluidMapChanged(te, melt.fluidsSnapshotBefore);

            if (elapsed >= 15 && (fluidReached || (!hasUnmelted && anyFluidChanged))) {
                melt.waveMelting = false;
                GtnhRtsMod.LOG.info("[SmelteryMelt] Async wave melted ({}x -> {} mB {}, total={} mB) [{}/{}]",
                        melt.currentWaveItems, curFluid, melt.fluidName, curTotal,
                        melt.itemsLoadedTotal, melt.stage.batches);
                if (melt.itemsLoadedTotal >= melt.stage.batches) {
                    if (completedNow == null) completedNow = new ArrayList<>(2);
                    completedNow.add(entry.getKey());
                }
                continue;
            }

            // Bug #87: Track per-tick liquid growth (NOT just totalLiquidBeforeWave!) plus live fuelAmount so
            // mid-wave lava exhaustion is caught immediately even after the first ingot already melted!
            boolean liquidGrewSinceLastTick = curTotal > melt.lastObservedTotalLiquid;
            if (liquidGrewSinceLastTick) {
                melt.lastObservedTotalLiquid = curTotal;
                melt.noFuelTicks = 0;
            } else if (hasUnmelted && (!com.gtnhrts.tinkers.TinkersRecipeBridge.isSmelteryActive(te)
                    || com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFuelAmount(te) <= 0)) {
                melt.noFuelTicks++;
                if (melt.noFuelTicks > 200) {
                    int fuel = com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFuelAmount(te);
                    failureReason = "Smeltery @" + melt.smelteryPos + " is not heating (fuel=" + fuel
                            + " mB; refill Lava in Seared Tank)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                    return false;
                }
            } else {
                melt.noFuelTicks = 0;
            }
            if (elapsed > 6000) {
                failureReason = "Timed out melting " + melt.stage.recipe.primaryOutput.displayName + " in Smeltery @" + melt.smelteryPos;
                GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                state = State.FAILED;
                return false;
            }
        }
        if (completedNow != null) {
            for (int idx : completedNow) {
                activeSmelteryMelts.remove(idx);
                markStageCompleted(idx);
            }
        }
        return true;
    }

    private static boolean smelteryFluidMapChanged(TileEntity te, Map<String, Integer> before) {
        Map<String, Integer> now = new LinkedHashMap<>();
        for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFluids(te)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                now.merge(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT), fs.amount, Integer::sum);
            }
        }
        return !now.equals(before);
    }

    private void onActiveStepDone(Minecraft mc) {
        IExecutionStep finished = activeStep;
        int idx = activeStepStageIdx;
        boolean wasLoad = activeStepIsLoad;
        boolean wasCollect = activeStepIsCollect;

        activeStep = null;
        activeStepStageIdx = -1;
        activeStepIsLoad = false;
        activeStepIsCollect = false;

        if (finished instanceof StorageFetchAction) {
            StorageFetchAction fetchDone = (StorageFetchAction) finished;
            if (fetchDone.getTotalFetchedCount() > 0) {
                fullDepositChests.remove(fetchDone.getChestPos());
                consecutiveZeroFetchTicks = 0;
            } else {
                consecutiveZeroFetchTicks++;
            }
            return; // Auxiliary chest trip complete; immediately resume dispatching
        }
        if (finished instanceof FluidDisposeAction) {
            FluidDisposeAction disp = (FluidDisposeAction) finished;
            if (disp.getEmptiedCount() <= 0) {
                undisposableFluids.add(disp.getFluidName().toLowerCase());
                GtnhRtsMod.LOG.info("[ParallelJob] Marking {} as non-disposable at Fluid Trash Can to avoid retry loops", disp.getFluidName());
            }
            return; // Recycled unneeded byproduct fluid cells back into empty Universal Fluid Cells!
        }
        if (finished instanceof StorageDepositAction) {
            StorageDepositAction dep = (StorageDepositAction) finished;
            if (dep.getDepositedCount() == 0) {
                // Bug #8: If deposit moved 0 items because EVERY inventory slot was protected (depositAttempts == 0),
                // pause deposits immediately instead of opening every single chest in the base in a loop!
                if (dep.getDepositAttempts() == 0) {
                    lastDepositZeroTick = jobTick;
                    GtnhRtsMod.LOG.info("[ParallelJob] Deposit to chest@{} had 0 depositable non-protected items -> pausing deposits",
                            dep.getChestPos());
                } else if (StationRegistry.get().getKnownFreeSlots(dep.getChestPos()) == 0
                        || countFreeMainInvSlots(mc) < 10) {
                    fullDepositChests.add(dep.getChestPos());
                    GtnhRtsMod.LOG.info("[ParallelJob] Marking chest@{} full/read-only for deposits (attempts={})",
                            dep.getChestPos(), dep.getDepositAttempts());
                } else {
                    lastDepositZeroTick = jobTick;
                    GtnhRtsMod.LOG.info("[ParallelJob] Deposit to chest@{} moved 0 items -> pausing deposits for 5s", dep.getChestPos());
                }
            }
            return;
        }

        if (finished instanceof com.gtnhrts.execution.actions.TinkersSmelteryAction) {
            com.gtnhrts.execution.actions.TinkersSmelteryAction sm =
                    (com.gtnhrts.execution.actions.TinkersSmelteryAction) finished;
            if (sm.isLoadWaveOnly() && sm.getBatchMeltSpecs() != null) {
                Map<String, Integer> snapBefore = new LinkedHashMap<>(sm.getFluidsSnapshotBeforeLoad());
                int totalBefore = sm.getTotalLiquidBeforeWave();
                for (com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec spec : sm.getBatchMeltSpecs()) {
                    if (spec.loadedThisVisit <= 0) continue;
                    int sIdx = spec.stage.stageIndex;
                    String fn = spec.stage.recipe.primaryOutput.getSmelteryFluidName();
                    ActiveSmelteryMelt melt = activeSmelteryMelts.computeIfAbsent(sIdx,
                            k -> new ActiveSmelteryMelt(spec.stage, sm.getSmelteryPos(), fn));
                    melt.itemsLoadedTotal = spec.alreadyLoaded + spec.loadedThisVisit;
                    melt.currentWaveItems = spec.loadedThisVisit;
                    melt.fluidBeforeWave = snapBefore.getOrDefault(fn != null ? fn.toLowerCase(java.util.Locale.ROOT) : "", 0);
                    melt.totalLiquidBeforeWave = totalBefore;
                    melt.lastObservedTotalLiquid = totalBefore;
                    melt.fluidsSnapshotBefore = snapBefore;
                    melt.waveStartTick = jobTick;
                    melt.noFuelTicks = 0;
                    melt.waveMelting = true;
                }
                return;
            }
        }

        if (finished instanceof CraftStationAction) {
            CraftStationAction cs = (CraftStationAction) finished;
            if (!cs.isKeepOpenOnDone() || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
                openCraftingStationPos = null;
            }
        }
        if (wasLoad) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.lastVisitTick = jobTick;
                if (run.isComplete()) {
                    markStageCompleted(idx);
                }
            }
        } else if (wasCollect) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.lastVisitTick = jobTick;
                if (run.isComplete()) {
                    markStageCompleted(idx);
                } else if (run.chancedShortfall) {
                    handleChancedShortfall(mc, run);
                    if (state == State.FAILED) return;
                }
            }
        } else if (idx >= 0) {
            // Inline CraftStationAction or Mode.FULL singleblock finished completely
            markStageCompleted(idx);
        }

        if (completedCount >= plan.stages.size()) {
            closeOpenCraftingStationIfAny(mc);
            highlightedTarget = null;
            state = State.COMPLETED;
        }
    }

    private void markStageCompleted(int idx) {
        runningStages.remove(idx);
        if (idx >= 0 && idx < completedStages.length && !completedStages[idx]) {
            completedStages[idx] = true;
            completedCount++;
            GtnhRtsMod.LOG.info("[ParallelJob] Completed stage {}/{}: {} ({} still running in parallel)",
                    completedCount, plan.stages.size(), plan.stages.get(idx), runningStages.size());
        }
    }

    /**
     * Bug #107: Two-tier recovery when a chanced-output stage finishes all loaded batches short of target due to RNG:
     * Tier 1 (fast local top-up): If inputs for extra retry batches already exist in inventory/storage, immediately queue
     * them into the SAME running machine without replanning or disturbing parallel stages.
     * Tier 2 (full deficit replan): If upstream crafting is needed, wait for any parallel sibling stages to finish first,
     * then emit {@code CHANCED_SHORTFALL[...]} so {@link TaskManager} replans ONLY the remaining deficit.
     */
    private void handleChancedShortfall(Minecraft mc, ActiveMachineRun run) {
        if (run == null || run.isComplete()) return;
        int missingOut = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
        int extraBatches = ProductionPlan.computeChancedRetryBatches(
                missingOut, run.stage.recipe.primaryOutputCount, run.stage.recipe.outputChance);
        if (run.chancedLocalRetries < 8) {
            Map<ItemKey, Integer> extraInputs = ProductionPlan.scaleStageInputsForBatches(run.stage, extraBatches);
            if (!extraInputs.isEmpty()) {
                Map<ItemKey, Integer> avail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
                boolean allAvailable = true;
                for (Map.Entry<ItemKey, Integer> req : extraInputs.entrySet()) {
                    if (countMatching(avail, req.getKey()) < req.getValue()) {
                        allAvailable = false;
                        break;
                    }
                }
                if (allAvailable) {
                    for (Map.Entry<ItemKey, Integer> req : extraInputs.entrySet()) {
                        if (req.getKey().isFluid()) {
                            run.remainingFluidsToLoad.merge(req.getKey(), req.getValue(), Integer::sum);
                        } else {
                            run.remainingItemsToLoad.merge(req.getKey(), req.getValue(), Integer::sum);
                        }
                    }
                    run.chancedShortfall = false;
                    run.emptyCollectVisits = 0;
                    run.sawActive = false;
                    run.chancedLocalRetries++;
                    GtnhRtsMod.LOG.info("[ParallelJob] Chanced local retry #{}: queuing {} extra batches for {} ({}/{})",
                            run.chancedLocalRetries, extraBatches, run.stage.recipe.primaryOutput.displayName,
                            run.collectedOutput, run.stage.expectedOutputCount);
                    TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.YELLOW + "[GTNH-RTS] 概率产出未凑齐 ("
                            + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                            + run.stage.recipe.primaryOutput.displayName + ")，自动原地补投 "
                            + extraBatches + " 批重试 (#" + run.chancedLocalRetries + ")");
                    return;
                }
            }
        }
        // Tier 2: Upstream intermediates needed (or local retries exceeded) -> trigger full deficit replan
        // once any sibling parallel stages finish so their outputs are preserved in inventory!
        if (runningStages.size() <= 1 && activeSmelteryMelts.isEmpty()) {
            triggerChancedDeficitReplan(run);
        } else {
            GtnhRtsMod.LOG.info("[ParallelJob] Chanced stage {} waiting for {} sibling parallel stage(s) before deficit replan",
                    run.shortLabel(), runningStages.size() - 1);
        }
    }

    private void triggerChancedDeficitReplan(ActiveMachineRun run) {
        failureReason = "CHANCED_SHORTFALL[" + run.stage.recipe.primaryOutput.displayName
                + " " + run.collectedOutput + "/" + run.stage.expectedOutputCount + "]";
        GtnhRtsMod.LOG.info("[ParallelJob] Requesting deficit replan due to chanced RNG shortfall: {}", failureReason);
        highlightedTarget = null;
        state = State.FAILED;
    }

    private void dispatchNextAction(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        int freeSlots = countFreeMainInvSlots(mc);

        // Priority -2 (Anti-Hot-Ingot / Anti-Scald Protection):
        // If player is NOT heat-protected and currently holds a hot ingot (e.g. Hot Kanthal/Titanium/Tungsten)
        // or molten/cryogenic fluid cell (e.g. Molten Tin cell), IMMEDIATELY load it into a ready Vacuum Freezer /
        // active top-up machine / hot-item consumer OR offload it to a safe chest!
        if (!HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)) {
            List<ItemKey> carriedHots = HotItemSafetyHelper.findAllHotItemsInInventory(mc);
            if (!carriedHots.isEmpty()) {
                for (ItemKey carriedHot : carriedHots) {
                    ActiveMachineRun hotTopUp = findRunningHotTopUpStage(carriedHot);
                    if (hotTopUp != null) {
                        GtnhRtsMod.LOG.info("[AntiScald] Immediately topping up hot {} into running {}",
                                carriedHot.displayName, hotTopUp.stage);
                        if (hotTopUp.isMultiblock()) {
                            MultiblockProcessAction mb = new MultiblockProcessAction(hotTopUp, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
                            startStep(mb, hotTopUp.stage.stageIndex, false, true, mb.getCurrentHighlightPos());
                        } else {
                            Map<ItemKey, Integer> prot = computeProtectedIngredients();
                            MachineProcessAction mp = new MachineProcessAction(hotTopUp, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, prot);
                            startStep(mp, hotTopUp.stage.stageIndex, false, true, mp.getStation().pos);
                        }
                        return;
                    }
                }
                for (ItemKey carriedHot : carriedHots) {
                    ProductionPlan.PlannedStage hotConsumer = findReadyHotConsumerStage(mc, feet, carriedHot);
                    if (hotConsumer != null) {
                        GtnhRtsMod.LOG.info("[AntiScald] Immediately handing off hot {} to {}",
                                carriedHot.displayName, hotConsumer);
                        launchPendingStage(mc, hotConsumer, feet);
                        return;
                    }
                }
                ItemKey firstHot = carriedHots.get(0);
                StorageDepositAction emergencyStash = createHotItemOffloadStep(mc);
                if (emergencyStash != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Offloading hot {} to safe chest@{}",
                            firstHot.displayName, emergencyStash.getChestPos());
                    startStep(emergencyStash, -1, false, false, emergencyStash.getChestPos());
                    return;
                }
                if (mc.thePlayer.getHealth() < mc.thePlayer.getMaxHealth() * 0.5F) {
                    failureReason = "防烫手保护触发：未穿隔热服携带高温物品 " + firstHot.displayName
                            + " 且无空闲真空冷冻机/安全箱，已紧急停止防止烧死！";
                    GtnhRtsMod.LOG.warn("[AntiScald] {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
        }

        // Priority -1: If UFC bootstrap is done AND empty Universal Fluid Cells are scarce (< 16) and a Fluid Trash Can exists,
        // recycle >=4 filled cells holding unneeded byproduct fluids (0 remaining plan demand, e.g. Hydrogen) back into empty UFCs!
        boolean ufcBootstrapDone = plan.fluidCellBootstrapStageIndex < 0
                || completedStages[plan.fluidCellBootstrapStageIndex];
        if (!pauseNewDispatches && ufcBootstrapDone && countTotalEmptyUniversalCells(mc) < 16) {
            IExecutionStep recycleStep = createUnneededFluidRecycleStep(mc, feet);
            if (recycleStep != null) {
                BlockPos3 hl = recycleStep instanceof FluidDisposeAction
                        ? ((FluidDisposeAction) recycleStep).getTargetPos()
                        : (recycleStep instanceof StorageFetchAction ? ((StorageFetchAction) recycleStep).getChestPos() : null);
                startStep(recycleStep, -1, false, false, hl);
                return;
            }
        }

        // Priority 0: ALWAYS kick off slow critical-path machines (e.g. Electrolyzer Oxygen, EBF, LCR, Autoclave),
        // UFC bootstrap, fluid-recycling consumers, and solid machines from tick 0!
        // Note: Slow fluid producers (criticalPath >= 600 ticks, e.g. Electrolyzing Water for Oxygen) are allowed to
        // start IMMEDIATELY into their 32,000L internal tank even while UFCs are still being crafted!
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES && freeSlots > 4) {
            int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
            ProductionPlan.PlannedStage readyMachine = pickBestReadyPendingStage(mc, feet, true);
            if (readyMachine != null) {
                boolean pureFluidProducer = readyMachine.recipe.producesFluid() && !stageConsumesFluid(readyMachine);
                int cpTicks = plan.getCriticalPathTicks(readyMachine.stageIndex);
                boolean allowedPreempt = !(totalEmptyUfc < 16 && pureFluidProducer && cpTicks < 600);
                boolean highPriorityStart = isHighPriorityParallelStage(readyMachine)
                        || isBootstrapStage(readyMachine)
                        || stageConsumesFluid(readyMachine)
                        || runningStages.size() < 28;
                if (allowedPreempt && highPriorityStart) {
                    launchPendingStage(mc, readyMachine, feet);
                    return;
                }
            }
        }

        // Priority 1: Collect from any running machine that has completely finished (or needs top-up), freeing the machine & unlocking downstream stages!
        ActiveMachineRun readyToCollect = pickBestReadyCollect(mc, feet);
        if (readyToCollect != null) {
            ProductionPlan.PlannedStage s = readyToCollect.stage;
            // Batch Fix #44 (Zero-Dwell Anti-Scald): Before draining/collecting a hot ingot or hot molten fluid
            // from a finished machine when the player lacks heat protection, pre-fetch ALL non-hot inputs/tools
            // needed by its downstream consumer stage FIRST so the hot item stays safely inside the machine
            // until the exact moment we are ready to load the consumer!
            if (!readyToCollect.hasRemainingInputsToLoad()
                    && HotItemSafetyHelper.stageProducesHotItem(s)
                    && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)) {
                IExecutionStep preHotFetch = createDownstreamNonHotPrepStep(mc, readyToCollect);
                if (preHotFetch != null) {
                    BlockPos3 hl = preHotFetch instanceof StorageFetchAction
                            ? ((StorageFetchAction) preHotFetch).getChestPos()
                            : (preHotFetch instanceof StorageDepositAction ? ((StorageDepositAction) preHotFetch).getChestPos() : null);
                    startStep(preHotFetch, -1, false, false, hl);
                    return;
                }
            }
            int minFreeForCollect = Math.max(4, estimateInputSlotsNeeded(mc, readyToCollect.getRemainingTopUpDeficits()) + 2);
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, s, readyToCollect.getRemainingTopUpDeficits(), minFreeForCollect);
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            StorageFetchAction topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
            if (topUpFetch != null) {
                startStep(topUpFetch, -1, false, false, topUpFetch.getChestPos());
                return;
            }
            boolean hasOtherWork = hasOtherWorkAvailable(mc, readyToCollect.stage.stageIndex);
            if (readyToCollect.isProductionLineRun()) {
                com.gtnhrts.execution.actions.ProductionLineAction pla =
                        new com.gtnhrts.execution.actions.ProductionLineAction(
                                readyToCollect, readyToCollect.boundLine,
                                com.gtnhrts.execution.actions.ProductionLineAction.Mode.COLLECT_OR_TOPUP);
                startStep(pla, s.stageIndex, false, true, pla.getCurrentHighlightPos());
            } else if (readyToCollect.isMultiblock()) {
                MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
                startStep(mb, s.stageIndex, false, true, mb.getCurrentHighlightPos());
            } else {
                Map<ItemKey, Integer> prot = computeProtectedIngredients();
                MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.COLLECT_OR_TOPUP, hasOtherWork, prot);
                startStep(mp, s.stageIndex, false, true, mp.getStation().pos);
            }
            return;
        }

        // Priority 1b: If an async multi-wave Smeltery melt finished its current wave and needs another wave loaded, load it now!
        if (!pauseNewDispatches && !activeSmelteryMelts.isEmpty()) {
            for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                if (!melt.waveMelting && melt.itemsLoadedTotal < melt.stage.batches) {
                    launchParallelSmelteryMelts(mc, melt.stage, melt.smelteryPos);
                    return;
                }
            }
        }

        // Priority 2: Dispatch ANY remaining ready pending stage (Crafting Station, extra machines, etc.) — never sit idle while work exists!
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES) {
            ProductionPlan.PlannedStage readyToStart = pickBestReadyPendingStage(mc, feet, false);
            if (readyToStart != null) {
                launchPendingStage(mc, readyToStart, feet);
                return;
            }
        }

        // Priority 3: All pending stages depend on currently-running machines/Smeltery melts -> highlight nearest active target
        ActiveMachineRun nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.assignedStation != null) {
                double d = r.assignedStation.pos.distSq(feet);
                if (d < bestDist) {
                    bestDist = d;
                    nearest = r;
                }
            }
        }
        if (nearest != null && nearest.assignedStation != null) {
            highlightedTarget = nearest.assignedStation.pos;
        } else if (!activeSmelteryMelts.isEmpty()) {
            highlightedTarget = activeSmelteryMelts.values().iterator().next().smelteryPos;
        } else {
            highlightedTarget = null;
        }
    }

    private void launchParallelSmelteryMelts(Minecraft mc, ProductionPlan.PlannedStage primary, BlockPos3 smelteryPos) {
        // Gather ALL ready TIC_SMELTERY_MELT stages for this same Smeltery so multiple different metals
        // (e.g. Iron + Copper + Zinc) load in ONE visit and melt simultaneously in parallel!
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        List<ProductionPlan.PlannedStage> batchStages = new ArrayList<>();
        Set<String> claimedFluids = new HashSet<>();
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos) && m.fluidName != null) {
                claimedFluids.add(m.fluidName.toLowerCase(java.util.Locale.ROOT));
            }
        }

        // Include primary first
        ActiveSmelteryMelt existingPrimary = activeSmelteryMelts.get(primary.stageIndex);
        if (existingPrimary == null || !existingPrimary.waveMelting) {
            batchStages.add(primary);
            String pf = primary.recipe.primaryOutput.getSmelteryFluidName();
            if (pf != null) claimedFluids.add(pf.toLowerCase(java.util.Locale.ROOT));
        }

        // Add any other ready melt stages targeting the same Smeltery with distinct fluids
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == primary.stageIndex || completedStages[i] || runningStages.containsKey(i)) continue;
            ActiveSmelteryMelt existing = activeSmelteryMelts.get(i);
            if (existing != null && existing.waveMelting) continue;
            ProductionPlan.PlannedStage cand = plan.stages.get(i);
            if (cand.recipe.kind != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT) continue;
            if (cand.station == null || !smelteryPos.equals(cand.station.pos)) continue;
            if (!areDependenciesComplete(cand)) continue;
            String cf = cand.recipe.primaryOutput.getSmelteryFluidName();
            if (cf != null && claimedFluids.contains(cf.toLowerCase(java.util.Locale.ROOT))) continue;
            if (existing == null && !hasInputsPhysicallyAvailable(totalAvail, cand)) continue;
            batchStages.add(cand);
            if (cf != null) claimedFluids.add(cf.toLowerCase(java.util.Locale.ROOT));
        }

        // Fetch combined missing solid items for ALL parallel melt stages in ONE chest trip!
        Map<ItemKey, Integer> combinedNeed = new LinkedHashMap<>();
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            int remainingBatches = Math.max(1, s.batches - alreadyLoaded);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey().isSmelteryFluid() || req.getValue() <= 0) continue;
                int perBatch = Math.max(1, req.getValue() / Math.max(1, s.batches));
                combinedNeed.merge(req.getKey(), perBatch * remainingBatches, Integer::sum);
            }
        }
        int neededFetchSlots = estimateInputSlotsNeeded(mc, combinedNeed);
        int minFree = Math.max(4, neededFetchSlots + 2);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, primary, combinedNeed, minFree);
        if (deposit != null) {
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : combinedNeed.entrySet()) {
            int have = countMatching(playerInv, e.getKey());
            if (have < e.getValue()) {
                deficits.put(e.getKey(), e.getValue() - have);
            }
        }
        StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, deficits, primary.stageIndex);
        if (fetch != null) {
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }

        List<com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec> specs = new ArrayList<>();
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            if (alreadyLoaded < s.batches) {
                specs.add(new com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec(s, alreadyLoaded));
            }
        }
        com.gtnhrts.execution.actions.TinkersSmelteryAction loader =
                com.gtnhrts.execution.actions.TinkersSmelteryAction.createParallelMeltLoader(primary, specs);
        startStep(loader, primary.stageIndex, true, false, smelteryPos);
    }

    private void launchPendingStage(Minecraft mc, ProductionPlan.PlannedStage readyToStart, BlockPos3 feet) {
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                && readyToStart.station != null) {
            launchParallelSmelteryMelts(mc, readyToStart, readyToStart.station.pos);
            return;
        }
        int neededFetchSlots = estimateInputSlotsNeeded(mc, readyToStart.consumedInputs);
        int minFree = Math.max(4, neededFetchSlots + 2);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, readyToStart, readyToStart.consumedInputs, minFree);
        if (deposit != null) {
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        StorageFetchAction fetch = createStorageFetchIfNeeded(mc, readyToStart);
        if (fetch != null) {
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }

        if (readyToStart.recipe.isTinkersRecipe()) {
            // Bug #9: Never walk to & open Part Builder / Stencil Table if a required material is still missing!
            Map<ItemKey, Integer> liveInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
            for (Map.Entry<ItemKey, Integer> req : readyToStart.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                int have = countMatching(liveInv, req.getKey());
                if (have < req.getValue()) {
                    closeOpenCraftingStationIfAny(mc);
                    failureReason = "Missing Part Builder material in inventory: " + req.getKey().displayName
                            + " (need " + req.getValue() + ", have " + have + ")";
                    GtnhRtsMod.LOG.warn("[ParallelJob] Aborting Tinkers stage before opening station: {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
            com.gtnhrts.execution.actions.TinkersCraftAction tic =
                    new com.gtnhrts.execution.actions.TinkersCraftAction(readyToStart);
            startStep(tic, readyToStart.stageIndex, false, false,
                    tic.getStation() != null ? tic.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.isTinkersSmelteryRecipe()) {
            com.gtnhrts.execution.actions.TinkersSmelteryAction sm =
                    new com.gtnhrts.execution.actions.TinkersSmelteryAction(readyToStart);
            startStep(sm, readyToStart.stageIndex, false, false, sm.getCurrentHighlightPos());
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CAULDRON_WASH) {
            com.gtnhrts.execution.actions.CauldronWashAction wash =
                    new com.gtnhrts.execution.actions.CauldronWashAction(readyToStart);
            startStep(wash, readyToStart.stageIndex, false, false,
                    wash.getStation() != null ? wash.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.WATER_FILL) {
            com.gtnhrts.execution.actions.WaterFillAction wf =
                    new com.gtnhrts.execution.actions.WaterFillAction(readyToStart);
            startStep(wf, readyToStart.stageIndex, false, false,
                    wf.getStation() != null ? wf.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CHISEL) {
            com.gtnhrts.execution.actions.ChiselCraftAction chisel =
                    new com.gtnhrts.execution.actions.ChiselCraftAction(readyToStart);
            startStep(chisel, readyToStart.stageIndex, false, false, null);
            return;
        }
        if (readyToStart.recipe.isProductionLineRecipe()) {
            String mid = readyToStart.recipe.machineId;
            com.gtnhrts.lines.ProductionLine line = null;
            for (com.gtnhrts.lines.ProductionLine cand : com.gtnhrts.lines.ProductionLineStore.get().getAllLines()) {
                if (cand.enabled && cand.virtualStationMachineId().equals(mid)) {
                    line = cand;
                    break;
                }
            }
            if (line == null) {
                failureReason = "Production line not found for " + mid;
                state = State.FAILED;
                return;
            }
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, readyToStart.station, jobTick);
            run.boundLine = line;
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching {} line '{}' ({}): {}",
                    line.mode, line.name, runningStages.size(), readyToStart);
            com.gtnhrts.execution.actions.ProductionLineAction pla =
                    new com.gtnhrts.execution.actions.ProductionLineAction(
                            run, line, com.gtnhrts.execution.actions.ProductionLineAction.Mode.LOAD_ONLY);
            startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            return;
        }
        if (!readyToStart.recipe.isMachineRecipe()) {
            boolean reuseOpen = openCraftingStationPos != null
                    && readyToStart.station != null
                    && openCraftingStationPos.equals(readyToStart.station.pos)
                    && HeadlessContainerHelper.getOpenServerContainer(mc) != null;
            boolean keepOpenNext = hasImmediateNextCraftAtSameStation(mc, readyToStart);
            CraftStationAction craft = new CraftStationAction(readyToStart, reuseOpen, keepOpenNext);
            if (!reuseOpen) {
                closeOpenCraftingStationIfAny(mc);
            }
            openCraftingStationPos = (keepOpenNext && readyToStart.station != null) ? readyToStart.station.pos : null;
            startStep(craft, readyToStart.stageIndex, false, false,
                    craft.getStation() != null ? craft.getStation().pos : null);
            return;
        }

        WorldStation assigned = findFreeCompatibleStation(readyToStart, feet);
        if (assigned == null) assigned = readyToStart.station;
        // Mode 1 (Single-Machine Explicit I/O Proxy): if assigned machine has an explicit proxy line bound,
        // ALWAYS route through its INPUT_PORT / OUTPUT_PORT + client-side VirtualMachineShadow!
        com.gtnhrts.lines.ProductionLine singleProxy = assigned != null
                ? com.gtnhrts.lines.ProductionLineStore.get().findSingleMachineProxy(assigned.pos)
                : null;
        if (singleProxy != null) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            run.boundLine = singleProxy;
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching SINGLE_MACHINE_PROXY '{}' on {}@{}: {}",
                    singleProxy.name, assigned.displayName, assigned.pos, readyToStart);
            com.gtnhrts.execution.actions.ProductionLineAction pla =
                    new com.gtnhrts.execution.actions.ProductionLineAction(
                            run, singleProxy, com.gtnhrts.execution.actions.ProductionLineAction.Mode.LOAD_ONLY);
            startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            return;
        }
        boolean isMultiblock = assigned != null && assigned.type == StationType.GT_MULTIBLOCK;
        boolean producesHotUnprotected = HotItemSafetyHelper.stageProducesHotItem(readyToStart)
                && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        boolean runAsync = isMultiblock
                || producesHotUnprotected
                || readyToStart.estimatedDurationTicks() > ASYNC_DISPATCH_THRESHOLD_TICKS
                || readyToStart.batches > 1
                || hasOtherWorkAvailable(mc, readyToStart.stageIndex);

        if (assigned != null && assigned.type == StationType.GT_SINGLEBLOCK) {
            String outTankFluid = MachineProcessAction.getActualOutputTankFluid(readyToStart.recipe);
            if (outTankFluid != null) {
                stationLastOutputFluid.put(assigned.pos, outTankFluid);
            }
        }

        if (runAsync) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching ASYNC ({} concurrent) on {}@{}: {}",
                    runningStages.size(), assigned != null ? assigned.displayName : "?",
                    assigned != null ? assigned.pos : "?", readyToStart);
            if (isMultiblock) {
                MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
                startStep(mb, readyToStart.stageIndex, true, false, mb.getCurrentHighlightPos());
            } else {
                Map<ItemKey, Integer> prot = computeProtectedIngredients();
                MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, prot);
                startStep(mp, readyToStart.stageIndex, true, false, mp.getStation().pos);
            }
        } else {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            Map<ItemKey, Integer> prot = computeProtectedIngredients();
            MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.FULL, false, prot);
            startStep(mp, readyToStart.stageIndex, false, false, mp.getStation().pos);
        }
    }

    private boolean isBootstrapStage(ProductionPlan.PlannedStage s) {
        return s != null && plan.fluidCellBootstrapStageIndex >= 0
                && s.stageIndex <= plan.fluidCellBootstrapStageIndex;
    }

    private boolean isHighPriorityParallelStage(ProductionPlan.PlannedStage s) {
        if (s == null || !s.recipe.isMachineRecipe()) return false;
        if (s.station != null && s.station.type == StationType.GT_MULTIBLOCK) return true;
        return s.estimatedDurationTicks() >= 160 || plan.getCriticalPathTicks(s.stageIndex) >= 400;
    }

    private ActiveMachineRun findRunningHotTopUpStage(ItemKey hotKey) {
        if (hotKey == null) return null;
        for (ActiveMachineRun run : runningStages.values()) {
            if (!run.hasRemainingInputsToLoad()) continue;
            for (Map.Entry<ItemKey, Integer> e : run.getRemainingTopUpDeficits().entrySet()) {
                if (e.getValue() > 0 && HotItemSafetyHelper.hotItemMatchesInput(hotKey, e.getKey())) {
                    return run;
                }
            }
        }
        return null;
    }

    private ProductionPlan.PlannedStage findReadyHotConsumerStage(Minecraft mc, BlockPos3 feet, ItemKey hotKey) {
        if (hotKey == null) return null;
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        ProductionPlan.PlannedStage best = null;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            boolean consumesThisHot = false;
            for (ItemKey in : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, in)) {
                    consumesThisHot = true;
                    break;
                }
            }
            if (!consumesThisHot) continue;
            if (!areDependenciesComplete(s)) continue;
            WorldStation free = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && free == null) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
            // Batch Fix #44: When unprotected, NEVER hand off a carried hot item to a consumer that STILL needs
            // to detour to storage/AE2 for non-hot inputs or tools — offload the hot item safely first!
            if (!heatProtected && !hasAllNonHotInputsInInventory(playerInv, s)) {
                continue;
            }
            if (best == null || HotItemSafetyHelper.isVacuumFreezerStage(s)) {
                best = s;
                if (HotItemSafetyHelper.isVacuumFreezerStage(s)) break;
            }
        }
        return best;
    }

    private boolean hasAllNonHotInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() <= 0 || e.getKey().isSmelteryFluid()) continue;
            if (HotItemSafetyHelper.isHotKey(e.getKey())) continue;
            if (countMatching(playerInv, e.getKey()) < e.getValue()) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && countMatching(playerInv, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    /**
     * Batch Fix #44: Before collecting a hot output from {@code hotProducer}, check if its immediate downstream
     * consumer stage still needs any non-hot inputs/tools from storage. If so, fetch (or make space for) those
     * non-hot inputs FIRST so the hot item stays inside the producer machine until craft-time!
     */
    private IExecutionStep createDownstreamNonHotPrepStep(Minecraft mc, ActiveMachineRun hotProducer) {
        if (hotProducer == null || hotProducer.stage == null) return null;
        int prodIdx = hotProducer.stage.stageIndex;
        ItemKey hotOut = hotProducer.stage.recipe.primaryOutput;
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage consumer = plan.stages.get(i);
            boolean consumesHot = consumer.dependsOn.contains(prodIdx);
            if (!consumesHot) {
                for (ItemKey in : consumer.consumedInputs.keySet()) {
                    if (HotItemSafetyHelper.hotItemMatchesInput(hotOut, in)) {
                        consumesHot = true;
                        break;
                    }
                }
            }
            if (!consumesHot) continue;
            // Only prep when all OTHER dependencies (other than hotProducer) are already complete
            boolean otherDepsDone = true;
            for (int dep : consumer.dependsOn) {
                if (dep != prodIdx && dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                    otherDepsDone = false;
                    break;
                }
            }
            if (!otherDepsDone) continue;
            Map<ItemKey, Integer> missingNonHot = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> e : consumer.consumedInputs.entrySet()) {
                ItemKey k = e.getKey();
                if (k == null || e.getValue() <= 0 || k.isSmelteryFluid() || HotItemSafetyHelper.isHotKey(k)) continue;
                int have = countMatching(playerInv, k);
                if (have < e.getValue() && countMatching(totalAvail, k) > have) {
                    missingNonHot.put(k, e.getValue() - have);
                }
            }
            for (ItemKey tool : consumer.requiredTools) {
                if (tool == null || HotItemSafetyHelper.isHotKey(tool)) continue;
                if (countMatching(playerInv, tool) < 1 && countMatching(totalAvail, tool) >= 1) {
                    missingNonHot.putIfAbsent(tool, 1);
                }
            }
            if (missingNonHot.isEmpty()) continue;
            int minFree = Math.max(4, estimateInputSlotsNeeded(mc, missingNonHot) + 2);
            StorageDepositAction dep = createStorageDepositIfNeeded(mc, consumer, missingNonHot, minFree);
            if (dep != null) {
                GtnhRtsMod.LOG.info("[AntiScald] Freeing slots to pre-fetch non-hot inputs for {} before collecting hot {}",
                        consumer, hotOut.displayName);
                return dep;
            }
            StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, missingNonHot, consumer.stageIndex);
            if (fetch != null) {
                GtnhRtsMod.LOG.info("[AntiScald] Pre-fetching {} non-hot input(s) for {} BEFORE draining/collecting hot {} from {}",
                        missingNonHot.size(), consumer, hotOut.displayName, hotProducer.stage);
                return fetch;
            }
        }
        return null;
    }

    private StorageDepositAction createHotItemOffloadStep(Minecraft mc) {
        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 bestChest = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        for (WorldStation s : storages) {
            if (fullDepositChests.contains(s.pos)) continue;
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(s.pos)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isRestrictedNonDepositTile(te)) continue;
                if (StationRegistry.get().getKnownFreeSlots(s.pos) == 0) continue;
            }
            double d = StationRegistry.effectiveStorageDistSq(s.pos, feet);
            if (d < bestDist) {
                bestDist = d;
                bestChest = s.pos;
            }
        }
        if (bestChest == null) return null;
        // Protect every non-hot item in inventory so StorageDepositAction ONLY deposits the hot ingots!
        Set<ItemKey> keepAllNonHot = new HashSet<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && !HotItemSafetyHelper.isHotItem(st)) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null) keepAllNonHot.add(k);
            }
        }
        return new StorageDepositAction(bestChest, keepAllNonHot, 36);
    }

    private void monitorSuspendedFurnaces(Minecraft mc) {
        if (!furnaceSuspended || furnaceReadyNotified || runningStages.isEmpty()) return;
        // Poll every 10 ticks (0.5s) to detect when cooking furnaces finish without locking player input
        if ((jobTick % 10L) != 0L) return;
        boolean anyStillWorking = false;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r == null) continue;
            if (r.isWorkingInWorld(mc) || r.isProductionLineRun()) {
                anyStillWorking = true;
                break;
            }
        }
        if (FurnaceSuspendPolicy.isCookingComplete(anyStillWorking)) {
            furnaceReadyNotified = true;
            String keyLbl = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
            String msg = "熔炉/机器已烧制完成！按 [" + keyLbl + "] 继续收集并完成任务";
            try {
                if (mc != null && mc.thePlayer != null) {
                    mc.thePlayer.playSound("random.orb", 0.55F, 1.25F);
                }
            } catch (Throwable ignored) {}
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice("烧制完成", "按 [" + keyLbl + "] 继续任务", "ok");
            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(msg);
            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
        }
    }

    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs) {
        if (reqs == null || reqs.isEmpty()) return 0;
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        int slots = 0;
        for (Map.Entry<ItemKey, Integer> e : reqs.entrySet()) {
            if (e.getKey().isSmelteryFluid()) continue;
            int deficit = e.getValue() - countMatching(inv, e.getKey());
            if (deficit <= 0) continue;
            int unit = e.getKey().isFluid() ? 1000 : 1;
            int items = (deficit + unit - 1) / unit;
            // Bug #8: Use REAL maxStackSize (e.g. 1 for water clay buckets, 16 for empty buckets, 64 for blocks)!
            int maxStack = e.getKey().isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(e.getKey()));
            slots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        return slots;
    }

    private void startStep(IExecutionStep step, int stageIdx, boolean isLoad, boolean isCollect, BlockPos3 highlight) {
        if (openCraftingStationPos != null) {
            boolean reusing = (step instanceof CraftStationAction)
                    && ((CraftStationAction) step).isReusingAlreadyOpen()
                    && ((CraftStationAction) step).getStation() != null
                    && openCraftingStationPos.equals(((CraftStationAction) step).getStation().pos);
            if (!reusing) {
                closeOpenCraftingStationIfAny(Minecraft.getMinecraft());
            }
        }
        this.activeStep = step;
        this.activeStepStageIdx = stageIdx;
        this.activeStepIsLoad = isLoad;
        this.activeStepIsCollect = isCollect;
        this.highlightedTarget = highlight;
    }

    private void closeOpenCraftingStationIfAny(Minecraft mc) {
        if (openCraftingStationPos != null) {
            openCraftingStationPos = null;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    private boolean hasImmediateNextCraftAtSameStation(Minecraft mc, ProductionPlan.PlannedStage current) {
        if (current == null || current.station == null) return false;
        Map<ItemKey, Integer> projectedInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        // Simulate outputs gained upon completing current stage
        if (current.recipe.primaryOutput != null && !current.recipe.primaryOutput.isFluid()) {
            projectedInv.merge(current.recipe.primaryOutput, current.expectedOutputCount, Integer::sum);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == current.stageIndex || completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage next = plan.stages.get(i);
            // Bug #11: Keep Crafting Station open across BOTH consecutive 3x3 AND 2x2 crafting stages!
            if (next.recipe.isMachineRecipe() || next.recipe.isTinkersRecipe()
                    || next.recipe.isTinkersSmelteryRecipe() || next.recipe.isProductionLineRecipe()
                    || !next.recipe.isCraftingRecipe()) {
                continue;
            }
            if (next.station == null || !current.station.pos.equals(next.station.pos)) continue;
            boolean depsOk = true;
            for (int dep : next.dependsOn) {
                if (dep != current.stageIndex && (dep < 0 || dep >= completedStages.length || !completedStages[dep])) {
                    depsOk = false;
                    break;
                }
            }
            if (!depsOk) continue;
            boolean invReady = true;
            for (Map.Entry<ItemKey, Integer> req : next.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                int extraFromCur = next.dependsOn.contains(current.stageIndex) ? 0 : 0;
                if (countMatching(projectedInv, req.getKey()) + extraFromCur < req.getValue()) {
                    invReady = false;
                    break;
                }
            }
            if (!invReady) continue;
            for (ItemKey tool : next.requiredTools) {
                if (tool != null && countMatching(projectedInv, tool) < 1) {
                    invReady = false;
                    break;
                }
            }
            if (invReady) return true;
        }
        return false;
    }

    private ActiveMachineRun pickBestReadyCollect(Minecraft mc, BlockPos3 feet) {
        boolean ufcPending = plan.fluidCellBootstrapStageIndex >= 0
                && !completedStages[plan.fluidCellBootstrapStageIndex];
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
        ActiveMachineRun best = null;
        double bestScore = Double.MAX_VALUE;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.chancedShortfall) continue;
            if (!run.isReadyForVisit(mc, jobTick)) continue;
            // Anti-scald gate: if this run produces a hot ingot and player lacks heat protection,
            // only collect when a downstream Vacuum Freezer OR non-drawer chest is free to receive it immediately!
            if (HotItemSafetyHelper.stageProducesHotItem(run.stage)
                    && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                    && !hasImmediateHotDestination(mc, feet, run.stage.recipe.primaryOutput)) {
                continue;
            }
            boolean needsTopUp = run.hasRemainingInputsToLoad();
            boolean producesFluid = run.stage.recipe.producesFluid();
            // Don't visit to drain fluid outputs if we have zero empty Universal Fluid Cells right now
            // (still allow top-up visits that pour fluid inputs and FREE cells!)
            if (producesFluid && !needsTopUp && (totalEmptyUfc <= 0 || (ufcPending && totalEmptyUfc < 2))) {
                continue;
            }
            boolean finished = !run.isWorkingInWorld(mc);
            double dist = run.assignedStation != null ? Math.sqrt(run.assignedStation.pos.distSq(feet)) : 0.0;
            boolean isBoot = isBootstrapStage(run.stage);

            // Banker's Algorithm for Universal Fluid Cells:
            // 1. UFC bootstrap stages (-1000)
            // 2. Top-up visits that load remaining inputs/fluids (-500)
            // 3. Solid-output stages (0 UFCs needed, immediately frees machine!) (-400)
            // 4. Partially-drained fluid stages that can COMPLETE within totalEmptyUfc (-350)
            // 5. Complete-able fluid stages that unblock a ready downstream consumer or busy station (-300)
            // 6. Other complete-able fluid stages (smallest cell requirement first!) (-150 + cells*5)
            // 7. Fluid stages needing MORE cells than totalEmptyUfc (+600 + cells*10 -> LAST resort so we never starve smaller/unblocking stages!)
            double score;
            if (isBoot) {
                score = -1000.0;
            } else if (needsTopUp) {
                score = -500.0;
            } else if (!producesFluid) {
                score = -400.0;
            } else {
                int remMb = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
                int cellsToFinish = (remMb + 999) / 1000;
                if (cellsToFinish <= totalEmptyUfc) {
                    if (run.collectedOutput > 0) {
                        score = -350.0 + cellsToFinish * 3.0;
                    } else if (wouldCompletionUnblockReadyConsumer(run.stage.stageIndex, run.assignedStation)) {
                        score = -300.0 + cellsToFinish * 4.0;
                    } else {
                        score = -150.0 + cellsToFinish * 5.0;
                    }
                } else {
                    score = 600.0 + cellsToFinish * 10.0;
                }
            }
            score += (finished ? 0.0 : 120.0) + dist;
            if (score < bestScore) {
                bestScore = score;
                best = run;
            }
        }
        return best;
    }

    private boolean hasImmediateHotDestination(Minecraft mc, BlockPos3 feet, ItemKey hotOutput) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (ItemKey k : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotOutput, k)) {
                    if (s.station == null || findFreeCompatibleStation(s, feet) != null) return true;
                }
            }
        }
        return createHotItemOffloadStep(mc) != null;
    }

    /**
     * Banker's helper: returns true if completing {@code stageIdx} (and freeing {@code freedStation})
     * immediately unblocks a downstream stage (especially a fluid consumer that will recycle empty UFCs!).
     */
    private boolean wouldCompletionUnblockReadyConsumer(int stageIdx, WorldStation freedStation) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            // Case 1: direct dependent whose OTHER dependencies are already complete
            if (s.dependsOn.contains(stageIdx)) {
                boolean allOthersDone = true;
                for (int dep : s.dependsOn) {
                    if (dep != stageIdx && dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                        allOthersDone = false;
                        break;
                    }
                }
                if (allOthersDone) {
                    return true;
                }
            }
            // Case 2: a fluid-consuming stage whose deps are ALL done and is waiting for freedStation (e.g. busy LCR / Distillery!)
            if (freedStation != null && stageConsumesFluid(s) && areDependenciesComplete(s)
                    && freedStation.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
                return true;
            }
        }
        return false;
    }

    private static boolean stageConsumesFluid(ProductionPlan.PlannedStage s) {
        if (s == null) return false;
        for (ItemKey k : s.consumedInputs.keySet()) {
            if (k.isFluid()) return true;
        }
        return false;
    }

    private static boolean stageConsumesSolidItem(ProductionPlan.PlannedStage s) {
        if (s == null) return false;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (!e.getKey().isFluid() && e.getValue() > 0) return true;
        }
        return false;
    }

    private static int countTotalEmptyUniversalCells(Minecraft mc) {
        int inInv = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
        int inChests = 0;
        for (Map<ItemKey, Integer> chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            inChests += countMatching(chest, ufc);
        }
        return inInv + inChests;
    }

    private ProductionPlan.PlannedStage pickBestReadyPendingStage(Minecraft mc, BlockPos3 feet, boolean machinesOnly) {
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
        boolean lowOnEmptyCells = totalEmptyUfc < 24;
        boolean veryLowOnEmptyCells = totalEmptyUfc < 16;

        // Bug #58: Refresh live Steam/EU power budget and sum currently-running machine power draw so
        // concurrent dispatches NEVER overdraw active Boilers or Generators and cause starvation restarts!
        com.gtnhrts.world.GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        if (!runningStages.isEmpty() && mc.theWorld != null) {
            powerBudget = com.gtnhrts.world.GtMachineInspector.inspectPowerBudget(
                    mc.theWorld, feet, com.gtnhrts.RtsConfig.stationScanRadius);
        }
        int runningSteamLt = 0;
        long runningEuT = 0L;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.assignedStation == null || run.stage == null) continue;
            runningSteamLt += com.gtnhrts.world.GtMachineInspector.estimateSteamDemandLt(run.assignedStation);
            int tierEu = run.stage.recipe.minTier > 0 ? (8 << (2 * Math.min(run.stage.recipe.minTier, 6))) : 0;
            runningEuT += com.gtnhrts.world.GtMachineInspector.estimateElectricDemandEuT(run.assignedStation, tierEu);
        }

        ProductionPlan.PlannedStage best = null;
        double bestScore = Double.MAX_VALUE;

        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (machinesOnly && !s.recipe.isMachineRecipe()) continue;
            if (!areDependenciesComplete(s)) continue;
            WorldStation freeStation = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && freeStation == null) continue;
            if (freeStation != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                int candSteamLt = com.gtnhrts.world.GtMachineInspector.estimateSteamDemandLt(freeStation);
                int candTierEu = s.recipe.minTier > 0 ? (8 << (2 * Math.min(s.recipe.minTier, 6))) : 0;
                long candEuT = com.gtnhrts.world.GtMachineInspector.estimateElectricDemandEuT(freeStation, candTierEu);
                if (!com.gtnhrts.world.GtMachineInspector.canDispatchWithinPowerBudget(
                        runningSteamLt, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        runningEuT, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)) {
                    continue;
                }
                if (candSteamLt > 0 && runningSteamLt > 0 && freeStation.type == StationType.GT_SINGLEBLOCK) {
                    int liveBuf = com.gtnhrts.world.GtMachineInspector.readLiveSteamBufferLt(mc.theWorld, freeStation.pos);
                    if (liveBuf >= 0 && liveBuf < 12000) {
                        continue;
                    }
                }
            }
            if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null) {
                TileEntity smTe = mc.theWorld.getTileEntity(s.station.pos.x, s.station.pos.y, s.station.pos.z);
                int cap = com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                if (countCurrentlyMeltingItemsOn(s.station.pos) >= cap) continue;
            }
            if (isAnyToolLocked(s.requiredTools)) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;

            boolean isBoot = isBootstrapStage(s);
            boolean isMb = freeStation != null && freeStation.type == StationType.GT_MULTIBLOCK;
            boolean isSmelteryMelt = s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT;
            boolean alreadyInHand = hasInputsPhysicallyAvailable(playerInv, s);
            boolean consumesFluid = stageConsumesFluid(s);
            boolean pureFluidProducer = s.recipe.producesFluid() && !consumesFluid;
            int estTicks = s.estimatedDurationTicks();
            int cpTicks = plan.getCriticalPathTicks(s.stageIndex);
            double dist = freeStation != null ? Math.sqrt(freeStation.pos.distSq(feet)) : 0.0;

            // Critical-Path-First Scoring (slow Electrolyzer Oxygen / EBF / Chemical Reactor start at t=0!):
            // 1. UFC bootstrap first (-1600)
            // 2. Critical-path + own-duration early-start bonus up to -1400 (beats fast in-hand tasks!)
            // 3. Multiblocks (-1000), fluid-recycling consumers when low on empty cells (-900, or -300 always),
            //    async Smeltery melts early (-450), inputs in hand (-220)
            double criticalPathBonus = Math.min(1400.0, cpTicks * 0.25 + estTicks * 0.35);
            double score = (isBoot ? -1600.0 : 0.0)
                    - criticalPathBonus
                    + (consumesFluid ? (lowOnEmptyCells ? -900.0 : -300.0) : 0.0)
                    + (veryLowOnEmptyCells && pureFluidProducer && cpTicks < 600 ? 250.0 : 0.0)
                    + (isMb ? -1000.0 : 0.0)
                    + (isSmelteryMelt ? -450.0 : 0.0)
                    + (alreadyInHand ? -220.0 : 0.0)
                    + i * 0.25
                    + dist * 1.2;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    /**
     * Dynamically finds ANY unoccupied compatible station in {@link StationRegistry} so multiple copies of
     * EBF, LCR, Bender, Wiremill, Alloy Smelter, Macerator, Cutting Machine, etc. all run concurrently in parallel!
     */
    private WorldStation findFreeCompatibleStation(ProductionPlan.PlannedStage s, BlockPos3 feet) {
        if (s == null || s.station == null) return null;
        if (!s.recipe.isMachineRecipe()) {
            return isStationOccupied(s.station.pos) ? null : s.station;
        }
        int fluidIn = 0;
        for (ItemKey k : s.consumedInputs.keySet()) {
            if (k.isFluid()) fluidIn++;
        }
        int fluidOut;
        if (s.recipe.actualFluidOutputSlots >= 0) {
            fluidOut = s.recipe.actualFluidOutputSlots;
        } else {
            fluidOut = s.recipe.primaryOutput.isFluid() ? 1 : 0;
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid()) fluidOut++;
            }
        }
        int itemIn = s.consumedInputs.size() - fluidIn + s.requiredTools.size();
        int itemOut = (!s.recipe.primaryOutput.isFluid() ? 1 : 0);
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
            if (!ex.item.isFluid()) itemOut++;
        }

        String wantTankFluid = MachineProcessAction.getActualOutputTankFluid(s.recipe);
        int maxCompatibleRank = s.station.getMachineSpeedRank();
        int topRankTotalCount = 0;
        for (WorldStation stAll : StationRegistry.get().getStations()) {
            if (!stAll.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) continue;
            if (!stAll.supportsCircuit(s.recipe.requiredCircuit)) continue;
            int r = stAll.getMachineSpeedRank();
            if (r > maxCompatibleRank) {
                maxCompatibleRank = r;
                topRankTotalCount = 1;
            } else if (r == maxCompatibleRank) {
                topRankTotalCount++;
            }
        }
        boolean retireLowerTiers = (topRankTotalCount >= com.gtnhrts.recipe.ProductionPlanner.ENOUGH_TOP_TIER_PEERS)
                || (maxCompatibleRank >= 100);
        int minAllowedRank = retireLowerTiers ? maxCompatibleRank : Math.min(s.station.getMachineSpeedRank(), 10);

        WorldStation best = null;
        double bestScore = Double.MAX_VALUE;
        for (WorldStation cand : StationRegistry.get().getStations()) {
            if (isStationOccupied(cand.pos)) continue;
            if (!cand.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
                continue;
            }
            if (!cand.supportsCircuit(s.recipe.requiredCircuit)) continue;
            // Always retire obsolete Vanilla Furnaces once powered machines exist, and retire lower tiers once >=4 top-tier peers exist!
            if (cand.getMachineSpeedRank() < minAllowedRank) continue;
            if (cand.type == StationType.GT_SINGLEBLOCK) {
                if (fluidIn > 1 || fluidOut > 1) continue;
            } else if (cand.type == StationType.GT_MULTIBLOCK) {
                if (fluidIn > cand.inputHatches.size() || fluidOut > cand.outputHatches.size()) continue;
                if (itemIn > 0 && cand.inputBuses.isEmpty()) continue;
                if (itemOut > 0 && cand.outputBuses.isEmpty()) continue;
            }
            boolean sameType = cand.type == s.station.type;
            boolean circuitMatch = s.recipe.requiredCircuit >= 0 && cand.configuredCircuit == s.recipe.requiredCircuit;
            double tankAffinity = 0.0;
            if (cand.type == StationType.GT_SINGLEBLOCK && wantTankFluid != null) {
                String prevFluid = stationLastOutputFluid.get(cand.pos);
                if (prevFluid == null || prevFluid.equalsIgnoreCase(wantTankFluid)) {
                    tankAffinity = -200.0;
                } else {
                    // Strongly avoid cross-contaminating a machine holding a different fluid (e.g. Hydrogen vs Chlorine)!
                    tankAffinity = 800.0;
                }
            }
            double dist = Math.sqrt(cand.pos.distSq(feet));
            // Strongly prefer higher-tier/faster stations whenever free, while letting idle lower-tier powered stations assist during upgrades!
            double score = -cand.getMachineSpeedRank() * 25.0
                    + (sameType ? 0.0 : 50.0)
                    + (circuitMatch ? -20.0 : 0.0)
                    + tankAffinity
                    - cand.tier * 5.0
                    + dist;
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private boolean hasOtherWorkAvailable(Minecraft mc, int excludeStageIdx) {
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.stage.stageIndex != excludeStageIdx && r.isReadyForVisit(mc, jobTick)) {
                return true;
            }
        }
        if (runningStages.size() < MAX_CONCURRENT_MACHINES) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            ProductionPlan.PlannedStage p = pickBestReadyPendingStage(mc, feet, false);
            return p != null && p.stageIndex != excludeStageIdx;
        }
        return false;
    }

    private boolean areDependenciesComplete(ProductionPlan.PlannedStage s) {
        for (int dep : s.dependsOn) {
            if (dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                return false;
            }
        }
        return true;
    }

    private boolean isStationOccupied(BlockPos3 pos) {
        if (pos == null) return false;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.assignedStation != null && pos.equals(r.assignedStation.pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean isAnyToolLocked(List<ItemKey> tools) {
        for (ItemKey t : tools) {
            for (ActiveMachineRun r : runningStages.values()) {
                if (r.locksTool(t)) return true;
            }
        }
        return false;
    }

    private static boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s) {
        // Tinkers' Smeltery alloys mix automatically the instant both molten metals enter the tank;
        // once the alloy fluid is already present in the Smeltery, allow the alloy verification stage immediately!
        if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                && countMatching(totalAvail, s.recipe.primaryOutput) >= s.expectedOutputCount) {
            return true;
        }
        for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
            if (req.getValue() <= 0) continue;
            if (countMatching(totalAvail, req.getKey()) < req.getValue()) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (countMatching(totalAvail, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    public void cancel(Minecraft mc) {
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
        }
        closeOpenCraftingStationIfAny(mc);
        runningStages.clear();
        activeSmelteryMelts.clear();
        highlightedTarget = null;
        if (state == State.RUNNING) {
            state = State.CANCELED;
        }
    }

    private StorageDepositAction createStorageDepositIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                              Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        int freeSlots = countFreeMainInvSlots(mc);
        if (freeSlots >= minFreeSlots) return null;
        if (jobTick - lastDepositZeroTick < 100L) return null;

        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<StationRegistry.StorageSelector.DepositCandidate> depositCandidates = new ArrayList<>();
        for (WorldStation s : storages) {
            if (fullDepositChests.contains(s.pos)) continue;
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(s.pos)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                // Skip restricted / single-item / pattern-only / AE2 ME Drive containers for generic overflow offloading!
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isRestrictedNonDepositTile(te)) {
                    continue;
                }
            }
            int knownFree = isWireless ? 9999 : StationRegistry.get().getKnownFreeSlots(s.pos);
            if (knownFree == 0) {
                fullDepositChests.add(s.pos);
                continue;
            }
            int estFree = knownFree > 0 ? knownFree : Math.max(1, 27 - (snap.containsKey(s.pos) ? snap.get(s.pos).size() : 0));
            depositCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, estFree));
        }
        int neededToFree = Math.max(4, minFreeSlots - freeSlots + 2);
        BlockPos3 bestChest = StationRegistry.StorageSelector.selectBestDeposit(depositCandidates, feet, neededToFree);
        if (bestChest == null) return null;

        // Batch Fix #41: Protect pre-fetched inputs for ALL upcoming stages whenever offloading junk/byproducts
        // alone frees enough slots! Prevents BatchPreFetch -> StorageDeposit -> BatchPreFetch ping-pong thrashing!
        Set<ItemKey> immediateKeep = new HashSet<>();
        if (keepInputs != null) immediateKeep.addAll(keepInputs.keySet());
        immediateKeep.addAll(stage.requiredTools);

        Set<ItemKey> allUpcomingKeep = new HashSet<>(immediateKeep);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : ps.consumedInputs.entrySet()) {
                if (e.getValue() > 0) allUpcomingKeep.add(e.getKey());
            }
            allUpcomingKeep.addAll(ps.requiredTools);
        }

        int junkSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            if (com.gtnhrts.compat.UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            if (ItemKeyAdapter.isEmptyFluidContainer(st) && ItemKeyAdapter.isPartialFluidContainer(st)) continue;
            boolean needed = false;
            for (ItemKey k : allUpcomingKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    needed = true;
                    break;
                }
            }
            if (!needed) junkSlots++;
        }

        if (freeSlots + junkSlots >= minFreeSlots) {
            int targetFree = Math.min(28, Math.max(minFreeSlots + 2, freeSlots + junkSlots));
            return new StorageDepositAction(bestChest, allUpcomingKeep, targetFree);
        }
        return new StorageDepositAction(bestChest, immediateKeep, Math.min(28, minFreeSlots + 2));
    }

    private static int countFreeMainInvSlots(Minecraft mc) {
        int freeSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) freeSlots++;
        }
        return freeSlots;
    }

    private StorageFetchAction createStorageFetchForCollect(Minecraft mc, ActiveMachineRun run) {
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : run.getRemainingTopUpDeficits().entrySet()) {
            int have = countMatching(inv, req.getKey());
            if (have < req.getValue()) {
                deficits.put(req.getKey(), req.getValue() - have);
            }
        }
        boolean needsResidualReclaimCell = false;
        for (Map.Entry<ItemKey, Integer> e : run.stage.consumedInputs.entrySet()) {
            if (e.getKey().isFluid() && e.getValue() > 0 && (e.getValue() % 1000 != 0)) {
                String fn = e.getKey().getFluidName();
                if (!"water".equalsIgnoreCase(fn) && !"oil".equalsIgnoreCase(fn) && !"oil_heavy".equalsIgnoreCase(fn)) {
                    needsResidualReclaimCell = true;
                    break;
                }
            }
        }
        if (run.stage.recipe.producesFluid() || needsResidualReclaimCell) {
            int emptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
            int remOut = Math.max(0, run.stage.expectedOutputCount - run.collectedOutput);
            int wantCells = run.stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(24, (remOut + 999) / 1000 + 1))
                    : 2;
            if (emptyCells < wantCells) {
                ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
                if (!StationRegistry.get().findStoragesContaining(ufc).isEmpty()) {
                    deficits.putIfAbsent(ufc, wantCells - emptyCells);
                }
            }
        }
        if (run.stage.station != null && run.stage.station.type == StationType.VANILLA_FURNACE
                && !run.isWorkingInWorld(mc)) {
            int remItems = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
            addVanillaFurnaceFuelDeficits(mc, deficits, run.stage.station, remItems);
        }
        return buildBatchFetchFromDeficits(mc, inv, deficits, run.stage.stageIndex);
    }

    private StorageFetchAction createStorageFetchIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage) {
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();

        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey().isSmelteryFluid()) continue;
            int have = countMatching(inv, req.getKey());
            if (have < req.getValue()) {
                deficits.put(req.getKey(), req.getValue() - have);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            if (countMatching(inv, tool) < 1) {
                deficits.putIfAbsent(tool, 1);
            }
        }

        // If stage produces or consumes fluid, ensure player carries empty fluid containers (for output draining & residual tank cleaning)
        boolean consumesFluid = false;
        for (ItemKey k : stage.consumedInputs.keySet()) {
            if (k.isFluid()) {
                consumesFluid = true;
                break;
            }
        }
        if (stage.recipe.producesFluid() || consumesFluid) {
            int emptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
            int wantCells = stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(20, (stage.expectedOutputCount + 999) / 1000))
                    : 2;
            if (emptyCells < wantCells) {
                ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
                if (!StationRegistry.get().findStoragesContaining(ufc).isEmpty()) {
                    deficits.putIfAbsent(ufc, wantCells - emptyCells);
                }
            }
        }

        // Bug #96a / User Preference: If dispatching a GT multiblock that needs maintenance, strictly prefer fetching a
        // reusable GT Maintenance Toolbox / IC2 Toolbox first, and only fall back to Duct Tape if no toolbox is stored!
        if (stage.station != null && stage.station.type == StationType.GT_MULTIBLOCK && mc.theWorld != null) {
            BlockPos3 maintPos = stage.station.getMaintenanceHatchPos();
            if (maintPos != null
                    && com.gtnhrts.world.GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, stage.station.pos, maintPos)
                    && com.gtnhrts.execution.actions.MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) < 0) {
                ItemKey gtToolbox = ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META, "GT Maintenance Toolbox");
                ItemKey ic2Toolbox = ItemKey.of("IC2:itemToolbox", ItemKey.WILDCARD_META, "IC2 Toolbox");
                ItemKey ductTape = ItemKey.of("gregtech:gt.metaitem.01", 32764, "Duct Tape");
                if (!StationRegistry.get().findStoragesContaining(gtToolbox).isEmpty()) {
                    deficits.putIfAbsent(gtToolbox, 1);
                } else if (!StationRegistry.get().findStoragesContaining(ic2Toolbox).isEmpty()) {
                    deficits.putIfAbsent(ic2Toolbox, 1);
                } else if (!StationRegistry.get().findStoragesContaining(ductTape).isEmpty()) {
                    deficits.putIfAbsent(ductTape, 1);
                }
            }
            // Bug #122: If multiblock work is disabled (red lamp, e.g. after swapping hatches/coils) and player's
            // Soft Mallet is packed inside the Toolbox or offloaded in storage, automatically fetch a Soft Mallet!
            if (com.gtnhrts.world.GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, stage.station.pos)
                    && com.gtnhrts.execution.actions.MultiblockProcessAction.findSoftMalletSlot(mc) < 0) {
                ItemKey softMallet = ItemKey.of("gregtech:gt.metatool.01", 14, "Soft Mallet");
                if (!StationRegistry.get().findStoragesContaining(softMallet).isEmpty()) {
                    deficits.putIfAbsent(softMallet, 1);
                }
            }
        }

        // Bug #86: Cauldron Washing needs a Water Bucket (or empty Bucket to refill from nearby Tank/Water) when Cauldron is low/empty!
        if (stage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CAULDRON_WASH
                && stage.station != null && mc.theWorld != null) {
            int waterLvl = mc.theWorld.getBlockMetadata(stage.station.pos.x, stage.station.pos.y, stage.station.pos.z);
            if ((waterLvl <= 0 || stage.batches > waterLvl)
                    && !com.gtnhrts.execution.actions.CauldronWashAction.hasAnyBucketInInv(mc)) {
                ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
                ItemKey clayWaterBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "Clay Water Bucket");
                ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
                ItemKey emptyClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
                if (!StationRegistry.get().findStoragesContaining(waterBucket).isEmpty()) {
                    deficits.putIfAbsent(waterBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(clayWaterBucket).isEmpty()) {
                    deficits.putIfAbsent(clayWaterBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(emptyBucket).isEmpty()) {
                    deficits.putIfAbsent(emptyBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(emptyClayBucket).isEmpty()) {
                    deficits.putIfAbsent(emptyClayBucket, 1);
                }
            }
        }

        // Vanilla Furnace fuel (Coal Coke / Coal / Blaze Rod -> Logs -> Planks with exact GTNH burn math!)
        if (stage.station != null && stage.station.type == StationType.VANILLA_FURNACE) {
            addVanillaFurnaceFuelDeficits(mc, deficits, stage.station, stage.batches);
        }

        return buildBatchFetchFromDeficits(mc, inv, deficits, stage.stageIndex);
    }

    private void addVanillaFurnaceFuelDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                               WorldStation furnaceStation, int remainingSmelts) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || furnaceStation == null || remainingSmelts <= 0) {
            return;
        }
        int activeBurnTicks = 0;
        int loadedCount = 0;
        int loadedBurnPerItem = 0;
        TileEntity te = mc.theWorld.getTileEntity(furnaceStation.pos.x, furnaceStation.pos.y, furnaceStation.pos.z);
        if (te instanceof TileEntityFurnace) {
            TileEntityFurnace fur = (TileEntityFurnace) te;
            activeBurnTicks = fur.furnaceBurnTime;
            ItemStack slot1 = fur.getStackInSlot(1);
            if (slot1 != null && slot1.stackSize > 0) {
                loadedCount = slot1.stackSize;
                loadedBurnPerItem = TileEntityFurnace.getItemBurnTime(slot1);
            }
        }
        int deficitBurn = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(
                remainingSmelts, activeBurnTicks, loadedCount, loadedBurnPerItem);
        if (deficitBurn <= 0) {
            return;
        }
        Map<ItemKey, Integer> prot = computeProtectedIngredients();
        int carriedBurn = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || !TileEntityFurnace.isItemFuel(st)) continue;
            if (!MachineProcessAction.isSafeFurnaceFuelStack(st)) continue;
            int burn = TileEntityFurnace.getItemBurnTime(st);
            if (burn <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            int reserved = 0;
            if (k != null) {
                for (Map.Entry<ItemKey, Integer> e : prot.entrySet()) {
                    if (k.matches(e.getKey()) || e.getKey().matches(k)) {
                        reserved += e.getValue();
                    }
                }
            }
            int freeCount = Math.max(0, st.stackSize - reserved);
            carriedBurn += freeCount * burn;
        }
        int remBurn = Math.max(0, deficitBurn - carriedBurn);
        if (remBurn <= 0) {
            return;
        }
        ItemKey[] candidates = new ItemKey[]{
                ItemKey.of("Railcraft:fuel.coke", 0, "Coal Coke"),
                ItemKey.of("gregtech:gt.metaitem.01", 32539, "Coal Coke"),
                ItemKey.of("minecraft:coal", ItemKey.WILDCARD_META, "Coal"),
                ItemKey.of("minecraft:blaze_rod", 0, "Blaze Rod"),
                ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:log2", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Planks")
        };
        int[] fallbackBurn = new int[]{3200, 3200, 1600, 2400, 300, 300, 75};
        Map<ItemKey, Integer> invStock = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> storageStock = new LinkedHashMap<>();
        for (Map<ItemKey, Integer> chestMap : StationRegistry.get().getStorageContentsSnapshot().values()) {
            if (chestMap == null) continue;
            for (Map.Entry<ItemKey, Integer> ce : chestMap.entrySet()) {
                if (ce.getKey() != null && ce.getValue() != null && ce.getValue() > 0) {
                    storageStock.merge(ce.getKey(), ce.getValue(), Integer::sum);
                }
            }
        }
        for (int i = 0; i < candidates.length && remBurn > 0; i++) {
            ItemKey key = candidates[i];
            int stored = countMatching(storageStock, key);
            if (stored <= 0) continue;
            int reservedInv = 0;
            for (Map.Entry<ItemKey, Integer> e : prot.entrySet()) {
                if (key.matches(e.getKey()) || e.getKey().matches(key)) {
                    reservedInv += e.getValue();
                }
            }
            int availStored = Math.max(0, stored - Math.max(0, reservedInv - countMatching(invStock, key)));
            if (availStored <= 0) continue;
            int burnPer = fallbackBurn[i];
            ItemStack sample = ItemKeyAdapter.toStack(key);
            if (sample != null) {
                if (sample.getItemDamage() == ItemKey.WILDCARD_META) {
                    sample = new ItemStack(sample.getItem(), 1, 0);
                }
                int liveBurn = TileEntityFurnace.getItemBurnTime(sample);
                if (liveBurn > 0) burnPer = liveBurn;
            }
            int needCount = Math.min(availStored, (remBurn + burnPer - 1) / burnPer);
            if (needCount > 0) {
                deficits.merge(key, needCount, Integer::sum);
                remBurn = Math.max(0, remBurn - needCount * burnPer);
            }
        }
    }

    /**
     * Smart Single-Trip Chest Batch Pre-Fetcher:
     * picks the chest covering the most required items for the current stage, then piggybacks raw inputs &amp; tools
     * needed by other ready/upcoming stages stored in that SAME chest so the player sweeps everything in ONE trip
     * while keeping at least {@value #MIN_FREE_SLOTS_AFTER_PREFETCH} free inventory slots!
     */
    private StorageFetchAction buildBatchFetchFromDeficits(Minecraft mc, Map<ItemKey, Integer> inv,
                                                           Map<ItemKey, Integer> mandatoryDeficits,
                                                           int primaryStageIdx) {
        if (mandatoryDeficits.isEmpty()) return null;

        // Batch Fix #44 (Zero-Dwell Anti-Scald): When the player lacks heat protection, NEVER fetch hot items or
        // molten fluid cells in the same trip as non-hot inputs — fetch ALL non-hot inputs FIRST, and ONLY withdraw
        // hot items on the final step immediately before loading the machine!
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        mandatoryDeficits = HotItemSafetyHelper.filterDeferredHotDeficits(mandatoryDeficits, heatProtected);
        boolean fetchingHotFinalStep = !heatProtected && HotItemSafetyHelper.containsAnyHotKey(mandatoryDeficits);

        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = StationRegistry.get().getStorageContentsSnapshot();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        // 1. Choose the nearest storage container relative to the player's LIVE feet (AE2 Wireless = dist 0),
        //    only breaking tight local-rack ties (<= 3 blocks) by more mandatory/upcoming matches in one open!
        Set<ItemKey> allUpcomingKeys = new HashSet<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            for (Map.Entry<ItemKey, Integer> r : plan.stages.get(i).consumedInputs.entrySet()) {
                if (r.getValue() > 0 && !r.getKey().isSmelteryFluid() && countMatching(inv, r.getKey()) < r.getValue()) {
                    allUpcomingKeys.add(r.getKey());
                }
            }
        }
        BlockPos3 chosenChest = StationRegistry.get().findBestStorageForBatch(mandatoryDeficits, allUpcomingKeys, feet);
        if (chosenChest == null) return null;

        Map<ItemKey, Integer> chestStock = chestSnap.get(chosenChest);
        if (chestStock == null || chestStock.isEmpty()) {
            return new StorageFetchAction(chosenChest, mandatoryDeficits);
        }

        // 2. Build the single-trip shopping list starting with mandatory deficits present in chosenChest
        Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
        int freeSlots = countFreeMainInvSlots(mc);
        int estimatedUsedSlots = 0;
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getValue() <= 0) continue;
            int availInChest = countMatching(chestStock, e.getKey());
            if (availInChest <= 0) continue;
            int take = Math.min(e.getValue(), availInChest);
            batchList.put(e.getKey(), take);
            int unit = e.getKey().isFluid() ? 1000 : 1;
            int items = (take + unit - 1) / unit;
            int maxStack = e.getKey().isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(e.getKey()));
            estimatedUsedSlots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        if (batchList.isEmpty()) {
            return new StorageFetchAction(chosenChest, mandatoryDeficits);
        }

        // 3. Bug #124 Smart Single-Trip Multi-Item Batch Pre-Fetch from THIS SAME storage/AE2:
        //    (a) Always top up ItemKeys ALREADY in batchList across all upcoming stages (including non-hot fluid cells!).
        //    (b) Pre-fetch ALL other needed raw inputs & non-hot fluid cells from this SAME storage:
        //        first for near-ready stages (deps complete/running), then for ALL remaining upcoming stages in the plan,
        //        so a 15-stage chain sweeps all raw materials in ONE trip while preserving >= 4 free slots!
        //    (Batch Fix #44: Skip piggyback pre-fetch on a hot-item final withdrawal so the hot item goes straight to the machine!)
        if (fetchingHotFinalStep) {
            return new StorageFetchAction(chosenChest, batchList);
        }
        int extraSlotBudget = Math.max(0, freeSlots - MIN_FREE_SLOTS_AFTER_PREFETCH - estimatedUsedSlots);
        Map<ItemKey, Integer> nearReadyNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(nearReadyNeed, chestStock, primaryStageIdx, true);

        Map<ItemKey, Integer> futureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(futureNeed, chestStock, primaryStageIdx, false);

        Map<ItemKey, Integer> sameKeyFutureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemandForExistingKeys(sameKeyFutureNeed, batchList.keySet(), chestStock);

        // Pass A: merge extra demand for keys ALREADY being fetched (solids up to 64, non-hot fluids up to exact demand <= 16000L)
        for (Map.Entry<ItemKey, Integer> up : sameKeyFutureNeed.entrySet()) {
            ItemKey key = up.getKey();
            if (HotItemSafetyHelper.isHotKey(key)) continue;
            int availInChest = countMatching(chestStock, key);
            int alreadyHave = countMatching(inv, key);
            int alreadyPlanned = batchList.getOrDefault(key, 0);
            int totalNeed = Math.max(0, up.getValue() - alreadyHave);
            int maxCap = key.isFluid() ? 16000 : 64;
            int cappedTotal = Math.min(maxCap, Math.min(availInChest, Math.max(alreadyPlanned, totalNeed)));
            if (cappedTotal > alreadyPlanned) {
                int unit = key.isFluid() ? 1000 : 1;
                int maxStack = key.isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(key));
                int slotsBefore = Math.max(1, ((alreadyPlanned + unit - 1) / unit + maxStack - 1) / maxStack);
                int slotsAfter = Math.max(1, ((cappedTotal + unit - 1) / unit + maxStack - 1) / maxStack);
                int extraSlots = Math.max(0, slotsAfter - slotsBefore);
                if (extraSlots <= extraSlotBudget) {
                    batchList.put(key, cappedTotal);
                    extraSlotBudget -= extraSlots;
                }
            }
        }

        // Pass B1 + B2: piggyback other inputs (solids AND non-hot fluid cells) from this SAME storage
        if (extraSlotBudget > 0) {
            ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
            if (countMatching(chestStock, ufc) > 0 && anyUpcomingFluidStages()) {
                int haveUfc = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
                if (haveUfc < 16) {
                    nearReadyNeed.merge(ufc, 16 - haveUfc, Integer::sum);
                }
            }
            List<Map<ItemKey, Integer>> demandPasses = java.util.Arrays.asList(nearReadyNeed, futureNeed);
            for (Map<ItemKey, Integer> passMap : demandPasses) {
                for (Map.Entry<ItemKey, Integer> up : passMap.entrySet()) {
                    if (extraSlotBudget <= 0) break;
                    ItemKey key = up.getKey();
                    if (HotItemSafetyHelper.isHotKey(key)) continue;
                    int availInChest = countMatching(chestStock, key);
                    if (availInChest <= 0) continue;
                    int alreadyHave = countMatching(inv, key);
                    int alreadyPlanned = batchList.getOrDefault(key, 0);
                    int totalNeedFromChest = Math.max(0, up.getValue() - alreadyHave);
                    int maxCap = key.isFluid() ? 16000 : 64;
                    int cappedTotal = Math.min(maxCap, Math.min(availInChest, totalNeedFromChest));
                    if (cappedTotal <= alreadyPlanned) continue;

                    int unit = key.isFluid() ? 1000 : 1;
                    int maxStack = key.isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(key));
                    int itemsBefore = alreadyPlanned > 0 ? (alreadyPlanned + unit - 1) / unit : 0;
                    int itemsAfter = (cappedTotal + unit - 1) / unit;
                    int slotsBefore = itemsBefore > 0 ? Math.max(1, (itemsBefore + maxStack - 1) / maxStack) : 0;
                    int slotsAfter = Math.max(1, (itemsAfter + maxStack - 1) / maxStack);
                    int extraSlotsNeeded = Math.max(0, slotsAfter - slotsBefore);
                    if (extraSlotsNeeded <= extraSlotBudget) {
                        batchList.put(key, cappedTotal);
                        extraSlotBudget -= extraSlotsNeeded;
                    }
                }
            }
        }

        if (batchList.size() > mandatoryDeficits.size()
                || totalMapValues(batchList) > totalMapValues(mandatoryDeficits)) {
            GtnhRtsMod.LOG.info("[ParallelJob] Single-trip chest batch pre-fetch @{} (freeSlots={}, items={}): {}",
                    chosenChest, freeSlots, batchList.size(), batchList);
        }
        return new StorageFetchAction(chosenChest, batchList);
    }

    private void accumulateUpcomingDemandForExistingKeys(Map<ItemKey, Integer> out, Set<ItemKey> existingKeys,
                                                         Map<ItemKey, Integer> chestStock) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0) continue;
                for (ItemKey ek : existingKeys) {
                    if (req.getKey().matches(ek) && countMatching(chestStock, ek) > 0) {
                        out.merge(ek, req.getValue(), Integer::sum);
                        break;
                    }
                }
            }
        }
    }

    private void accumulateUpcomingDemand(Map<ItemKey, Integer> out, Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx, boolean readyOrRunningDepsOnly) {
        int stagesAdded = 0;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            boolean nearReady = true;
            for (int dep : s.dependsOn) {
                if (dep >= 0 && dep < completedStages.length
                        && !completedStages[dep] && !runningStages.containsKey(dep)) {
                    nearReady = false;
                    break;
                }
            }
            if (readyOrRunningDepsOnly != nearReady) continue;
            if (!readyOrRunningDepsOnly && stagesAdded >= 30) break;

            boolean matchedAny = false;
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                if (countMatching(chestStock, req.getKey()) > 0) {
                    out.merge(req.getKey(), req.getValue(), Integer::sum);
                    matchedAny = true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (countMatching(chestStock, tool) > 0) {
                    out.putIfAbsent(tool, 1);
                    matchedAny = true;
                }
            }
            if (matchedAny && i != primaryStageIdx) {
                stagesAdded++;
            }
        }
    }

    private boolean anyUpcomingFluidStages() {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            if (plan.stages.get(i).recipe.producesFluid()) return true;
        }
        return false;
    }

    private static int totalMapValues(Map<ItemKey, Integer> m) {
        int sum = 0;
        for (int v : m.values()) sum += v;
        return sum;
    }

    private Map<ItemKey, Integer> computeProtectedIngredients() {
        Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                reserved.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            for (ItemKey tool : s.requiredTools) {
                reserved.merge(tool, 1, Integer::sum);
            }
        }
        return reserved;
    }

    /**
     * When empty Universal Fluid Cells drop below 16 and a Fluid Trash Can exists in the base,
     * finds filled Universal Fluid Cells holding unneeded byproduct fluids (0 remaining demand in plan, e.g. Hydrogen),
     * fetches them from chests if needed, and empties them into the Fluid Trash Can to recover empty UFCs!
     */
    private IExecutionStep createUnneededFluidRecycleStep(Minecraft mc, BlockPos3 feet) {
        List<WorldStation> trashes = StationRegistry.get().getStationsOfType(StationType.FLUID_TRASH);
        if (trashes.isEmpty()) return null;
        WorldStation trash = trashes.get(0);
        double bestDist = trash.pos.distSq(feet);
        for (int i = 1; i < trashes.size(); i++) {
            double d = trashes.get(i).pos.distSq(feet);
            if (d < bestDist) {
                bestDist = d;
                trash = trashes.get(i);
            }
        }

        Map<ItemKey, Integer> protectedMap = computeProtectedIngredients();

        // 1. Check player's own inventory first for >= 4 filled UFCs holding an unneeded byproduct fluid
        Map<String, Integer> invUnneededCounts = new LinkedHashMap<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || !ItemKeyAdapter.isPartialFluidContainer(st)) continue;
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
            String fn = fs.getFluid().getName().toLowerCase();
            if (!undisposableFluids.contains(fn) && isUnneededDisposableByproduct(fn, protectedMap)) {
                invUnneededCounts.merge(fn, st.stackSize, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> e : invUnneededCounts.entrySet()) {
            if (e.getValue() >= 4) {
                return new FluidDisposeAction(trash, e.getKey());
            }
        }

        // 2. Otherwise check chests for >= 4 filled UFCs holding unneeded byproduct fluids (strictly nearest to live feet!)
        if (countFreeMainInvSlots(mc) < 2) return null;
        BlockPos3 bestRecyclePos = null;
        ItemKey bestRecycleKey = null;
        String bestRecycleFluid = null;
        int bestRecycleCount = 0;
        double bestRecycleScore = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> ce : StationRegistry.get().getStorageContentsSnapshot().entrySet()) {
            double score = com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(feet, ce.getKey());
            if (score >= bestRecycleScore) continue;
            for (Map.Entry<ItemKey, Integer> ie : ce.getValue().entrySet()) {
                if (ie.getValue() < 4) continue;
                ItemKey k = ie.getKey();
                int idx = k.registryId.indexOf("#fluid=");
                if (idx <= 0) continue;
                String fn = k.registryId.substring(idx + "#fluid=".length()).toLowerCase();
                if (!undisposableFluids.contains(fn) && isUnneededDisposableByproduct(fn, protectedMap)) {
                    bestRecycleScore = score;
                    bestRecyclePos = ce.getKey();
                    bestRecycleKey = k;
                    bestRecycleFluid = fn;
                    bestRecycleCount = Math.min(32, ie.getValue());
                    break;
                }
            }
        }
        if (bestRecyclePos != null && bestRecycleKey != null) {
            Map<ItemKey, Integer> toFetch = Collections.singletonMap(bestRecycleKey, bestRecycleCount);
            GtnhRtsMod.LOG.info("[ParallelJob] Fetching {}x unneeded {} cell(s) from nearest chest@{} to recycle at Fluid Trash Can",
                    bestRecycleCount, bestRecycleFluid, bestRecyclePos);
            return new StorageFetchAction(bestRecyclePos, toFetch);
        }
        return null;
    }

    private static boolean isUnneededDisposableByproduct(String fluidName, Map<ItemKey, Integer> protectedMap) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        if ("water".equalsIgnoreCase(fluidName) || "oil".equalsIgnoreCase(fluidName)) return false;
        ItemKey fk = ItemKey.fluid(fluidName, fluidName);
        return countMatching(protectedMap, fk) <= 0;
    }

    private static int countMatching(Map<ItemKey, Integer> map, ItemKey pattern) {
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey().matches(pattern)) sum += e.getValue();
        }
        return sum;
    }

    private void diagnoseAndFailIdleStall(Minecraft mc) {
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        StringBuilder firstReason = new StringBuilder();
        int logged = 0;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (!areDependenciesComplete(s)) continue;
            StringBuilder diag = new StringBuilder();
            diag.append(s).append(" -> ");
            WorldStation free = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && free == null) {
                diag.append("NO_FREE_STATION(").append(s.station.displayName).append(") ");
            }
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                int have = countMatching(totalAvail, req.getKey());
                if (have < req.getValue()) {
                    diag.append("MISS_IN[").append(req.getKey().displayName)
                            .append(" (").append(req.getKey().canonicalKey()).append("): have=")
                            .append(have).append("/need=").append(req.getValue()).append("] ");
                }
            }
            for (ItemKey tool : s.requiredTools) {
                int have = countMatching(totalAvail, tool);
                if (have < 1) {
                    diag.append("MISS_TOOL[").append(tool.displayName)
                            .append(" (").append(tool.canonicalKey()).append(")] ");
                }
            }
            GtnhRtsMod.LOG.error("[ParallelJob] IDLE STALL blocked stage: {}", diag);
            if (firstReason.length() == 0) {
                firstReason.append(diag);
            }
            if (++logged >= 8) break;
        }
        failureReason = firstReason.length() > 0
                ? "Scheduler stalled with 0 running machines: " + firstReason
                : "Scheduler stalled with 0 running machines and unresolved dependencies";
        highlightedTarget = null;
        state = State.FAILED;
    }
}
