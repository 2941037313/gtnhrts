package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.client.AutoInputGuard;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.RtsKeyHandler;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.compat.tinkers.TinkersRecipeBridge;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.navigation.world.ToolSet1710;
import com.rtsforeman.legacy.production.execution.actions.CauldronWashAction;
import com.rtsforeman.legacy.production.execution.actions.ChestIndexAction;
import com.rtsforeman.legacy.production.execution.actions.ChiselCraftAction;
import com.rtsforeman.legacy.production.execution.actions.CraftStationAction;
import com.rtsforeman.legacy.production.execution.actions.FluidDisposeAction;
import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import com.rtsforeman.legacy.production.execution.actions.MachineProcessAction;
import com.rtsforeman.legacy.production.execution.actions.MultiblockProcessAction;
import com.rtsforeman.legacy.production.execution.actions.NasaWorkbenchAction;
import com.rtsforeman.legacy.production.execution.actions.ProductionLineAction;
import com.rtsforeman.legacy.production.execution.actions.ReturnForSuppliesAction;
import com.rtsforeman.legacy.production.execution.actions.StorageDepositAction;
import com.rtsforeman.legacy.production.execution.actions.StorageFetchAction;
import com.rtsforeman.legacy.production.execution.actions.TinkersCraftAction;
import com.rtsforeman.legacy.production.execution.actions.TinkersSmelteryAction;
import com.rtsforeman.legacy.production.execution.actions.WaterFillAction;
import com.rtsforeman.legacy.production.execution.gui.FluidGuiHelper;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.IngredientSpec;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.PinnedRecipeSpec;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.StageMetrics;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.ui.screen.Builder3DHud;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 执行一份生产计划。玩家按顺序完成操作，已启动的机器可以同时加工。
 * {@link #tick} 负责暂停、收料和派工。{@link JobReservations} 根据未完成工序计算库存预留，
 * {@link MachineDispatch} 查找可用机器，具体操作交给 {@link IExecutionStep}。
 */
public final class ProductionJob {
    public enum State {
        RUNNING,
        COMPLETED,
        FAILED,
        CANCELED
    }

    private static final int MAX_CONCURRENT_MACHINES = 32;
    /** 从箱子 / AE2 批量预取物料时，玩家背包始终至少保留的空闲槽位数。 */
    private static final int MIN_FREE_SLOTS_AFTER_PREFETCH = 6;
    /**
     * 所有在途机器停机后的零进展死锁判定阈值。必须晚于 {@link ActiveMachineRun#nextOutputCheck} 的最晚周期
     * （lastVisit + max(100, min(300, estimate+20))，最多 300 tick），否则会在下一次输出核对之前误判死锁。
     */
    private static final int IDLE_FINISHED_DEADLOCK_TICKS = 320;

    private ProductionPlan plan;
    private final SolidifierSurplus solidifierSurplus = new SolidifierSurplus();
    private final ManualBusPickup manualPickup = new ManualBusPickup();
    private int lastSurplusCheck;
    private final boolean[] completedStages;
    private int completedCount;
    private JobReservations reservations;
    private final MachineDispatch dispatch;
    private StageSupplies supplies;
    /** 同一订单跨重试累计已执行的配方。同一产物用过两条路线时，以空串标记歧义。 */
    private final Map<String, String> confirmedRecipes = new LinkedHashMap<>();
    private final Map<Integer, ActiveMachineRun> runningStages = new LinkedHashMap<>();
    /** 当前正在匠魂冶炼炉槽内并行熔化中的异步多物品熔炼任务列表。 */
    private final Map<Integer, ActiveSmelteryMelt> activeSmelteryMelts = new LinkedHashMap<>();
    /** 小型匠魂冶炼炉（如 1x1x1 容量 1440 mB）流式分批浇铸已提前完成的批次数（stageIndex -> batchesDone）。 */
    private final Map<Integer, Integer> streamingCastBatchesDone = new LinkedHashMap<>();
    private final Set<BlockPos3> fullDepositChests = new HashSet<>();

    private static final class ActiveSmelteryMelt {
        final ProductionPlan.PlannedStage stage;
        final BlockPos3 smelteryPos;
        final String fluidName;
        final int expectedPerItemMb;
        int itemsLoadedTotal;
        int currentWaveItems;
        int fluidBeforeWave;
        long pouredDuringWaveMb;
        String allowedAlloy;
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
    /** 无法在流体垃圾桶销毁的多余副产物流体集合（防止陷入无限回收死循环）。 */
    private final Set<String> undisposableFluids = new HashSet<>();
    // 本单有来源记录的余液可回存。仅核实为额外产出的部分允许进入销毁白名单。
    private final Map<String, FilledCells> recyclableCells = new HashMap<>();
    private final Set<String> verifiedByproducts = new HashSet<>();
    private final Set<String> initialCellFluids = new HashSet<>();
    private Map<String, FilledCells> cellsBeforeOutput;
    private StorageFetchAction recoveryFetch;
    private String recoveryFluid;
    private WorldStation recoveryDestination;
    private final Set<String> failedCellReturns = new HashSet<>();
    private long lastDepositZeroTick = -1000L;
    private BlockPos3 lastZeroDepositChest;
    private int consecutiveZeroDepositsOnSameChest;
    private boolean loggedStuckDepositForCurrentStep;

    private IExecutionStep activeStep;
    private com.rtsforeman.legacy.craftorder.CraftOrder mesOrder;
    void attachMesOrder(com.rtsforeman.legacy.craftorder.CraftOrder order) { mesOrder = order; }
    private void repairEvent(String detail) {
        var t = mesOrder.executing();
        t.repair = detail;
        t.detail = detail;
        mesOrder.addHistory(t,"REPAIR",detail,System.currentTimeMillis());
        com.rtsforeman.legacy.craftorder.CraftOrderStore.get().put(mesOrder);
    }
    private int previousTargetGained;

    int takePreviousTargetGain() {
        int amount = previousTargetGained;
        previousTargetGained = 0;
        return amount;
    }
    private ActiveMachineRun interruptedLoad;
    private int activeStepStageIdx = -1;
    private boolean activeStepIsLoad;
    private boolean activeStepIsCollect;
    private BlockPos3 highlightedTarget;
    private long jobTick;
    private int idleZeroRunningTicks;
    private int waitingForPeerTicks;
    private BlockPos3 supplyOrigin;
    private int lastSupplyReturnProgress = -1;
    private int idleFinishedRunningTicks;
    private boolean pauseNewDispatches;
    /** 用户已通过 F6 / KEY_STOP_ALL 显式暂停（保持运行中熔炉不中断，再次按 F6 即可恢复）。 */
    private boolean userPaused;
    /** 纯等待熔炉/机器烧制期间自动挂起后台监控，将完整操作权交还给玩家直至加工就绪。 */
    private boolean furnaceSuspended;
    private boolean furnaceReadyNotified;
    private int furnaceWaitIdleTicks;
    /** 从暂停或熔炉挂起恢复后的宽限倒计时 tick（宽限期内禁止再次自动挂起，确保立刻完成开箱验货与收取）。 */
    private int postResumeGraceTicks;
    /** 处于熔炉自动挂起态且预估剩余烧制时间已归零后的累计超时 tick（达阈值后强制自动唤醒开窗核验）。 */
    private int furnaceOvertimeSuspendedTicks;
    private int consecutiveZeroFetchTicks;
    private int capacityBlockedStage = -1;
    private int offloadForFetchStage = -1;
    // 临时离开工作台或水源时保存动作进度，回来只做剩下的部分。
    private record SuspendedStep(IExecutionStep action, int stageIndex, WorldStation station,
                                 ProductionPlan.PlannedStage replacement) {
        SuspendedStep(IExecutionStep action, int stageIndex, WorldStation station) {
            this(action, stageIndex, station, null);
        }
    }
    private SuspendedStep stepToResume;
    private int stickyFetchStageIdx = -1;
    private final Set<BlockPos3> currentSweepVisitedChests = new HashSet<>();
    /** 记录在背包空间充足条件下已开箱核实「无可提取余量」的 (请求物料键 -> 存储坐标集合)，杜绝同一箱子零进展无限死循环。 */
    private final Map<ItemKey, Set<BlockPos3>> exhaustedStoragesForKey = new LinkedHashMap<>();
    /**
     * P0 未启动原版熔炉燃料预留（stageIndex → key→件数，每 tick / 换计划时刷新）。
     * 既供 {@link JobReservations} 防止别的 stage 把未来燃料当可用料（排除当前 stage 时不会自锁），
     * 也作为顺路预取燃料需求的同一份口径。
     */
    private final Map<Integer, Map<ItemKey, Integer>> upcomingFurnaceFuelHold = new LinkedHashMap<>();
    /** P0 未启动熔炉的预取总燃料需求（已按随身携带燃料调整；与 hold 同步刷新）。 */
    private final Map<ItemKey, Integer> upcomingFuelPrefetchDemand = new LinkedHashMap<>();
    /** 同上，按“就绪（依赖均已完成/运行中）”与“尚未就绪的远期”拆开，供顺路预取的 ready/future 两 pass 各取其一。 */
    private final Map<ItemKey, Integer> upcomingFuelNearReadyDemand = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> upcomingFuelFutureDemand = new LinkedHashMap<>();
    private int currentSweepStops;
    private BlockPos3 openCraftingStationPos;
    /** 按游戏刻缓存各机器已分配的输入流体，防止多个工序同时抵扣同一桶液体。 */
    private long cachedStandingCreditsTick = -1L;
    private Map<Integer, Map<String, Integer>> cachedStandingFluidCredits = Collections.emptyMap();
    private State state = State.RUNNING;
    private String failureReason = "";
    private TaskReport stopReport;
    private TaskReport powerWait;
    private TaskReport retryReport;
    private long retryUntil, stepStartedAt;

    private String currentOperation() {
        return JobReports.action(plan, activeStepStageIdx, activeStep, highlightedTarget, activeStepIsLoad, activeStepIsCollect);
    }

    private TaskReport stepProblem(String reason) {
        String status = activeStep == null ? "" : com.rtsforeman.legacy.FailureLog.describe(activeStep::getStatusText);
        var nav = NavigationEngine.get();
        String detail = nav.getState() == NavigationEngine.State.FAILED
                || nav.hasRecentFailure() && reason != null && !nav.getLastFailureReason().isBlank()
                && reason.contains(nav.getLastFailureReason()) ? TaskReport.join(status, nav.routeDescription()) : status;
        return TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan), currentOperation(), reason, detail);
    }

    /** Sampled on the client thread. Keep the actual stage index even when parallel stages finish out of order. */
    public TaskReport taskReport() {
        if (stopReport != null) return stopReport;
        String target = JobReports.target(plan);
        if (state == State.FAILED) {
            var run = runningStages.size() == 1 ? runningStages.values().iterator().next() : null;
            String stage = run == null ? TaskReport.position(highlightedTarget)
                    : TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation);
            return TaskReport.problem(TaskReport.State.HELD, target, stage, failureReason, "");
        }
        if (state != State.RUNNING) return null;
        if (userPaused) return new TaskReport(TaskReport.State.PAUSED, target, "", getCurrentStepText(), "", "");
        if (furnaceSuspended) return new TaskReport(TaskReport.State.WORKING, target, "", getCurrentStepText(), "", "");
        if (retryReport != null && jobTick < retryUntil) return retryReport;
        if (activeStep != null) {
            String operation = currentOperation();
            String text = activeStep.getStatusText();
            long elapsed = (jobTick - stepStartedAt) / 20;
            if (activeStep instanceof MachineProcessAction machine && machine.waitingWithoutProgress()) {
                var run = machine.getRun();
                if (run.unlitFurnaceInputs > 0)
                    return new TaskReport(TaskReport.State.WAITING, target, operation,
                            RtsI18n.zhEn("熔炉有原料但未点燃", "Furnace has inputs but is not burning"),
                            RtsI18n.zhEn("检查燃料槽和可用燃料", "Check the fuel slot and supply"), text);
                return JobReports.noOutput(plan, run, TaskReport.join(text, machine.hasObservedInputs()
                        ? RtsI18n.zhEn("输入槽仍有原料", "Inputs remain in the machine") : ""));
            }
            var nav = NavigationEngine.get();
            if (nav.isBusy()) {
                String action = nav.getState() == NavigationEngine.State.CALCULATING
                        ? RtsI18n.zhEn("正在计算路线", "Finding a route") : RtsI18n.zhEn("正在前往目标", "Walking to target");
                return new TaskReport(TaskReport.State.WORKING, target, operation, TaskReport.join(action, text), "", nav.routeDescription());
            }
            if (elapsed >= 8 && text != null && (text.contains("界面") || text.toLowerCase(java.util.Locale.ROOT).contains("gui"))) {
                return TaskReport.problem(TaskReport.State.WAITING, target, operation, text,
                        RtsI18n.zhEn("本步骤耗时 ", "Step elapsed ") + elapsed + "s");
            }
            return new TaskReport(TaskReport.State.WORKING, target, operation, text, "", "");
        }
        if (dispatch.waitingForPeer && runningStages.isEmpty() && !pauseNewDispatches) {
            long left = Math.max(0L, RtsConfig.machineWaitTimeoutTicks - waitingForPeerTicks + 19L) / 20;
            var report = dispatch.waitReport(target, plan.stages.size(), left, false);
            if (report != null) return report;
        }
        TaskReport first = null;
        for (var run : runningStages.values()) {
            var report = JobReports.machine(plan, run, jobTick);
            if (report.alert()) return report;
            if (first == null) first = report;
        }
        if (pauseNewDispatches) return new TaskReport(TaskReport.State.WAITING, target,
                first == null ? "" : first.step(), RtsI18n.zhEn("已暂停派发新工序", "New dispatches paused"),
                RtsI18n.zhEn("恢复派发后才会启动下一道工序", "Enable dispatch to start the next stage"), getCurrentStepText());
        if (powerWait != null) return powerWait;
        if (first != null) return first;
        return new TaskReport(TaskReport.State.WORKING, target, "", getCurrentStepText(), "", "");
    }

    private String failedStepContext;
    private int failedAttempts;
    private String planSource = "";

    void setPlanSource(String source) {
        planSource = source;
        com.rtsforeman.legacy.FailureLog.event("开始合成 " + plan.target + " ×" + plan.targetCount + " " + source);
    }
    private String failedStepDetail;

    String diagnosticDetail() {
        StringBuilder text = new StringBuilder(planSource).append("\n调度 等待空闲机器=").append(waitingForPeerTicks)
                .append("t 空闲=").append(idleZeroRunningTicks).append("t 等待收货=").append(idleFinishedRunningTicks)
                .append("t 连续取料无进展=").append(consecutiveZeroFetchTicks).append(" 已访问=").append(currentSweepVisitedChests)
                .append(" 无可取材料=").append(exhaustedStoragesForKey).append(" 无法存入=").append(fullDepositChests).append('\n');
        if (dispatch.waitingForPeer) text.append(com.rtsforeman.legacy.FailureLog.describe(dispatch::waitDetails)).append('\n');
        if (failedStepDetail != null) text.append(failedStepDetail).append('\n');
        else if (activeStep != null) text.append(com.rtsforeman.legacy.FailureLog.describe(activeStep::diagnosticDetail)).append('\n');
        if (activeStep instanceof StorageDepositAction
                || (failedStepDetail != null && failedStepDetail.startsWith("存仓"))) {
            text.append(com.rtsforeman.legacy.FailureLog.describe(ProductionJob::summarizePlayerInventoryForLog)).append('\n');
        }
        for (var run : runningStages.values()) {
            text.append("在途 ").append(run.shortLabel()).append(" 待投物品=").append(PlanDiagnostics.quantities(run.remainingItemsToLoad))
                    .append(" 待投流体=").append(PlanDiagnostics.quantities(run.remainingFluidsToLoad))
                    .append(" 已注入(L)=").append(run.pouredByRunInputFluidMb)
                    .append(" 初始流体=").append(run.initialStandingInputFluidMb)
                    .append(" 初始输入仓=").append(run.initialHatchFluids).append(" 已注入输入仓=").append(run.pouredHatchFluids)
                    .append(" 初始输出=").append(run.baselineOutputSnapshot).append(" 等待空单元=").append(run.waitingForCellsVisits)
                    .append(" ").append(run.controllerSummary()).append(" 曾运行=").append(run.everSawActivity)
                    .append(" 估时tick=").append(run.estimatedAssignedDurationTicks())
                    .append(" 距下次核对tick=").append(run.ticksToOutputCheck(jobTick))
                    .append(" 已装工具=").append(run.catalystsLoaded.stream().map(PlanDiagnostics::item).toList())
                    .append(" 空收货次数=").append(run.emptyCollectVisits)
                    .append(" 背包阻塞=").append(run.outputBlockedByInventory).append('\n');
        }
        return text.append(PlanDiagnostics.describe(plan, completedStages, runningStages.keySet())).toString();
    }

    String diagnosticContext() {
        StringBuilder text = new StringBuilder("order=").append(plan.target == null ? "?" : plan.target.displayName)
                .append(" x").append(plan.targetCount).append(" completed=").append(completedCount)
                .append('/').append(plan.stages.size()).append(" tick=").append(jobTick);
        if (failedStepContext != null) text.append(' ').append(failedStepContext);
        else if (activeStep != null) text.append(' ').append(stepContext());
        for (var run : runningStages.values()) {
            text.append(" [").append(run.shortLabel());
            if (run.assignedStation != null) text.append(" @").append(run.assignedStation.pos);
            if (run.parallel != null) {
                text.append(" controllers=").append(run.parallel.members.stream().map(member -> member.pos).toList())
                        .append(" outputs=").append(run.parallel.outputBuses);
            }
            if (run.borrowedMb > 0) text.append(" return=").append(run.borrowedFluid).append(' ').append(run.borrowedMb).append("L");
            text.append(']');
        }
        return text.toString();
    }

    private String stepContext() {
        int index = activeStepStageIdx;
        if (index < 0 && activeStep instanceof StorageFetchAction fetch) index = fetch.getRequestingStage();
        String stage = index >= 0 && index < plan.stages.size()
                ? " stage=" + (index + 1) + " " + plan.stages.get(index).recipe.primaryOutput.displayName : "";
        return "action=" + activeStep.getClass().getSimpleName() + stage + " target=" + highlightedTarget
                + (activeStepIsLoad ? " 投料" : activeStepIsCollect ? " 收货/补料" : "");
    }
    private final InputStall inputStall = new InputStall();

    public ProductionJob(ProductionPlan plan) {
        this(plan, Collections.emptyMap());
    }

    ProductionJob(ProductionPlan plan, Map<String, String> previouslyConfirmed) {
        this.confirmedRecipes.putAll(previouslyConfirmed);
        this.completedStages = new boolean[plan.stages.size()];
        useExecutionPlan(plan, null);
        this.dispatch = new MachineDispatch(plan, completedStages, runningStages);
        if (!plan.success) {
            this.state = State.FAILED;
            this.failureReason = plan.availabilitySummary();
        } else if (plan.stages.isEmpty()) {
            this.state = State.COMPLETED;
        }
    }

    /** 工序数量变化时，取料和预留也要使用新的用量。机器占用、冷却和站点依赖保持不变。 */
    private void useExecutionPlan(ProductionPlan current, Minecraft mc) {
        this.plan = current;
        this.reservations = new JobReservations(current, completedStages, runningStages, upcomingFurnaceFuelHold);
        this.supplies = new StageSupplies(reservations);
        cachedStandingCreditsTick = -1;
        // 构造/换计划时可能没有世界（单测）→ 只清空；tick 内换计划时传入当前 mc 立刻重算。
        refreshUpcomingFurnaceFuelHold(mc);
    }

    private void applySolidifierSurplus(Minecraft mc) {
        if (completedCount == lastSurplusCheck) return;
        ProductionPlan adjusted = solidifierSurplus.apply(plan,
                s -> !completedStages[s.stageIndex] && !runningStages.containsKey(s.stageIndex)
                        && areDependenciesComplete(s),
                this::markStageCompleted);
        if (adjusted != plan) useExecutionPlan(adjusted, mc);
        lastSurplusCheck = completedCount;
    }

    public void setPauseNewDispatches(boolean pause) {
        this.pauseNewDispatches = pause;
    }

    public boolean isPauseNewDispatches() {
        return pauseNewDispatches;
    }

    /** 当玩家通过 F6 手动暂停，或任务因等待熔炉烧制而自动挂起时返回 true。 */
    public boolean isPausedOrSuspended() {
        return state == State.RUNNING && (userPaused || furnaceSuspended);
    }

    // 已投料的机器和冶炼炉必须继续原来的收料流程，不能再次派料。
    boolean canRefreshPausedPlan() {
        return userPaused && !furnaceSuspended && activeSmelteryMelts.isEmpty()
                && (interruptedLoad != null || canYieldBeforeDispatch());
    }

    boolean canYieldBeforeDispatch() {
        return state == State.RUNNING && runningStages.isEmpty() && activeSmelteryMelts.isEmpty()
                && activeStep == null && stepToResume == null && offloadForFetchStage < 0 && !pauseNewDispatches;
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

    /** 更新熔炉后台挂起标志位（支持无头环境下安全验证状态与 HUD 显示）。 */
    public void setFurnaceSuspendedState(boolean suspended, boolean readyNotified) {
        this.furnaceSuspended = suspended;
        this.furnaceReadyNotified = suspended && readyNotified;
    }

    /** 暂停当前的走位与 GUI 交互动作，但不丢弃任务进度或正在燃烧的熔炉状态。 */
    public void pauseByUser(Minecraft mc) {
        if (state != State.RUNNING) return;
        if (stopReport == null) stopReport = new TaskReport(TaskReport.State.PAUSED, JobReports.target(plan),
                activeStep == null ? "" : currentOperation(), RtsI18n.zhEn("玩家暂停了合成", "Paused by player"),
                RtsI18n.zhEn("按键继续或在控制台恢复", "Resume using the key or the console"), "");
        userPaused = true;
        offloadForFetchStage = -1;
        if (activeStep != null) {
            interruptedLoad = unregisteredLoad();
            activeStep.cancel(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
        }
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        closeOpenCraftingStationIfAny(mc);
        highlightedTarget = null;
        try {
            NavigationEngine.get().cancel();
        } catch (Throwable ignored) {}
    }

    /** 从 F6 用户手动暂停或熔炉烧制后台自动挂起状态恢复运行。 */
    public void resumeFromPause() {
        stopReport = retryReport = powerWait = null;
        retryUntil = 0;
        interruptedLoad = null;
        userPaused = false;
        furnaceSuspended = false;
        furnaceReadyNotified = false;
        furnaceWaitIdleTicks = 0;
        furnaceOvertimeSuspendedTicks = 0;
        postResumeGraceTicks = FurnaceSuspendPolicy.POST_RESUME_GRACE_TICKS;
        fullDepositChests.clear();
        lastDepositZeroTick = -1000L;
        consecutiveZeroFetchTicks = 0;
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        // 将所有运行中机器的 lastVisitTick 回拨至少 80 tick，使刚解除熔炉挂起的机器立即满足访问冷却门槛并前往验货收取
        long nudgeVisitTick = Math.max(0L, jobTick - 80L);
        for (ActiveMachineRun r : runningStages.values()) {
            if (r != null && r.usesMachineIo()) r.machineIo().resume();
            if (r != null && r.lastVisitTick > nudgeVisitTick) {
                r.lastVisitTick = nudgeVisitTick;
            }
        }
    }

    public ProductionPlan getPlan() {
        return plan;
    }

    Map<String, String> getConfirmedRecipes() {
        return Collections.unmodifiableMap(confirmedRecipes);
    }

    /** 只有目标配方也已实际完工，才把这条路线提供给后续订单。 */
    Map<String, String> getSuccessfulRoute() {
        if (state != State.COMPLETED || plan.rootTree == null || plan.rootTree.recipe == null) {
            return Collections.emptyMap();
        }
        String rootPin = confirmedRecipes.get(plan.target.canonicalKey());
        if (rootPin == null || !PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, rootPin)) {
            return Collections.emptyMap();
        }
        return getConfirmedRecipes();
    }

    /** 返回已完成工序数量（用于向后兼容进度指示器显示）。 */
    public int getCurrentStageIndex() {
        return completedCount;
    }

    public int getCompletedStageCount() {
        return completedCount;
    }

    /** 恢复后新完成的实际工序才算进展。补做空单元或沿用上次的钉选都不能刷新重试机会。 */
    boolean hasCompletedProductionStage() {
        for (int i = Math.max(0, plan.fluidCellBootstrapStageIndex + 1); i < completedStages.length; i++) {
            if (completedStages[i]) return true;
        }
        return false;
    }

    void observeManualOutput(Minecraft mc) {
        var pickup = manualPickup.observe(mc, runningStages.values());
        if (pickup == null) return;
        ActiveMachineRun run = pickup.run();
        int received = pickup.count();
        if (activeStep instanceof MultiblockProcessAction action && action.getRun() == run) {
            action.excludeManualPickup(received);
        }
        run.collectedOutput += received;
        run.everSawActivity = true;
        run.outputBlockedByInventory = false;
        run.emptyCollectVisits = 0;
        idleFinishedRunningTicks = 0;
        GtnhRtsMod.LOG.info("[Multiblock] Player collected {} from output bus, {}", received, run.shortLabel());
    }

    public int getRunningMachineCount() {
        int machines = 0;
        for (var run : runningStages.values()) machines += run.controllerCount();
        return machines;
    }

    private ActiveMachineRun unregisteredLoad() {
        if (activeStep instanceof MachineProcessAction machine && machine.mayHaveInputsInMachine()
                && !runningStages.containsValue(machine.getRun())) return machine.getRun();
        return null;
    }

    List<ActiveMachineRun> recoveryRuns() {
        List<ActiveMachineRun> runs = getRunningRunsSnapshot();
        ActiveMachineRun extra = interruptedLoad != null ? interruptedLoad : unregisteredLoad();
        if (extra != null && !runs.contains(extra)) runs.add(extra);
        return runs;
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

    /** 依据结构化诊断决定是否恢复，不依赖本地化的错误文案。 */
    boolean shouldReplanInputStall(int retries, Set<InputStall.Source> reviewed) {
        return state == State.FAILED && inputStall.shouldReplan(hasCompletedProductionStage(), retries, reviewed);
    }

    public String getFailureReason() {
        return failureReason;
    }

    public BlockPos3 getHighlightedTarget() {
        return highlightedTarget;
    }

    private static String safeStopKeyLabel() {
        try {
            String lbl = RtsKeyHandler.stopAllKeyLabel();
            if (lbl != null && !lbl.isEmpty()) return lbl;
        } catch (Throwable ignored) {}
        return "P";
    }

    public String hudAction() {
        if (!isPausedOrSuspended() && activeStep instanceof StorageFetchAction fetch) {
            String remaining = fetch.requestedMaterial();
            return "取货 · 已取 " + fetch.getTotalFetchedCount() + (remaining.isEmpty() ? "" : " · 待取 " + remaining);
        }
        if (!isPausedOrSuspended() && activeStep instanceof StorageDepositAction deposit)
            return "自动归仓 · 已存 " + deposit.getDepositedCount() + " · 空位 "
                    + ProductionInventory.freeSlots(Minecraft.getMinecraft());
        return getCurrentStepText();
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
        if (userPaused) {
            String keyLbl = safeStopKeyLabel();
            return RtsI18n.zhEn("已暂停 · 按 [" + keyLbl + "] 继续", "Paused · Press [" + keyLbl + "] to resume");
        }
        if (furnaceSuspended) {
            String keyLbl = safeStopKeyLabel();
            if (furnaceReadyNotified) {
                return RtsI18n.zhEn(
                        "烧制已完成 · 按 [" + keyLbl + "] 继续收集",
                        "Smelting complete · Press [" + keyLbl + "] to collect");
            }
            long maxRemTicks = 0L;
            for (ActiveMachineRun r : runningStages.values()) {
                long rem = r.estimateRemainingTicks(jobTick);
                if (rem > maxRemTicks) maxRemTicks = rem;
            }
            long secs = Math.max(1L, (maxRemTicks + 19L) / 20L);
            return RtsI18n.zhEn(
                    "熔炉烧制挂起中（约 " + secs + " 秒）· 按 [" + keyLbl + "] 继续",
                    "Furnace smelting suspended (~" + secs + "s) · Press [" + keyLbl + "] to resume");
        }
        if (activeStep != null) {
            return activeStep.getStatusText();
        }
        if (dispatch.waitingForPeer && runningStages.isEmpty()) {
            long remaining = Math.max(0L, RtsConfig.machineWaitTimeoutTicks - waitingForPeerTicks + 19L) / 20L;
            return RtsI18n.zhEn("等待空闲机器 · " + remaining + "秒后超时",
                    "Waiting for an idle machine · timeout in " + remaining + "s");
        }
        if (!runningStages.isEmpty()) {
            StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.job.parallel_prefix", "Parallel (%d running): ", getRunningMachineCount()));
            int shown = 0;
            for (ActiveMachineRun r : runningStages.values()) {
                if (shown > 0) sb.append(", ");
                WorldStation ws = r.assignedStation != null ? r.assignedStation : r.stage.station;
                if (r.usesMachineIo()) {
                    sb.append(r.boundLine.name)
                            .append(r.hasRemainingInputsToLoad()
                                    ? RtsI18n.zhEn(" 等待补料 ", " Waiting to feed ")
                                    : RtsI18n.zhEn(" 等待出箱 ", " Waiting for output "))
                            .append(r.collectedOutput).append('/').append(r.stage.expectedOutputCount);
                } else {
                    sb.append(ws != null ? ws.displayName : "#" + (r.stage.stageIndex + 1));
                    if (r.controllerCount() > 1) sb.append(" ×").append(r.controllerCount());
                    String wait = r.outputWaitText(jobTick);
                    if (!wait.isEmpty()) sb.append(' ').append(wait);
                }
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
        if (supplyOrigin == null) supplyOrigin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (jobTick == 0) initialCellFluids.addAll(filledCellCounts(mc).keySet());
        jobTick++;
        // P0：每 tick 刷新一次“未启动原版熔炉”的燃料预留/预取需求（炉内燃烧状态不参与未来阶段估算）。
        refreshUpcomingFurnaceFuelHold(mc);

        // 持续实时观测每一台异步运行中机器与匠魂冶炼炉熔化任务的 TileEntity 激活状态
        for (ActiveMachineRun run : runningStages.values()) {
            run.updateActivity(mc, jobTick);
        }
        if (!updateActiveSmelteryMelts(mc)) {
            if (activeStep != null) {
                activeStep.cancel(mc);
                activeStep = null;
            }
            return;
        }

        if (activeStep == null) {
            applySolidifierSurplus(mc);
            if (completedCount >= plan.stages.size()) {
                closeOpenCraftingStationIfAny(mc);
                if (RtsConfig.returnFluidAfterOrder && tryRecycleCells(mc,
                        InputOverrideHandler.getPlayerFeet(mc.thePlayer), true)) return;
                highlightedTarget = null;
                state = State.COMPLETED;
                return;
            }
            // 若概率产出工序此前因等待并行兄弟工序而欠产挂起，且如今所有兄弟工序均已完成，
            // 立即触发干净的差额重规划，完整保留所有已合成完毕的并行分支产物。
            if (runningStages.size() == 1 && activeSmelteryMelts.isEmpty()) {
                ActiveMachineRun only = runningStages.values().iterator().next();
                if (only != null && only.chancedShortfall && !only.isComplete()) {
                    triggerChancedDeficitReplan(only);
                    return;
                }
            }
            // 处于用户暂停（F6）或等待熔炉烧制自动挂起期间，仅保留轻量级后台状态监控；
            // 一旦检测到熔炉全部烧完（或预估耗时超时需开箱核验/补燃），立即自动解除挂起并无缝派发收料动作。
            if (userPaused || furnaceSuspended) {
                monitorSuspendedFurnaces(mc);
                if (userPaused || furnaceSuspended) {
                    return;
                }
            }
            if (postResumeGraceTicks > 0) {
                // 递减恢复后防重挂起宽限期计数器
                postResumeGraceTicks--;
            }
            if (stepToResume != null) {
                SuspendedStep pending = stepToResume;
                int free = pending.action() instanceof CraftStationAction ? ProductionInventory.freeSlots(mc)
                        : ProductionInventory.freeBackpackSlots(mc.thePlayer.inventory.mainInventory);
                if (free == 0) {
                    offloadForFetchStage = pending.stageIndex();
                    continueOffloadForFetch(mc);
                    return;
                }
                if (pending.replacement() != null) {
                    ProductionPlan.PlannedStage tool = pending.replacement();
                    // 先消费掉补做请求。临时动作不计入计划进度，也不能再次挂起覆盖原工序。
                    stepToResume = new SuspendedStep(pending.action(), pending.stageIndex(), pending.station());
                    if (hasAllRequiredInputsAndToolsInInventory(reservations.playerStock(mc), tool)
                            && reservations.replacementTool(tool.recipe.primaryOutput, reservations.availableStock(mc)) == tool) {
                        startStep(new CraftStationAction(tool), -1, false, false,
                                tool.station == null ? null : tool.station.pos);
                    }
                    return;
                }
                stepToResume = null;
                startStep(pending.action(), pending.stageIndex(), false, false,
                        pending.station() == null ? null : pending.station().pos);
                return;
            }
            powerWait = null;
            dispatch.beginDispatch(jobTick);
            dispatchNextAction(mc);
            if (activeStep == null && runningStages.isEmpty() && activeSmelteryMelts.isEmpty()
                    && !pauseNewDispatches && dispatch.waitingForPeer) {
                if (++waitingForPeerTicks >= RtsConfig.machineWaitTimeoutTicks) {
                    failureReason = RtsI18n.zhEn("机器仍被占用，请在空闲后继续", "Machines occupied. Resume when free.");
                    stopReport = dispatch.waitReport(JobReports.target(plan), plan.stages.size(), 0, true);
                    state = State.FAILED;
                }
                idleZeroRunningTicks = 0;
                return;
            }
            if (activeStep == null) {
                if (runningStages.isEmpty() && activeSmelteryMelts.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks++;
                    idleFinishedRunningTicks = 0;
                    furnaceWaitIdleTicks = 0;
                    if (idleZeroRunningTicks == 10 && tryReturnForSupplies(mc)) {
                        idleZeroRunningTicks = 0;
                        return;
                    }
                    if (idleZeroRunningTicks >= 60) {
                        diagnoseAndFailIdleStall(mc);
                    }
                } else if (!runningStages.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks = 0;
                    boolean anyStillWorking = false;
                    boolean anyFluidOutputStage = false;
                    boolean anyFurnaceOrSmelter = false;
                    boolean waitingForMachineIo = false;
                    long maxRemainingTicks = 0L;
                    for (ActiveMachineRun r : runningStages.values()) {
                        boolean working = r.isWorkingInWorld(mc) || r.isProductionLineRun();
                        waitingForMachineIo |= r.usesMachineIo();
                        if (working) {
                            anyStillWorking = true;
                        }
                        if (r.stage != null && r.stage.recipe.primaryOutput.isFluid()) {
                            anyFluidOutputStage = true;
                        }
                        if (r.stage != null && (r.stage.recipe.kind == RecipeStep.Kind.SMELTING
                                || (r.assignedStation != null && r.assignedStation.type == StationType.VANILLA_FURNACE))) {
                            anyFurnaceOrSmelter = true;
                            long rem = r.estimateRemainingTicks(jobTick);
                            if (rem > maxRemainingTicks) maxRemainingTicks = rem;
                        }
                    }
                    // 仅剩慢速熔炉时可以临时释放视角。monitorSuspendedFurnaces 会在烧制结束或倒计时到期时恢复收料。
                    if (anyFurnaceOrSmelter && anyStillWorking && !anyFluidOutputStage && !waitingForMachineIo) {
                        furnaceWaitIdleTicks++;
                        if (FurnaceSuspendPolicy.shouldAutoSuspendSession(
                                false, true, maxRemainingTicks, furnaceWaitIdleTicks,
                                AutoInputGuard.watchLocked, postResumeGraceTicks)) {
                            furnaceSuspended = true;
                            furnaceReadyNotified = false;
                            furnaceOvertimeSuspendedTicks = 0;
                            closeOpenCraftingStationIfAny(mc);
                            long secs = Math.max(1L, (maxRemainingTicks + 19L) / 20L);
                            String keyLbl = RtsKeyHandler.stopAllKeyLabel();
                            String msg = RtsI18n.zhEn(
                                    "熔炉烧制中（约 " + secs + " 秒），任务已挂起释放视角 · 烧好后提醒，按 [" + keyLbl + "] 可继续",
                                    "Furnace smelting (~" + secs + "s); task suspended & camera released · Press [" + keyLbl + "] to resume");
                            MuoniumIslandBridge.publishNotice(
                                    RtsI18n.zhEn("熔炉挂起", "Furnace Suspended"),
                                    RtsI18n.zhEn("约 " + secs + " 秒 · 按[" + keyLbl + "]继续",
                                            "~" + secs + "s · Press [" + keyLbl + "] to resume"),
                                    "info");
                            Builder3DHud.postGlobalToast(msg);
                            TaskManager.sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + msg);
                            return;
                        }
                    } else {
                        furnaceWaitIdleTicks = 0;
                    }
                    // 所有在途机器与冶炼炉均已停机但连续 320 tick（> nextOutputCheck 最晚 300）无法派发任何收料进展时，
                    // 识别空流体单元耗尽或零进展收料死锁并快速失败，交由 TaskManager 自动触发重规划补做空单元。
                    if (!anyStillWorking && activeSmelteryMelts.isEmpty()) {
                        idleFinishedRunningTicks++;
                        if (idleFinishedRunningTicks >= IDLE_FINISHED_DEADLOCK_TICKS) {
                            closeOpenCraftingStationIfAny(mc);
                            if (cellBootstrapPending() && runningStages.values().stream()
                                    .anyMatch(run -> run.waitingForCellsVisits > 0)) {
                                // The plan already includes more cells. Report the blocked input or
                                // station instead of requesting the same empty-cell replan again.
                                diagnoseAndFailIdleStall(mc);
                                return;
                            }
                            int emptyUfc = FluidContainers.countTotalEmptyUniversalCells(mc);
                            failureReason = emptyUfc <= 1
                                    ? ("Deadlocked with " + runningStages.size()
                                            + " finished stage(s) unable to drain; out of empty Fluid Cells")
                                    : ("ZERO-PROGRESS COLLECT DEADLOCK: " + runningStages.size()
                                            + " stopped machine(s) unable to collect (emptyUfc=" + emptyUfc + ")");
                            GtnhRtsMod.LOG.error("[ParallelJob] IDLE-FINISHED DEADLOCK: {}", failureReason);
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
                // 所有待执行工序均依赖当前仍在积极加工中的运行态机器
                return;
            }
            idleZeroRunningTicks = 0;
            furnaceWaitIdleTicks = 0;
        }

        // MES uses the same confirmed deposit and suspended-step path as ordinary production.
        if (mesOrder != null && activeStep instanceof StorageDepositAction deposit) deposit.protectMesInventory();
        IExecutionStep.Status st = activeStep.tick(mc);
        if (mesOrder != null && activeStep instanceof com.rtsforeman.legacy.production.execution.actions.MachineRecoveryHarvestAction
                && st != IExecutionStep.Status.RUNNING) {
            if (st == IExecutionStep.Status.DONE) {
                repairEvent("临时清理完成，复查原工序");
                activeStep = null;
                return;
            }
            repairEvent("临时清理失败 " + activeStep.getFailureReason());
        }
        if (st == IExecutionStep.Status.RUNNING && activeStep instanceof StorageDepositAction dep
                && !loggedStuckDepositForCurrentStep && dep.getDepositedCount() == 0
                && (jobTick - stepStartedAt) >= 200L) {
            loggedStuckDepositForCurrentStep = true;
            com.rtsforeman.legacy.FailureLog.record(mc, "存仓卡顿", diagnosticContext(),
                    "存仓超过10秒无存入(" + (jobTick - stepStartedAt) + "t): " + dep.diagnosticDetail());
        }
        if (st == IExecutionStep.Status.FAILED) {
            String cause = com.rtsforeman.legacy.FailureLog.describe(activeStep::getFailureReason);
            com.rtsforeman.legacy.FailureLog.event("步骤未成功 " + stepContext() + " " + cause);
            // 部分失败会被调度器自行恢复。连续多次失败时先留现场，避免反复换站却始终没有最终错误。
            if (++failedAttempts >= 2) {
                TaskReport problem = stepProblem(cause);
                retryReport = new TaskReport(TaskReport.State.RETRYING, problem.task(), problem.step(), problem.reason(),
                        RtsI18n.zhEn("步骤连续失败 " + failedAttempts + " 次，正在尝试恢复",
                                failedAttempts + " failed attempts, trying to recover"), problem.detail());
                retryUntil = jobTick + 60;
            }
            if (failedAttempts == 3) {
                com.rtsforeman.legacy.FailureLog.record(mc, "合成连续重试", stepContext(), cause);
            }
        } else if (st == IExecutionStep.Status.DONE) {
            failedAttempts = 0;
            retryReport = null;
        }
        if (activeStep instanceof IExecutionStep.FluidCollector collector) {
            ActiveMachineRun run = collector.getRun();
            previousTargetGained += run.previousTargetGained;
            run.previousTargetGained = 0;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof FluidDisposeAction returning
                && returning.canSkipReturn()) {
            returning.cancel(mc);
            failedCellReturns.add(returning.getFluidName());
            undisposableFluids.add(returning.getFluidName());
            GtnhRtsMod.LOG.warn("[FluidReturn] Skipping unavailable destination: {}", returning.getFailureReason());
            activeStep = null;
            highlightedTarget = null;
            return;
        }
        if (activeStep == recoveryFetch && st == IExecutionStep.Status.FAILED) {
            activeStep.cancel(mc);
            failedCellReturns.add(recoveryFluid);
            recoveryFetch = null;
            activeStep = null;
            highlightedTarget = null;
            currentSweepVisitedChests.clear();
            return;
        }
        // 尚未投料，可以安全释放派发并卸货。下次重新打开机器，以实物余量继续，不能记为本单的产量。
        ActiveMachineRun blockedOutput = activeStep instanceof MachineProcessAction single && single.needsOldOutputSpace()
                ? single.getRun() : activeStep instanceof MultiblockProcessAction group && group.needsOldOutputSpace()
                ? group.getRun() : null;
        if (st == IExecutionStep.Status.FAILED && blockedOutput != null && activeStepStageIdx >= 0) {
            runningStages.remove(activeStepStageIdx, blockedOutput);
            activeStep.cancel(mc);
            offloadForFetchStage = activeStepStageIdx;
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = activeStepIsCollect = false;
            highlightedTarget = null;
            continueOffloadForFetch(mc);
            return;
        }
        ActiveMachineRun occupied = activeStep instanceof MachineProcessAction machine && machine.occupiedBeforeLoad()
                ? machine.getRun() : activeStep instanceof MultiblockProcessAction multi && multi.occupiedBeforeLoad()
                    ? multi.getRun() : null;
        if (st == IExecutionStep.Status.FAILED && occupied != null) {
            boolean repair = mesOrder != null && activeStep instanceof MachineProcessAction action
                    && action.idleResidual() && runningStages.values().stream()
                    .noneMatch(other -> other != occupied && other.assignedStation.pos.equals(occupied.assignedStation.pos))
                    && StationRegistry.get().getRecoveryStation(occupied.assignedStation.pos) != null;
            runningStages.remove(activeStepStageIdx, occupied);
            dispatch.defer(occupied.assignedStation.pos);
            activeStep.cancel(mc);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = activeStepIsCollect = false;
            if (repair) {
                if (++mesOrder.executing().repairAttempts > 3) {
                    failureReason = "重复清理未解除占用";
                    state = State.FAILED;
                    return;
                }
                repairEvent("临时清理空闲机器残留 " + occupied.assignedStation.pos);
                activeStep = new com.rtsforeman.legacy.production.execution.actions.MachineRecoveryHarvestAction(
                        java.util.Collections.singletonList(occupied.assignedStation.pos),true);
            }
            return;
        }
        if (st == IExecutionStep.Status.DONE) {
            waitingForPeerTicks = 0;
            if (!(activeStep instanceof MachineProcessAction machine)
                    || machine.getRun().waitingForCellsVisits == 0) idleFinishedRunningTicks = 0;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CraftStationAction craft
                && tryResupplyCraftTool(mc, craft)) {
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof WaterFillAction water
                && water.needsStorageSpace()) {
            // 在存仓改变背包数量前计算剩余工作。并行机器继续加工。
            WaterFillAction remaining = water.resumeAfterDeposit(mc);
            water.cancel(mc);
            if (remaining == null) {
                onActiveStepDone(mc);
            } else {
                GtnhRtsMod.LOG.info("[WaterFill] Stage #{} offloading after {} units", activeStepStageIdx + 1,
                        water.getProducedCount(mc));
                offloadAndResume(mc, remaining, remaining.getStation());
            }
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CauldronWashAction wash
                && wash.needsStorageSpace()) {
            wash.cancel(mc);
            offloadAndResume(mc, wash, wash.getStation());
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof TinkersCraftAction tinkers
                && tinkers.needsStorageSpace() && stepToResume == null) {
            offloadAndResume(mc, tinkers.resumeAfterDeposit(), tinkers.getStation());
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CraftStationAction blocked
                && blocked.needsStorageSpace() && stepToResume == null) {
            openCraftingStationPos = null;
            offloadAndResume(mc, blocked.resumeAfterDeposit(), blocked.getStation());
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageDepositAction
                && (offloadForFetchStage >= 0 || mesOrder != null)) {
            fullDepositChests.add(((StorageDepositAction) activeStep).getChestPos());
            activeStep.cancel(mc);
            activeStep = null;
            if (offloadForFetchStage >= 0) continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageFetchAction
                && ((StorageFetchAction) activeStep).stoppedByInventorySpace()) {
            StorageFetchAction blocked = (StorageFetchAction) activeStep;
            int stageIdx = blocked.getRequestingStage();
            blocked.cancel(mc);
            activeStep = null;
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
            offloadForFetchStage = stageIdx;
            continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.DONE || (st == IExecutionStep.Status.FAILED
                && activeStep instanceof StorageFetchAction && ((StorageFetchAction) activeStep).canTryOtherStorage())) {
            onActiveStepDone(mc);
        } else if (st == IExecutionStep.Status.FAILED) {
            // 先暂存失败原因与工序索引并在清理现场后交由 BootstrapCompletionPolicy 判定是否可忽略辅助启动阶段错误
            String stepErr = activeStep.getFailureReason();
            stopReport = stepProblem(stepErr);
            failedStepContext = stepContext();
            failedStepDetail = com.rtsforeman.legacy.FailureLog.describe(activeStep::diagnosticDetail);
            String failedAction = activeStep.getClass().getSimpleName();
            int failedIdx = activeStepStageIdx;
            interruptedLoad = unregisteredLoad();
            activeStep.cancel(mc);
            closeOpenCraftingStationIfAny(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
            highlightedTarget = null;
            // 若所有主目标生产工序均已完工，仅辅助性的预防性 UFC 制作工序在尾声失败，则直接安全结项
            if (BootstrapCompletionPolicy.canCompleteJobDespiteAuxiliaryBootstrapFailure(
                    failedIdx, plan.fluidCellBootstrapStageIndex, completedStages)) {
                GtnhRtsMod.LOG.warn("[ParallelJob] Auxiliary UFC bootstrap stage #{} failed ({}) after all main target stages completed — completing job cleanly",
                        failedIdx + 1, stepErr);
                runningStages.clear();
                for (int i = 0; i <= plan.fluidCellBootstrapStageIndex && i < completedStages.length; i++) {
                    if (!completedStages[i]) {
                        completedStages[i] = true;
                        completedCount++;
                    }
                }
                state = State.COMPLETED;
                return;
            }
            failureReason = stepErr;
            GtnhRtsMod.LOG.error("[ParallelJob] {} failed (stageIdx={}, completed={}/{}, running={}): {}",
                    failedAction, failedIdx, completedCount, completedStages.length, runningStages.size(), failureReason);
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
            if (te == null || !TinkersRecipeBridge.isValidSmeltery(te)) {
                failureReason = "Smeltery @" + melt.smelteryPos + " is no longer valid during melting";
                GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                state = State.FAILED;
                return false;
            }
            long elapsed = jobTick - melt.waveStartTick;
            int curFluid = TinkersRecipeBridge.getSmelteryFluidAmount(te, melt.fluidName);
            int curTotal = TinkersRecipeBridge.getSmelteryTotalLiquid(te);
            long expectedDelta = (long) melt.currentWaveItems * melt.expectedPerItemMb;
            boolean hasUnmelted = TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
            int alloyGain = TinkersSmelteryAction.allowedAlloyGain(te, melt.allowedAlloy, melt.fluidsSnapshotBefore);

            if (elapsed >= 15 && TinkersSmelteryAction.isMeltWaveComplete(melt.fluidBeforeWave, curFluid,
                    melt.pouredDuringWaveMb, expectedDelta, hasUnmelted, alloyGain)) {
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

            // 逐 tick 追踪熔融液体增量（而非仅对比 totalLiquidBeforeWave）以及实时燃料余量 fuelAmount，
            // 确保即便首块金属锭已熔化，波次中途岩浆耗尽也能被立即捕获。
            boolean liquidGrewSinceLastTick = curTotal > melt.lastObservedTotalLiquid;
            if (liquidGrewSinceLastTick) {
                melt.lastObservedTotalLiquid = curTotal;
                melt.noFuelTicks = 0;
            } else if (hasUnmelted && (!TinkersRecipeBridge.isSmelteryActive(te)
                    || TinkersRecipeBridge.getSmelteryFuelAmount(te) <= 0)) {
                melt.noFuelTicks++;
                if (melt.noFuelTicks > 200) {
                    int fuel = TinkersRecipeBridge.getSmelteryFuelAmount(te);
                    failureReason = "Smeltery @" + melt.smelteryPos + " is not heating (fuel=" + fuel
                            + " mB; refill Lava in Seared Tank)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                    return false;
                }
            } else {
                melt.noFuelTicks = 0;
            }
            // 若炉内固体持续 >100 tick 未熔化且下一件熔出量将超出炉缸上限，优先派发流式分批浇铸泄放炉液；若无路可泄则快速报错
            int maxLiq = TinkersRecipeBridge.getSmelteryMaxLiquid(te);
            if (elapsed > 100 && hasUnmelted
                    && SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(curTotal, melt.expectedPerItemMb, maxLiq, 0)) {
                if (activeStep == null && tryDispatchStreamingCastDrain(mc, melt.stage, melt.smelteryPos, te)) {
                    continue;
                }
                if (activeStep == null) {
                    failureReason = "Smeltery @" + melt.smelteryPos + " tank capacity full ("
                            + curTotal + " + " + melt.expectedPerItemMb + " > " + maxLiq
                            + " mB; drain residual fluid or add another Seared Brick wall layer)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                    return false;
                }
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

    private void onActiveStepDone(Minecraft mc) {
        com.rtsforeman.legacy.FailureLog.event("结束 " + stepContext() + " tick=" + jobTick);
        IExecutionStep finished = activeStep;
        int idx = activeStepStageIdx;
        boolean wasLoad = activeStepIsLoad;
        boolean wasCollect = activeStepIsCollect;
        updateRecyclableCells(mc, idx);

        activeStep = null;
        activeStepStageIdx = -1;
        activeStepIsLoad = false;
        activeStepIsCollect = false;

        if (finished == recoveryFetch && recoveryFetch != null) {
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
            recoveryFetch = null;
            FilledCells held = filledCellCounts(mc).get(recoveryFluid);
            if (held != null && held.count() == 1 && held.amountMb() > 0 && held.amountMb() < 1000
                    && ((StorageFetchAction) finished).getTotalFetchedCount() == 1) {
                // 这只单元只能送往取料前已核实的罐，决不降级到废液路径。
                FluidDisposeAction move = FluidDisposeAction.returnToTank(recoveryDestination, recoveryFluid, 1)
                        .expectVolume(held.amountMb());
                startStep(move, -1, false, false, move.getTargetPos());
            } else {
                failedCellReturns.add(recoveryFluid);
            }
            return;
        }
        if (finished instanceof StorageFetchAction) {
            StorageFetchAction fetchDone = (StorageFetchAction) finished;
            com.rtsforeman.legacy.FailureLog.event("取物 " + fetchDone.getChestPos() + " 实取=" + fetchDone.getTotalFetchedCount()
                    + " " + com.rtsforeman.legacy.FailureLog.describe(fetchDone::diagnosticDetail));
            BlockPos3 fetchedPos = fetchDone.getChestPos();
            if (fetchedPos != null) {
                currentSweepVisitedChests.add(fetchedPos);
                // 若本次在背包仍有空间的正常扫描收尾后，该容器对某些请求键仍未能提供完所需数量，
                // 将该容器标记为对应请求键的已耗尽存储，使下一 tick 立即改访其他箱子或进入缺料重规划，永不在同一箱子上死循环开关。
                for (ItemKey exKey : fetchDone.getStorageExhaustedKeys()) {
                    if (exKey != null) {
                        exhaustedStoragesForKey
                                .computeIfAbsent(exKey, k -> new LinkedHashSet<>())
                                .add(fetchedPos);
                    }
                }
            }
            if (fetchDone.getTotalFetchedCount() > 0) {
                fullDepositChests.remove(fetchedPos);
                consecutiveZeroFetchTicks = 0;
            } else {
                consecutiveZeroFetchTicks++;
                if (consecutiveZeroFetchTicks >= 2) {
                    stickyFetchStageIdx = -1;
                }
            }
            // 多箱连扫：在横跨基地跑向机器房之前，立即串联顺路打开附近（<= 14m 或零走位虚拟存储）
            // 存有剩余必取缺口或后续工序输入/工具/通用流体单元（UFC）的可读箱子与抽屉。
            StorageFetchAction chainedSweep = stepToResume != null || fetchDone.stoppedByInventorySpace()
                    ? null : tryCreateChainedSweepFetch(mc);
            if (chainedSweep != null) {
                currentSweepStops++;
                startStep(chainedSweep, -1, false, false, chainedSweep.getChestPos());
                return;
            }
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
            return;
        }
        if (finished instanceof FluidDisposeAction) {
            FluidDisposeAction disp = (FluidDisposeAction) finished;
            if (disp.getEmptiedCount() <= 0) {
                undisposableFluids.add(disp.getFluidName().toLowerCase());
                GtnhRtsMod.LOG.info("[ParallelJob] No progress {} {} at {}, skipping retries",
                        disp.isStorageReturn() ? "returning" : "disposing", disp.getFluidName(), disp.getTargetPos());
            }
            return; // 已将多余副产物流体单元排空回收为空通用流体单元（UFC）。
        }
        if (finished instanceof StorageDepositAction) {
            StorageDepositAction dep = (StorageDepositAction) finished;
            com.rtsforeman.legacy.FailureLog.event(com.rtsforeman.legacy.FailureLog.describe(dep::diagnosticDetail));
            if (dep.getDepositedCount() > 0 && dep.getChestPos() != null && !exhaustedStoragesForKey.isEmpty()) {
                // 有新物品卸入该箱子后，解除该箱子的已耗尽标记以便后续工序可重新读取新存入物料
                for (Set<BlockPos3> set : exhaustedStoragesForKey.values()) {
                    if (set != null) {
                        set.remove(dep.getChestPos());
                    }
                }
                exhaustedStoragesForKey.entrySet().removeIf(e -> e.getValue() == null || e.getValue().isEmpty());
            }
            if (dep.getDepositedCount() > 0) {
                lastZeroDepositChest = null;
                consecutiveZeroDepositsOnSameChest = 0;
            }
            if (dep.getDepositedCount() == 0) {
                GtnhRtsMod.LOG.warn("[ParallelJob] Deposit finished with 0 items: {}", dep.diagnosticDetail());
                if (dep.getChestPos() != null && dep.getChestPos().equals(lastZeroDepositChest)) {
                    consecutiveZeroDepositsOnSameChest++;
                } else {
                    lastZeroDepositChest = dep.getChestPos();
                    consecutiveZeroDepositsOnSameChest = 1;
                }
                if (consecutiveZeroDepositsOnSameChest >= 2) {
                    com.rtsforeman.legacy.FailureLog.record(mc, "存仓重复空转", diagnosticContext(),
                            "连续 " + consecutiveZeroDepositsOnSameChest + " 次对 @" + dep.getChestPos()
                                    + " 存仓存入 0 件: " + dep.diagnosticDetail());
                    if (dep.getChestPos() != null) fullDepositChests.add(dep.getChestPos());
                }
                if (mesOrder != null || offloadForFetchStage >= 0 || StorageFullGuardPolicy.tryNextDepositChest(dep.hadNoFittingSlot(), dep.getDepositAttempts())) {
                    fullDepositChests.add(dep.getChestPos());
                    GtnhRtsMod.LOG.info("[ParallelJob] No items accepted at {}, trying other storage", dep.getChestPos());
                } else {
                    // 没有可移动的物品，换箱也无法腾出背包空间。
                    lastDepositZeroTick = jobTick;
                }
            }
            if (offloadForFetchStage >= 0) {
                if (dep.getDepositedCount() > 0) {
                    offloadForFetchStage = -1;
                } else {
                    // 未腾出空间时直接处理下一个箱子，别再跑回原料箱试取。
                    continueOffloadForFetch(mc);
                }
            }
            return;
        }

        if (finished instanceof TinkersSmelteryAction) {
            TinkersSmelteryAction sm =
                    (TinkersSmelteryAction) finished;
            // 浇铸可能先行腾出炉容。已经取走的同炉同种金属仍属于这波熔炼的实得产量。
            if (sm.getPouredMb() > 0) {
                for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                    if (melt.waveMelting && melt.smelteryPos.equals(sm.getSmelteryPos())
                            && melt.fluidName.equalsIgnoreCase(sm.getCastFluidName())) {
                        melt.pouredDuringWaveMb += sm.getPouredMb();
                    }
                }
            }
            // 累加小型冶炼炉流式分批浇铸进度；仅当累计浇铸批次数达到该工序总批次数时才正式标记工序完成
            if (sm.isStreamingCastSlice() && idx >= 0 && idx < plan.stages.size()) {
                int totalPoured = streamingCastBatchesDone.merge(idx, sm.getBatchesDone(), Integer::sum);
                ProductionPlan.PlannedStage cs = plan.stages.get(idx);
                GtnhRtsMod.LOG.info("[SmelteryCast] Completed streaming cast slice (+{}, total {}/{}) for {}",
                        sm.getBatchesDone(), totalPoured, cs.batches, cs);
                if (totalPoured >= cs.batches) {
                    markStageCompleted(idx);
                }
                return;
            }
            if (sm.isLoadWaveOnly() && sm.getBatchMeltSpecs() != null) {
                Map<String, Integer> snapBefore = new LinkedHashMap<>(sm.getFluidsSnapshotBeforeLoad());
                int totalBefore = sm.getTotalLiquidBeforeWave();
                for (TinkersSmelteryAction.MeltLoadSpec spec : sm.getBatchMeltSpecs()) {
                    if (spec.loadedThisVisit <= 0) continue;
                    int sIdx = spec.stage.stageIndex;
                    String fn = spec.stage.recipe.primaryOutput.getSmelteryFluidName();
                    ActiveSmelteryMelt melt = activeSmelteryMelts.computeIfAbsent(sIdx,
                            k -> new ActiveSmelteryMelt(spec.stage, sm.getSmelteryPos(), fn));
                    melt.itemsLoadedTotal = spec.alreadyLoaded + spec.loadedThisVisit;
                    melt.currentWaveItems = spec.loadedThisVisit;
                    melt.fluidBeforeWave = snapBefore.getOrDefault(fn != null ? fn.toLowerCase(Locale.ROOT) : "", 0);
                    melt.pouredDuringWaveMb = 0;
                    melt.allowedAlloy = spec.allowedAlloyOutput;
                    melt.lastObservedTotalLiquid = totalBefore;
                    melt.fluidsSnapshotBefore = snapBefore;
                    melt.waveStartTick = jobTick;
                    melt.noFuelTicks = 0;
                    melt.waveMelting = true;
                }
                return;
            }
        }

        if (finished instanceof TinkersCraftAction tinkers) {
            ProductionHotbar.acceptToolUpgrade(tinkers.replacement());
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
                if (run.canReleaseStation()) {
                    markStageCompleted(idx);
                }
            }
        } else if (wasCollect) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.lastVisitTick = jobTick;
                // 「完成合成 → 去收」是边沿触发：这一次去收完了（或至少已经访问过）就清掉标记，
                // 机器没再运转过就不重复去开 GUI。
                run.completionCollectArmed = false;
                if (run.canReleaseStation()) {
                    markStageCompleted(idx);
                } else if (run.chancedShortfall) {
                    handleChancedShortfall(mc, run);
                    if (state == State.FAILED) return;
                }
            }
        } else if (idx >= 0) {
            if (finished instanceof MachineProcessAction) {
                ActiveMachineRun mpRun = ((MachineProcessAction) finished).getRun();
                if (shouldPromoteIncompleteInlineMachineRun(mpRun)) {
                    mpRun.lastVisitTick = jobTick;
                    runningStages.put(idx, mpRun);
                    GtnhRtsMod.LOG.info("[ParallelJob] Mode.FULL stage #{} returned incomplete ({}/{}) -> promoted to runningStages",
                            idx + 1, mpRun.collectedOutput, mpRun.stage.expectedOutputCount);
                    if (mpRun.chancedShortfall) {
                        handleChancedShortfall(mc, mpRun);
                        if (state == State.FAILED) return;
                    }
                    return;
                }
            }
            // 工作台和一次完成的单方块工序无需再排队收料。
            markStageCompleted(idx);
        }

        if (finished instanceof MachineProcessAction machine && idx >= 0 && completedStages[idx]) {
            solidifierSurplus.record(machine.getRun());
        }
        // 完工统一在下一次 tick 收尾，允许对本单余液做无损回存。
    }

    /** 工具耗尽时优先取备用工具，再尝试按本单已执行的配方补做一把。 */
    private boolean tryResupplyCraftTool(Minecraft mc, CraftStationAction craft) {
        IngredientSpec missing = craft.missingToolForResupply();
        if (missing == null || activeStepStageIdx < 0 || ProductionInventory.freeSlots(mc) == 0) {
            return false;
        }
        Map<ItemKey, Integer> inventory = reservations.playerStock(mc);
        for (ItemKey tool : plan.stages.get(activeStepStageIdx).requiredTools) {
            if (!missing.accepts(tool) || isAnyToolLocked(Collections.singletonList(tool))) continue;
            StorageFetchAction fetch = buildBatchFetchFromDeficits(
                    mc, inventory, Collections.singletonMap(tool, 1), activeStepStageIdx);
            if (fetch == null) continue;
            stepToResume = new SuspendedStep(craft.resumeAfterToolFetch(), activeStepStageIdx, craft.getStation());
            openCraftingStationPos = null;
            activeStep = null;
            GtnhRtsMod.LOG.info("[CraftStation] Refilling {} for stage {} from {}",
                    tool.displayName, activeStepStageIdx + 1, fetch.getChestPos());
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return true;
        }
        var policy = com.rtsforeman.legacy.craftorder.CraftOrderRuntime.runningToolPolicy();
        if (policy != null && !policy.manufacture) return false;
        for (ItemKey tool : plan.stages.get(activeStepStageIdx).requiredTools) {
            if (!missing.accepts(tool) || isAnyToolLocked(Collections.singletonList(tool))) continue;
            ProductionPlan.PlannedStage replacement = reservations.replacementTool(tool, reservations.availableStock(mc));
            if (replacement != null && policy != null && !policy.accepts(replacement.recipe.primaryOutput,
                    com.rtsforeman.legacy.production.recipe.ToolFacts.first(replacement.recipe.primaryOutput))) continue;
            if (replacement == null || (replacement.station != null
                    && !MachineDispatch.isStationRuntimePermitted(replacement.station,
                            InputOverrideHandler.getPlayerFeet(mc.thePlayer)))) continue;
            Map<ItemKey, Integer> needed = new LinkedHashMap<>();
            replacement.consumedInputs.forEach((key, count) -> {
                int deficit = count - StorageCapacity.countMatching(inventory, key);
                if (deficit > 0) needed.put(key, deficit);
            });
            StorageFetchAction fetch = null;
            if (!needed.isEmpty()) {
                fetch = buildBatchFetchFromDeficits(mc, inventory, needed, activeStepStageIdx, true);
                if (fetch == null) continue;
            }
            GtnhRtsMod.LOG.info("[CraftStation] Recrafting {} for stage {} using {}",
                    tool.displayName, activeStepStageIdx + 1, replacement.recipe.recipeId);
            stepToResume = new SuspendedStep(craft.resumeAfterToolFetch(), activeStepStageIdx,
                    craft.getStation(), replacement);
            openCraftingStationPos = null;
            activeStep = null;
            activeStepStageIdx = -1;
            if (fetch != null) startStep(fetch, -1, false, false, fetch.getChestPos());
            return true;
        }
        return false;
    }

    private void recordCompletedRecipe(String key, String pin) {
        confirmedRecipes.merge(key, pin, (previous, current) ->
                PinnedRecipeSpec.sameSuccessfulRecipe(previous, current) ? current : "");
    }

    private void markStageCompleted(int idx) {
        com.rtsforeman.legacy.FailureLog.event("完成工序 #" + (idx + 1) + " tick=" + jobTick);
        runningStages.remove(idx);
        if (stickyFetchStageIdx == idx) {
            stickyFetchStageIdx = -1;
        }
        if (idx >= 0 && idx < completedStages.length && !completedStages[idx]) {
            fullDepositChests.clear(); // 新工序需要卸下的物品可能适合刚才放不进的箱子。
            completedStages[idx] = true;
            completedCount++;
            if (idx > plan.fluidCellBootstrapStageIndex) {
                ProductionPlan.PlannedStage stage = plan.stages.get(idx);
                String pin = PinnedRecipeSpec.encodeSuccessfulChoice(stage.recipe);
                String output = stage.recipe.primaryOutput.canonicalKey();
                recordCompletedRecipe(output, pin);
                if (!output.equals(plan.target.canonicalKey()) && plan.rootTree != null
                        && PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, pin)) {
                    recordCompletedRecipe(plan.target.canonicalKey(), pin);
                }
            }
            GtnhRtsMod.LOG.info("[ParallelJob] Completed stage {}/{}: {} ({} still running in parallel)",
                    completedCount, plan.stages.size(), plan.stages.get(idx), runningStages.size());
        }
    }

    /**
     * 当概率产出工序因随机数（RNG）跑完全部已装填批次仍未凑够目标产量时的双层恢复机制：
     * 第 1 层（快速本地补料）：若背包/仓储中已有额外重试批次所需的直接输入，立即向同一台机器补投，无需重规划或打扰并行工序。
     * 第 2 层（完整差额重规划）：若需补做上游中间产物，先等待所有并行兄弟工序收尾，
     * 随后发出 {@code CHANCED_SHORTFALL[...]} 交由 {@link TaskManager} 仅针对剩余缺口重新规划。
     */
    private void handleChancedShortfall(Minecraft mc, ActiveMachineRun run) {
        if (run == null || run.isComplete()) return;
        int missingOut = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
        int extraBatches = ProductionPlan.computeChancedRetryBatches(
                missingOut, run.stage.recipe.primaryOutputCount, run.stage.recipe.outputChance);
        if (run.chancedLocalRetries < 8) {
            Map<ItemKey, Integer> extraInputs = ProductionPlan.scaleStageInputsForBatches(run.stage, extraBatches);
            if (!extraInputs.isEmpty()) {
                Map<ItemKey, Integer> avail = reservations.availableStock(mc);
                boolean allAvailable = true;
                for (Map.Entry<ItemKey, Integer> req : extraInputs.entrySet()) {
                    if (StorageCapacity.countMatching(avail, req.getKey()) < req.getValue()) {
                        allAvailable = false;
                        break;
                    }
                }
                if (allAvailable) {
                    if (run.parallel != null) run.parallel.retry(extraInputs);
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
                    run.everSawActivity = false;
                    run.chancedLocalRetries++;
                    GtnhRtsMod.LOG.info("[ParallelJob] Chanced local retry #{}: queuing {} extra batches for {} ({}/{})",
                            run.chancedLocalRetries, extraBatches, run.stage.recipe.primaryOutput.displayName,
                            run.collectedOutput, run.stage.expectedOutputCount);
                    TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                            "[GTNH-RTS] 概率产出未凑齐 (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                                    + run.stage.recipe.primaryOutput.displayName + ")，自动原地补投 "
                                    + extraBatches + " 批重试 (#" + run.chancedLocalRetries + ")",
                            "[GTNH-RTS] Chanced output fell short (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                                    + run.stage.recipe.primaryOutput.displayName + "); auto-reloading "
                                    + extraBatches + " extra batch(es) (#" + run.chancedLocalRetries + ")"));
                    return;
                }
            }
        }
        // 第 2 层：需补做上游中间产物（或本地重试次数已达上限）-> 待并行兄弟工序全部完成后触发完整差额重规划，
        // 从而确保并行分支已产出的物品完好保留在背包中。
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

    private static boolean hasBucketWaveInHand(Map<ItemKey, Integer> playerInv) {
        int carried = 0;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            if (e.getKey().isWaterOrConcreteBucket()) carried += e.getValue();
        }
        return carried >= ProductionPlanner.BUCKETS_PER_WAVE;
    }

    private ProductionPlan.PlannedStage findReadyInHandCraftForOpenStation(Minecraft mc) {
        if (openCraftingStationPos == null || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
            return null;
        }
        if (dispatch.isOccupied(openCraftingStationPos)) {
            return null;
        }
        WorldStation openStation = StationRegistry.get().getStationAt(openCraftingStationPos);
        Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
        boolean useBucketsFirst = hasBucketWaveInHand(playerInv);
        ProductionPlan.PlannedStage firstReady = null;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.recipe.isMachineRecipe() || s.recipe.isTinkersRecipe()
                    || s.recipe.isTinkersSmelteryRecipe() || s.recipe.isProductionLineRecipe()
                    || !s.recipe.isCraftingRecipe()) {
                continue;
            }
            if (openStation != null && !openStation.supportsMachine(
                    s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
                continue;
            }
            if (!areDependenciesComplete(s)) continue;
            if (isAnyToolLocked(s.requiredTools)) continue;
            if (hasInputsPhysicallyAvailable(playerInv, s)) {
                if (!useBucketsFirst || bucketSlotGrowth(s) < 0) return s;
                if (firstReady == null) firstReady = s;
            }
        }
        return firstReady;
    }

    private BlockPos3 resolvePostCollectTargetHint(Minecraft mc, ActiveMachineRun currentCollect) {
        if (currentCollect == null) return null;
        BlockPos3 fromPos = resolveCollectTargetPos(currentCollect);
        int excludeIdx = currentCollect.stage != null ? currentCollect.stage.stageIndex : -1;
        // 1. 附近还有另一台已加工完毕可收取的机器 -> 直接串联过去收取。
        double bestCollectDist = Double.MAX_VALUE;
        BlockPos3 bestCollectPos = null;
        for (ActiveMachineRun other : runningStages.values()) {
            if (other == currentCollect || (other.stage != null && other.stage.stageIndex == excludeIdx)) continue;
            if (other.chancedShortfall || !other.isReadyToCollectNow(mc, jobTick)) continue;
            BlockPos3 op = resolveCollectTargetPos(other);
            if (op == null || WorldStation.isZeroWalkVirtualStorage(op)) continue;
            double d = computeCollectDistanceBlocks(other, fromPos);
            if (d < bestCollectDist) {
                bestCollectDist = d;
                bestCollectPos = op;
            }
        }
        if (bestCollectPos != null && bestCollectDist <= TravelAwareDispatchPolicy.CHAIN_COLLECT_RADIUS) {
            return bestCollectPos;
        }
        // 2. 本次收取完成后立即解锁的直接下游消费工序
        if (!currentCollect.hasRemainingInputsToLoad() && currentCollect.stage != null) {
            BlockPos3 down = dispatch.downstreamStation(currentCollect.stage);
            if (down != null && !WorldStation.isZeroWalkVirtualStorage(down)) {
                return down;
            }
        }
        if (bestCollectPos != null) {
            return bestCollectPos;
        }
        return peekNextReadyPendingStationPos(mc, fromPos, excludeIdx);
    }

    private BlockPos3 resolvePostStageTargetHint(Minecraft mc, ProductionPlan.PlannedStage currentStage) {
        if (currentStage == null) return null;
        BlockPos3 fromPos = currentStage.station != null ? currentStage.station.pos : null;
        BlockPos3 nextReady = peekNextReadyPendingStationPos(mc, fromPos, currentStage.stageIndex);
        if (nextReady != null && !WorldStation.isZeroWalkVirtualStorage(nextReady)) {
            return nextReady;
        }
        BlockPos3 down = dispatch.downstreamStation(currentStage);
        return (down != null && !WorldStation.isZeroWalkVirtualStorage(down)) ? down : null;
    }

    private BlockPos3 peekNextReadyPendingStationPos(Minecraft mc, BlockPos3 fromPos, int excludeStageIdx) {
        if (mc == null || mc.thePlayer == null) return null;
        BlockPos3 refFeet = fromPos != null ? fromPos : InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
        BlockPos3 bestPos = null;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == excludeStageIdx || completedStages[i]
                    || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) {
                continue;
            }
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.station == null && s.recipe.isCraftingRecipe()) continue;
            if (!areDependenciesComplete(s) || isAnyToolLocked(s.requiredTools)) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
            WorldStation ws = s.station != null ? findFreeCompatibleStation(s, refFeet) : null;
            if (ws == null || ws.pos == null || WorldStation.isZeroWalkVirtualStorage(ws.pos)) continue;
            double d = refFeet != null ? Math.sqrt(ws.pos.distSq(refFeet)) : 0.0D;
            if (d < bestDist) {
                bestDist = d;
                bestPos = ws.pos;
            }
        }
        return bestPos;
    }

    private void executeReadyCollect(Minecraft mc, ActiveMachineRun readyToCollect) {
        ProductionPlan.PlannedStage s = readyToCollect.stage;
        if (readyToCollect.outputBlockedByInventory) {
            if (ProductionInventory.freeSlots(mc) == 0) {
                offloadForFetchStage = s.stageIndex;
                continueOffloadForFetch(mc);
                return;
            }
            readyToCollect.outputBlockedByInventory = false;
        }
        // 满包时可能已拿够订单数量，但模具或最后一炉仍留在这台机器。只回访收尾，不再取料。
        if (readyToCollect.isComplete() && !readyToCollect.isProductionLineRun()
                && (readyToCollect.isMultiblock() || !readyToCollect.canReleaseStation())) {
            if (readyToCollect.isMultiblock()) {
                var finish = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP,
                        reservations.playerReservationsExcluding(s.stageIndex));
                startStep(finish, s.stageIndex, false, true, finish.getCurrentHighlightPos());
                return;
            }
            MachineProcessAction finish = new MachineProcessAction(readyToCollect,
                    MachineProcessAction.Mode.COLLECT_OR_TOPUP, false,
                    reservations.playerReservationsExcluding(s.stageIndex));
            startStep(finish, s.stageIndex, false, true, finish.getStation().pos);
            return;
        }
        // 没有隔热装备时，先备齐下游的普通材料和工具，尽量让高温产物留在机器中。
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
        BlockPos3 collectPos = resolveCollectTargetPos(readyToCollect);
        if (readyToCollect.waitingForCellsVisits > 0
                && tryRecycleCells(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) return;
        Map<ItemKey, Integer> cappedTopUpDeficits = StageSupplies.topUpRequirements(readyToCollect);
        int minFreeForCollect = computeMinFreeSlotsForCollect(
                estimateInputSlotsNeeded(mc, cappedTopUpDeficits, true),
                readyToCollect.catalystsLoaded.size());
        if (readyToCollect.waitingForCellsVisits > 0) {
            minFreeForCollect = Math.max(minFreeForCollect, 6);
        }
        // 若玩家随身已携带可立即装填的流式补料波次且无需再取物，跳过前置卸货直接前往机器倾倒补料
        Map<ItemKey, Integer> collectLiveInv = reservations.playerStock(mc);
        int collectFreeSlots = ProductionInventory.freeSlots(mc);
        boolean carryingReadyTopUpWave = collectFreeSlots >= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                && readyToCollect.waitingForCellsVisits <= 0
                && hasCarriedTopUpPayloadForRun(collectLiveInv, readyToCollect);
        StorageFetchAction topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
        if (!(carryingReadyTopUpWave && topUpFetch == null)) {
            StorageDepositAction deposit = createStorageDepositIfNeeded(
                    mc, s, readyToCollect.getRemainingTopUpDeficits(), minFreeForCollect);
            if (deposit != null) {
                if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                    deposit.withNextTargetHint(collectPos);
                }
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
        }
        if (topUpFetch != null) {
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                topUpFetch.withNextTargetHint(collectPos);
            }
            startStep(topUpFetch, -1, false, false, topUpFetch.getChestPos());
            return;
        }
        boolean hasOtherWork = hasOtherWorkAvailable(mc, readyToCollect.stage.stageIndex);
        BlockPos3 postCollectHint = resolvePostCollectTargetHint(mc, readyToCollect);
        if (readyToCollect.isProductionLineRun()) {
            boolean needsTopUp = !readyToCollect.remainingItemsToLoad.values().stream().allMatch(v -> v <= 0)
                    || !readyToCollect.remainingFluidsToLoad.values().stream().allMatch(v -> v <= 0);
            if (readyToCollect.usesMachineIo() && !readyToCollect.usesExternalInput() && needsTopUp) {
                Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(s.stageIndex);
                if (readyToCollect.isMultiblock()) {
                    MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.LOAD_ONLY, prot);
                    startStep(mb, s.stageIndex, true, false, mb.getCurrentHighlightPos());
                } else {
                    MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.LOAD_ONLY, hasOtherWork, prot)
                            .withNextTargetHint(postCollectHint);
                    startStep(mp, s.stageIndex, true, false, mp.getStation().pos);
                }
            } else if (readyToCollect.usesMachineIo() && !readyToCollect.usesExternalOutput()) {
                if (needsTopUp) {
                    ProductionLineAction pla = new ProductionLineAction(readyToCollect, readyToCollect.boundLine,
                            ProductionLineAction.Mode.LOAD_ONLY).withNextTargetHint(postCollectHint);
                    startStep(pla, s.stageIndex, true, false, pla.getCurrentHighlightPos());
                } else if (readyToCollect.isMultiblock()) {
                    Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(s.stageIndex);
                    MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, prot);
                    startStep(mb, s.stageIndex, false, true, mb.getCurrentHighlightPos());
                } else {
                    Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(s.stageIndex);
                    MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.COLLECT_OR_TOPUP, hasOtherWork, prot)
                            .withNextTargetHint(postCollectHint);
                    startStep(mp, s.stageIndex, false, true, mp.getStation().pos);
                }
            } else {
                ProductionLineAction pla =
                        new ProductionLineAction(
                                readyToCollect, readyToCollect.boundLine,
                                ProductionLineAction.Mode.COLLECT_OR_TOPUP)
                                .withNextTargetHint(postCollectHint);
                startStep(pla, s.stageIndex, false, true, pla.getCurrentHighlightPos());
            }
        } else if (readyToCollect.isMultiblock()) {
            Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(s.stageIndex);
            MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, prot);
            startStep(mb, s.stageIndex, false, true, mb.getCurrentHighlightPos());
        } else {
            Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(s.stageIndex);
            MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.COLLECT_OR_TOPUP, hasOtherWork, prot)
                    .withNextTargetHint(postCollectHint);
            startStep(mp, s.stageIndex, false, true, mp.getStation().pos);
        }
    }

    private void dispatchNextAction(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        int freeSlots = ProductionInventory.freeSlots(mc);

        if (stickyFetchStageIdx >= 0) {
            if (stickyFetchStageIdx >= plan.stages.size()
                    || completedStages[stickyFetchStageIdx]
                    || runningStages.containsKey(stickyFetchStageIdx)
                    || activeSmelteryMelts.containsKey(stickyFetchStageIdx)
                    || !areDependenciesComplete(plan.stages.get(stickyFetchStageIdx))) {
                stickyFetchStageIdx = -1;
            }
        }

        // 先处理随身携带的高温或低温物品。已为取料任务预留的物品不能反复卸回箱子。
        List<ItemKey> carriedHots = HotItemSafetyHelper.findAllUnprotectedHotItemsInInventory(mc);
        if (!carriedHots.isEmpty()) {
            Map<ItemKey, Integer> hotCheckInv = reservations.playerStock(mc);
            boolean criticalHealth = mc.thePlayer.getHealth() <= 6.0F;
            WorldStation nearestFluidTrash = recyclableCells.isEmpty() ? null : findNearestFluidTrash(feet);
            Map<ItemKey, Integer> protectedForTrash = nearestFluidTrash != null ? reservations.protectedIngredients() : Collections.emptyMap();
            Set<String> disposableCells = nearestFluidTrash == null ? Collections.emptySet()
                    : recyclableFluidNames(mc, protectedForTrash);
            Set<ItemKey> heldForActiveStage = new HashSet<>();
            List<ItemKey> toOffload = new ArrayList<>();
            for (ItemKey carriedHot : carriedHots) {
                ActiveMachineRun hotTopUp = findRunningHotTopUpStage(carriedHot);
                ProductionPlan.PlannedStage hotConsumer = hotTopUp == null
                        ? findReadyHotConsumerStage(mc, feet, carriedHot) : null;
                boolean consumerIsMultiblock = hotConsumer != null
                        && hotConsumer.station != null
                        && hotConsumer.station.type == StationType.GT_MULTIBLOCK;
                boolean allConsumerInputsInInv = hotConsumer != null
                        && hasAllRequiredInputsInInventory(hotCheckInv, hotConsumer);
                boolean reservedByActive = isHotItemReservedByActiveFetchStage(carriedHot);
                // 若附近配有流体垃圾桶，检查该危险物是否为剩余规划不再需要的无用危险副产物流体单元（可直接排空回收）
                String disposableHotFluid = null;
                if (nearestFluidTrash != null) {
                    String cf = HotItemSafetyHelper.extractContainedFluidName(carriedHot);
                    if (cf != null && !cf.isEmpty()) {
                        String cfLower = cf.toLowerCase(Locale.ROOT);
                        if (disposableCells.contains(cfLower) && verifiedByproducts.contains(cfLower)
                                && RtsConfig.canVoidByproduct(cfLower) && isUnneededDisposableByproduct(cfLower, protectedForTrash)) {
                            disposableHotFluid = cfLower;
                        }
                    }
                }
                HotItemSafetyHelper.AntiScaldDispatchPolicy.Action action =
                        HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                                hotTopUp != null,
                                hotConsumer != null,
                                consumerIsMultiblock,
                                allConsumerInputsInInv,
                                reservedByActive,
                                disposableHotFluid != null,
                                criticalHealth);
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.TOP_UP_RUNNING_STAGE && hotTopUp != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately topping up hot {} into running {}",
                            carriedHot.displayName, hotTopUp.stage);
                    if (hotTopUp.usesExternalInput()) {
                        ProductionLineAction io = new ProductionLineAction(hotTopUp, hotTopUp.boundLine,
                                ProductionLineAction.Mode.LOAD_ONLY);
                        startStep(io, hotTopUp.stage.stageIndex, false, true, io.getCurrentHighlightPos());
                    } else if (hotTopUp.isMultiblock()) {
                        Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(hotTopUp.stage.stageIndex);
                        MultiblockProcessAction mb = new MultiblockProcessAction(hotTopUp, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, prot);
                        startStep(mb, hotTopUp.stage.stageIndex, false, true, mb.getCurrentHighlightPos());
                    } else {
                        Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(hotTopUp.stage.stageIndex);
                        MachineProcessAction mp = new MachineProcessAction(hotTopUp, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, prot)
                                .withNextTargetHint(resolvePostCollectTargetHint(mc, hotTopUp));
                        startStep(mp, hotTopUp.stage.stageIndex, false, true, mp.getStation().pos);
                    }
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.LAUNCH_READY_CONSUMER && hotConsumer != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately handing off hot {} to {}",
                            carriedHot.displayName, hotConsumer);
                    launchPendingStage(mc, hotConsumer, feet);
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.RECYCLE_AT_FLUID_TRASH
                        && nearestFluidTrash != null && disposableHotFluid != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately disposing unneeded hazardous {} cell(s) at Fluid Trash Can@{}",
                            disposableHotFluid, nearestFluidTrash.pos);
                    FluidDisposeAction disp = new FluidDisposeAction(nearestFluidTrash, disposableHotFluid,
                            recyclableCells.get(disposableHotFluid).count()).expectVolume(recyclableCells.get(disposableHotFluid).amountMb());
                    startStep(disp, -1, false, false, disp.getTargetPos());
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.HOLD_FOR_ACTIVE_STAGE_FETCH) {
                    heldForActiveStage.add(carriedHot);
                } else {
                    toOffload.add(carriedHot);
                }
            }
            if (!toOffload.isEmpty()) {
                ItemKey firstHot = toOffload.get(0);
                StorageDepositAction emergencyStash = createHotItemOffloadStep(mc, heldForActiveStage);
                if (emergencyStash != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Offloading hot {} to safe chest@{}",
                            firstHot.displayName, emergencyStash.getChestPos());
                    startStep(emergencyStash, -1, false, false, emergencyStash.getChestPos());
                    return;
                }
                if (mc.thePlayer.getHealth() < mc.thePlayer.getMaxHealth() * 0.5F) {
                    failureReason = RtsI18n.zhEn(
                            "防烫手保护触发：未穿隔热服携带高温物品 " + firstHot.displayName
                                    + " 且无空闲真空冷冻机/安全箱，已紧急停止防止烧死！",
                            "Anti-scald protection triggered: carrying hot item " + firstHot.displayName
                                    + " without hazmat suit and no free Vacuum Freezer / safe chest — emergency stopped!");
                    GtnhRtsMod.LOG.warn("[AntiScald] {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
        }

        // 当前工作台可以连续合成时，先完成手头的材料，避免中途关窗。
        if (!pauseNewDispatches && openCraftingStationPos != null) {
            if (HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
                openCraftingStationPos = null;
            } else {
                ProductionPlan.PlannedStage openCraftStage = findReadyInHandCraftForOpenStation(mc);
                if (openCraftStage != null) {
                    launchPendingStage(mc, openCraftStage, feet);
                    return;
                }
            }
        }

        // 到期的机器输出需要先核对，否则其共用端口仍会挡住下一批。
        ActiveMachineRun readyToCollect = pickBestReadyCollect(mc, feet);
        if (readyToCollect != null && readyToCollect.prioritizeOutputVisit(jobTick)
                && (!readyToCollect.stage.recipe.primaryOutput.isFluid() || !cellBootstrapPending())) {
            com.rtsforeman.legacy.FailureLog.event("核对机器产物 " + readyToCollect.shortLabel() + " "
                    + readyToCollect.controllerSummary() + " tick=" + jobTick);
            executeReadyCollect(mc, readyToCollect);
            return;
        }
        // 只有后续工序需要流体时才考虑回笼空单元，不能为凑库存从仓库取出满容器。
        if (!pauseNewDispatches && RtsConfig.recycleFluidCells && anyUpcomingFluidStages()
                && FluidContainers.countTotalEmptyUniversalCells(mc) < RtsConfig.fluidCellReserve
                && tryRecycleCells(mc, feet)) return;

        // 优先级 -0.5（邻近零等待机器串联收取）：
        // 在横跨基地远距离跑路前，优先顺路收取附近已完工的零等待机器（<= 5.5m 始终触发，非粘性取物期间 <= 10.0m 触发）
        // 避免舍近求远。
        // A nearby tank must not repeatedly preempt making its own drain containers.
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES && cellBootstrapPending()
                && stickyFetchStageIdx <= plan.fluidCellBootstrapStageIndex
                && readyToCollect != null && !isBootstrapStage(readyToCollect.stage)
                && readyToCollect.stage.recipe.primaryOutput.isFluid() && !readyToCollect.isComplete()) {
            ProductionPlan.PlannedStage supply = pickBestReadyPendingStage(mc, feet, false, true);
            if (supply != null) {
                launchPendingStage(mc, supply, feet);
                return;
            }
        }
        double readyCollectDist = computeCollectDistanceBlocks(readyToCollect, feet);
        boolean readyCollectNow = readyToCollect != null && readyToCollect.isReadyToCollectNow(mc, jobTick);
        if (readyToCollect != null) {
            boolean stillWorking = !readyToCollect.isProductionLineRun() && readyToCollect.isWorkingInWorld(mc);
            if (TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(readyCollectDist, stillWorking)
                    || (stickyFetchStageIdx < 0
                            && TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                                    readyCollectNow, readyCollectDist, Double.POSITIVE_INFINITY))) {
                executeReadyCollect(mc, readyToCollect);
                return;
            }
        }

        // 优先级 -0.25（粘性多箱连续取物工序）：
        // 在凑齐 stickyFetchStageIdx 的必取缺口期间持续锁定服务该工序，防止从 1 号箱顺带预取的物料
        // 意外解锁了 35m 外的其他工序，导致玩家还没开 2 号箱就被半路截胡拉走。
        if (!pauseNewDispatches && stickyFetchStageIdx >= 0 && runningStages.size() < MAX_CONCURRENT_MACHINES) {
            ProductionPlan.PlannedStage stickyStage = plan.stages.get(stickyFetchStageIdx);
            WorldStation stickyFree = stickyStage.station != null ? findFreeCompatibleStation(stickyStage, feet) : null;
            Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
            if ((stickyStage.station == null || stickyFree != null)
                    && !isAnyToolLocked(stickyStage.requiredTools)
                    && hasInputsPhysicallyAvailable(totalAvail, stickyStage)) {
                launchPendingStage(mc, stickyStage, feet);
                return;
            }
            stickyFetchStageIdx = -1;
        }

        // 优先级 0：从第 0 tick 起优先启动慢速关键路径机器（如电解机产氧、工业高炉 EBF、LCR、高压釜）、
        // UFC 初始制作、可回收空单元的流体消费工序及固体机器——除非有一台零等待的已完工机器
        // 距离近得多（collectDist * 2.0 < pendingStageDist），此时顺路先收再走。
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES && freeSlots > 4) {
            int totalEmptyUfc = FluidContainers.countTotalEmptyUniversalCells(mc);
            ProductionPlan.PlannedStage readyMachine = pickBestReadyPendingStage(mc, feet, true);
            if (readyMachine != null) {
                boolean pureFluidProducer = readyMachine.recipe.producesFluid() && !FluidContainers.stageConsumesFluid(readyMachine);
                int cpTicks = plan.getCriticalPathTicks(readyMachine.stageIndex);
                boolean allowedPreempt = !(totalEmptyUfc < RtsConfig.fluidCellReserve && pureFluidProducer && cpTicks < 600);
                boolean highPriorityStart = isHighPriorityParallelStage(readyMachine)
                        || isBootstrapStage(readyMachine)
                        || FluidContainers.stageConsumesFluid(readyMachine)
                        || runningStages.size() < 28;
                if (allowedPreempt && highPriorityStart) {
                    if (readyToCollect != null && !isBootstrapStage(readyMachine)) {
                        WorldStation rmStation = readyMachine.station != null
                                ? findFreeCompatibleStation(readyMachine, feet)
                                : null;
                        double pendingDist = (rmStation != null && rmStation.pos != null && feet != null)
                                ? Math.sqrt(rmStation.pos.distSq(feet))
                                : 0.0D;
                        if (TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                                readyCollectNow, readyCollectDist, pendingDist)) {
                            executeReadyCollect(mc, readyToCollect);
                            return;
                        }
                    }
                    launchPendingStage(mc, readyMachine, feet);
                    return;
                }
            }
        }

        // 先收取成品或补料，腾出机器并解锁后续工序。
        if (readyToCollect != null) {
            executeReadyCollect(mc, readyToCollect);
            return;
        }

        // 优先级 1b：若异步多波次匠魂冶炼炉已完成当前波次熔化且仍需装填下一波原料，立即前往补投。
        if (!pauseNewDispatches && !activeSmelteryMelts.isEmpty()) {
            for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                if (!melt.waveMelting && melt.itemsLoadedTotal < melt.stage.batches) {
                    launchParallelSmelteryMelts(mc, melt.stage, melt.smelteryPos);
                    return;
                }
            }
        }

        // 然后派发其余已就绪的工序。
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES) {
            ProductionPlan.PlannedStage readyToStart = pickBestReadyPendingStage(mc, feet, false);
            if (readyToStart != null) {
                launchPendingStage(mc, readyToStart, feet);
                return;
            }
        }

        // 优先级 3：所有待办工序均依赖正在运行中的机器/冶炼炉熔化任务 -> 高亮指示距离最近的运行中目标
        BlockPos3 nearestPos = null;
        double bestDist = Double.MAX_VALUE;
        for (ActiveMachineRun r : runningStages.values()) {
            BlockPos3 rPos = resolveCollectTargetPos(r);
            if (rPos != null && !WorldStation.isZeroWalkVirtualStorage(rPos)) {
                double d = computeCollectDistanceBlocks(r, feet);
                if (d < bestDist) {
                    bestDist = d;
                    nearestPos = rPos;
                }
            }
        }
        if (nearestPos != null) {
            highlightedTarget = nearestPos;
        } else if (!activeSmelteryMelts.isEmpty()) {
            highlightedTarget = activeSmelteryMelts.values().iterator().next().smelteryPos;
        } else {
            highlightedTarget = null;
        }
    }

    private void launchParallelSmelteryMelts(Minecraft mc, ProductionPlan.PlannedStage primary, BlockPos3 smelteryPos) {
        // 汇总指向同一座匠魂冶炼炉的所有就绪且互不反应（或本就用于共熔合金）的 TIC_SMELTERY_MELT 工序，
        // 以便跑一趟就装入所有安全金属，同时严防易反应纯金属（如 铜+锡、钴+阿迪特）串味误合成。
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
        Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
        List<ProductionPlan.PlannedStage> batchStages = new ArrayList<>();
        List<String> batchStageFluids = new ArrayList<>();
        List<String> batchAllowedAlloys = new ArrayList<>();
        Set<String> claimedFluids = new HashSet<>();

        TileEntity smTe = mc.theWorld != null ? mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z) : null;
        Map<String, Integer> allSmelteryFluids = TinkersRecipeBridge.smelteryAmounts(smTe);
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos) && m.fluidName != null) {
                String mf = m.fluidName.toLowerCase(Locale.ROOT);
                claimedFluids.add(mf);
                allSmelteryFluids.put(mf, Integer.MAX_VALUE); // 同炉在途原料不能当成微量残液
                batchStageFluids.add(mf);
                batchAllowedAlloys.add(SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, m.stage));
            }
        }

        // 首先加入主熔化工序，并统计当前冶炼炉已有液量、最大容量及在途熔化波次预计新增液量
        int curTotalLiquid = TinkersRecipeBridge.getSmelteryTotalLiquid(smTe);
        int maxLiquid = TinkersRecipeBridge.getSmelteryMaxLiquid(smTe);
        int inFlightMb = 0;
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos)) {
                inFlightMb += m.currentWaveItems * m.expectedPerItemMb;
            }
        }

        ActiveSmelteryMelt existingPrimary = activeSmelteryMelts.get(primary.stageIndex);
        if (existingPrimary == null || !existingPrimary.waveMelting) {
            String pf = primary.recipe.primaryOutput.getSmelteryFluidName();
            String pAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, primary);
            // 若炉内存在会与当前待熔金属发生意外合金反应的历史残留液体（如 48 mB molten.zinc），
            // 自动通过 Seared Drain + 空通用流体单元（UFC）定向抽空冲突残液，保留有用流体（如 tin.molten）。
            int alreadyPrimary = existingPrimary != null ? existingPrimary.itemsLoadedTotal : 0;
            int remPrimary = Math.max(0, primary.batches - alreadyPrimary);
            int perItemPrimaryMb = Math.max(1, primary.recipe.primaryOutputCount);
            List<TinkersRecipeBridge.AlloyReactionRule> possible = TinkersRecipeBridge.applicableAlloys(
                    allSmelteryFluids, pf, (long) remPrimary * perItemPrimaryMb, pAllowed);
            String conflictResidual = TinkersRecipeBridge.findConflictingResidualFluid(
                    possible, allSmelteryFluids.keySet(), pf, pAllowed);
            if (conflictResidual != null) {
                if (inFlightMb > 0) return;
                tryDispatchSmelteryResidualDrain(mc, primary, smelteryPos, smTe, conflictResidual);
                return;
            }
            String blockedAlloy = TinkersRecipeBridge.findReactingAlloyOutput(
                    possible, allSmelteryFluids.keySet(), pf, pAllowed);
            if (blockedAlloy != null) {
                if (inFlightMb > 0) return;
                failureReason = RtsI18n.zhEn(
                        "冶炼炉 @" + smelteryPos + " 会生成 " + blockedAlloy + "，冲突成分需要保留，请换炉或分开冶炼",
                        "Smeltery @" + smelteryPos + " would form " + blockedAlloy + " from reserved fluids. Use a separate smeltery.");
                state = State.FAILED;
                return;
            }

            int fitPrimary = SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                    curTotalLiquid, inFlightMb, perItemPrimaryMb, maxLiquid, remPrimary);
            if (fitPrimary <= 0 && remPrimary > 0) {
                // 小型冶炼炉（如 1x1x1 容量 1440 mB）炉缸余量不足以熔化下一件原料（如第 2 份 1000 mB 玻璃粉）时，
                // 立即流式触发下游浇铸台/浇铸盆先放出已熔好的批次以腾空炉缸，杜绝塞入 waitingSlots 卡死 6000 tick。
                if (tryDispatchStreamingCastDrain(mc, primary, smelteryPos, smTe)) {
                    return;
                }
                // 若无可流式浇铸的下游，但在途无熔化且炉内存在非后续所需的无用溢出流体，则尝试通过排液口自动抽空腾容
                if (inFlightMb <= 0) {
                    String unneededOverflow = findUnneededSmelteryOverflowFluid(smelteryPos, smTe, pf, pAllowed);
                    if (unneededOverflow != null) {
                        if (tryDispatchSmelteryResidualDrain(mc, primary, smelteryPos, smTe, unneededOverflow)) {
                            return;
                        }
                        if (state == State.FAILED) return;
                    }
                }
                // 炉缸已满且无法排液时，继续装料只会等到超时。
                if (inFlightMb <= 0 && SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(
                        curTotalLiquid, perItemPrimaryMb, maxLiquid, 0)) {
                    failureReason = "Smeltery @" + smelteryPos + " tank capacity full ("
                            + curTotalLiquid + " + " + perItemPrimaryMb + " > " + maxLiquid
                            + " mB; drain residual fluid or add another Seared Brick wall layer)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                }
                return;
            }
            batchStages.add(primary);
            if (pf != null) {
                String pfLower = pf.toLowerCase(Locale.ROOT);
                claimedFluids.add(pfLower);
                allSmelteryFluids.put(pfLower, Integer.MAX_VALUE);
                batchStageFluids.add(pfLower);
                batchAllowedAlloys.add(pAllowed);
            }
        }

        // 仅当指向同一冶炼炉的其他就绪熔化工序不会发生意外合金反应时，才将其合并进同波次。
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == primary.stageIndex || completedStages[i] || runningStages.containsKey(i)) continue;
            ActiveSmelteryMelt existing = activeSmelteryMelts.get(i);
            if (existing != null && existing.waveMelting) continue;
            ProductionPlan.PlannedStage cand = plan.stages.get(i);
            if (cand.recipe.kind != RecipeStep.Kind.TIC_SMELTERY_MELT) continue;
            // 按候选熔化工序下游浇铸台实际绑定的冶炼炉地址校验同炉亲和度，避免多冶炼炉基地跨炉混投
            BlockPos3 candSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, cand);
            if (cand.station == null || !smelteryPos.equals(candSmeltery != null ? candSmeltery : cand.station.pos)) continue;
            if (!areDependenciesComplete(cand)) continue;
            String cf = cand.recipe.primaryOutput.getSmelteryFluidName();
            if (cf == null || claimedFluids.contains(cf.toLowerCase(Locale.ROOT))) continue;
            if (existing == null && !hasInputsPhysicallyAvailable(totalAvail, cand)) continue;
            String candAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, cand);
            if (!SmelteryMeltGuardPolicy.canCoBatchMeltStage(
                    TinkersRecipeBridge.applicableAlloys(allSmelteryFluids, cf, cand.expectedOutputCount, candAllowed),
                    allSmelteryFluids.keySet(), batchStageFluids, batchAllowedAlloys, cf, candAllowed)) {
                continue;
            }
            batchStages.add(cand);
            String cfLower = cf.toLowerCase(Locale.ROOT);
            claimedFluids.add(cfLower);
            allSmelteryFluids.put(cfLower, Integer.MAX_VALUE);
            batchStageFluids.add(cfLower);
            batchAllowedAlloys.add(candAllowed);
        }

        // 跑一趟箱子一次性取齐所有并行熔化工序缺失的固体金属原料。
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
        // 按流式多波次模式（streamableMachineOrCollect = true）估算本轮合并投炉所需的输入槽位上限
        int neededFetchSlots = estimateInputSlotsNeeded(mc, combinedNeed, true);
        int minFree = Math.max(4, neededFetchSlots + 2);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, primary, combinedNeed, minFree);
        if (deposit != null) {
            deposit.withNextTargetHint(smelteryPos);
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : combinedNeed.entrySet()) {
            int have = StorageCapacity.countMatching(playerInv, e.getKey());
            if (have < e.getValue()) {
                deficits.put(e.getKey(), e.getValue() - have);
            }
        }
        StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, deficits, primary.stageIndex);
        if (fetch != null) {
            fetch.withNextTargetHint(smelteryPos);
            stickyFetchStageIdx = primary.stageIndex;
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }
        if (stickyFetchStageIdx == primary.stageIndex) {
            stickyFetchStageIdx = -1;
        }

        List<TinkersSmelteryAction.MeltLoadSpec> specs = new ArrayList<>();
        // 同一批装入的所有原料共用炉缸容量。
        int reservedWaveMb = inFlightMb;
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            int rem = s.batches - alreadyLoaded;
            if (rem > 0) {
                int perItemMb = Math.max(1, s.recipe.primaryOutputCount);
                int fit = SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                        curTotalLiquid, reservedWaveMb, perItemMb, maxLiquid, rem);
                if (fit <= 0) continue;
                reservedWaveMb += fit * perItemMb;
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                specs.add(new TinkersSmelteryAction.MeltLoadSpec(s, alreadyLoaded, sAllowed, fit));
            }
        }
        if (specs.isEmpty()) {
            return;
        }
        TinkersSmelteryAction loader =
                TinkersSmelteryAction.createParallelMeltLoader(primary, specs)
                        .withNextTargetHint(resolvePostStageTargetHint(mc, primary));
        startStep(loader, primary.stageIndex, true, false, smelteryPos);
    }

    /**
     * 当小型匠魂冶炼炉炉缸余量不足以继续熔化下一件原料时，
     * 查找消费当前熔融金属且模具等非熔化前置均已就绪的下游浇铸台/浇铸盆工序，先行流式分批放出部分成品以腾出炉缸空间。
     */
    private boolean tryDispatchStreamingCastDrain(Minecraft mc,
                                                  ProductionPlan.PlannedStage meltStage,
                                                  BlockPos3 smelteryPos,
                                                  TileEntity smTe) {
        if (meltStage == null || smelteryPos == null || smTe == null) return false;
        String fluidName = meltStage.recipe.primaryOutput != null
                ? meltStage.recipe.primaryOutput.getSmelteryFluidName() : null;
        if (fluidName == null || fluidName.isEmpty()) return false;
        int curFluidMb = TinkersRecipeBridge.getSmelteryFluidAmount(smTe, fluidName);
        if (curFluidMb <= 0) return false;

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage cs = plan.stages.get(i);
            RecipeStep.Kind k = cs.recipe.kind;
            if (k != RecipeStep.Kind.TIC_CASTING_TABLE
                    && k != RecipeStep.Kind.TIC_CASTING_BASIN) {
                continue;
            }
            int castPerBatchMb = 0;
            for (IngredientSpec sp : cs.recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (first.isSmelteryFluid() && fluidName.equalsIgnoreCase(first.getSmelteryFluidName())) {
                    castPerBatchMb = sp.count;
                    break;
                }
            }
            if (castPerBatchMb <= 0 || curFluidMb < castPerBatchMb) continue;

            // 校验除该流体的 TIC_SMELTERY_MELT 上游外，其余前置（如制作模具/牺牲样件）均已就绪。
            boolean otherDepsComplete = true;
            for (int depIdx : cs.dependsOn) {
                if (depIdx == meltStage.stageIndex) continue;
                if (depIdx >= 0 && depIdx < completedStages.length && !completedStages[depIdx]) {
                    ProductionPlan.PlannedStage depStage = plan.stages.get(depIdx);
                    boolean sameFluidMelt = depStage.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                            && depStage.recipe.primaryOutput != null
                            && fluidName.equalsIgnoreCase(depStage.recipe.primaryOutput.getSmelteryFluidName());
                    if (!sameFluidMelt) {
                        otherDepsComplete = false;
                        break;
                    }
                }
            }
            if (!otherDepsComplete) continue;

            int alreadyPoured = streamingCastBatchesDone.getOrDefault(i, 0);
            int remCastBatches = cs.batches - alreadyPoured;
            int sliceBatches = SmelteryMeltGuardPolicy.computeStreamingCastSliceBatches(
                    curFluidMb, castPerBatchMb, remCastBatches);
            if (sliceBatches <= 0) continue;

            WorldStation liveCastStation = findFreeCompatibleStation(cs, feet);
            if (liveCastStation == null) continue;
            if (liveCastStation.getLinkedSmelteryPos() != null
                    && !smelteryPos.equals(liveCastStation.getLinkedSmelteryPos())) {
                continue;
            }
            ProductionPlan.PlannedStage boundCs = rebindStageStation(cs, liveCastStation);

            int neededFetchSlots = estimateInputSlotsNeeded(mc, boundCs.consumedInputs);
            int minFree = computeMinFreeSlotsForPendingStage(boundCs, neededFetchSlots);
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, boundCs, boundCs.consumedInputs, minFree);
            if (deposit != null) {
                deposit.withNextTargetHint(liveCastStation.pos);
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return true;
            }
            StorageFetchAction fetch = createStorageFetchIfNeeded(mc, boundCs);
            if (fetch != null) {
                fetch.withNextTargetHint(liveCastStation.pos);
                startStep(fetch, -1, false, false, fetch.getChestPos());
                return true;
            }

            GtnhRtsMod.LOG.info("[SmelteryCast] Streaming {} batch(es) of {} ({}/{}) to free Smeltery@{} tank capacity",
                    sliceBatches, boundCs.recipe.primaryOutput.displayName,
                    alreadyPoured + sliceBatches, boundCs.batches, smelteryPos);
            TinkersSmelteryAction castAct =
                    TinkersSmelteryAction.createStreamingCastSlice(
                                    boundCs, sliceBatches, true)
                            .withNextTargetHint(smelteryPos);
            startStep(castAct, i, false, false, castAct.getCurrentHighlightPos());
            return true;
        }
        return false;
    }

    /**
     * 查找当前冶炼炉内既不属于主熔化/目标合金流体、也不被后续任何未完成工序需要的冗余溢出流体名。
     */
    private String findUnneededSmelteryOverflowFluid(BlockPos3 smelteryPos,
                                                     TileEntity smTe,
                                                     String primaryFluid,
                                                     String primaryAllowedAlloy) {
        if (smelteryPos == null || smTe == null) return null;
        Set<String> needed = new HashSet<>();
        if (primaryFluid != null && !primaryFluid.isEmpty()) {
            needed.add(primaryFluid.toLowerCase(Locale.ROOT));
        }
        if (primaryAllowedAlloy != null && !primaryAllowedAlloy.isEmpty()) {
            needed.add(primaryAllowedAlloy.toLowerCase(Locale.ROOT));
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey() != null && req.getKey().isSmelteryFluid() && req.getValue() != null && req.getValue() > 0) {
                    needed.add(req.getKey().getSmelteryFluidName().toLowerCase(Locale.ROOT));
                }
            }
        }
        for (FluidStack fs : TinkersRecipeBridge.getSmelteryFluids(smTe)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                String fn = fs.getFluid().getName().toLowerCase(Locale.ROOT);
                if (!needed.contains(fn)) {
                    return fn;
                }
            }
        }
        return null;
    }

    /**
     * 当冶炼炉内残留会引发意外合金反应的冲突液体或占满容量的无用流体时，
     * 自动定位关联排液口（{@code Seared Drain}）并准备空通用流体单元（UFC）派发定向排液动作。
     */
    private boolean tryDispatchSmelteryResidualDrain(Minecraft mc,
                                                     ProductionPlan.PlannedStage primary,
                                                     BlockPos3 smelteryPos,
                                                     TileEntity smTe,
                                                     String residualFluid) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || smelteryPos == null
                || residualFluid == null || residualFluid.isEmpty()) {
            return false;
        }
        BlockPos3 drainPos = TinkersRecipeBridge.findLinkedSmelteryDrainPos(
                mc.theWorld, smelteryPos, StationRegistry.get().getStations());
        if (drainPos == null) {
            failureReason = RtsI18n.zhEn(
                    "冶炼炉 @" + smelteryPos + " 残留不兼容流体 " + residualFluid + "，且未找到关联排液口（Seared Drain），请先排空炉缸",
                    "Smeltery @" + smelteryPos + " holds incompatible residual fluid " + residualFluid
                            + " and has no linked Seared Drain to auto-clear it");
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return false;
        }

        int residualMb = Math.max(1, TinkersRecipeBridge.getSmelteryFluidAmount(smTe, residualFluid));
        int cellsNeeded = Math.min(4, Math.max(1, (residualMb + 999) / 1000));
        ItemKey ufcKey = ItemKeyAdapter.getUniversalFluidCellKey();

        Map<ItemKey, Integer> keepMap = new LinkedHashMap<>(primary != null ? primary.consumedInputs : Collections.emptyMap());
        keepMap.put(ufcKey, cellsNeeded);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, primary, keepMap, 3);
        if (deposit != null) {
            deposit.withNextTargetHint(drainPos);
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return true;
        }

        int invEmptyUfc = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        if (invEmptyUfc <= 0) {
            Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
            StorageFetchAction fetchUfc = buildBatchFetchFromDeficits(
                    mc, playerInv, Collections.singletonMap(ufcKey, cellsNeeded),
                    primary != null ? primary.stageIndex : -1);
            if (fetchUfc != null) {
                fetchUfc.withNextTargetHint(drainPos);
                startStep(fetchUfc, -1, false, false, fetchUfc.getChestPos());
                return true;
            }
            if (tryRecycleCells(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) return true;
            failureReason = RtsI18n.zhEn(
                    "冶炼炉 @" + smelteryPos + " 残留不兼容流体 " + residualFluid
                            + "（" + residualMb + " mB），且基地内无空通用流体单元（Universal Fluid Cell）可供自动抽空，请先排空炉缸或补充空通用流体单元",
                    "Smeltery @" + smelteryPos + " holds incompatible residual fluid " + residualFluid
                            + " (" + residualMb + " mB) and no empty Universal Fluid Cell is available to auto-drain it");
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return false;
        }

        GtnhRtsMod.LOG.info("[ParallelJob] Auto-draining {} mB incompatible residual {} from Smeltery@{} via Seared Drain@{}",
                residualMb, residualFluid, smelteryPos, drainPos);
        TinkersSmelteryAction drainAct =
                TinkersSmelteryAction.createResidualDrainAction(
                                smelteryPos, drainPos, residualFluid)
                        .withNextTargetHint(smelteryPos);
        startStep(drainAct, -1, false, false, drainAct.getCurrentHighlightPos());
        return true;
    }

    private static ProductionPlan.PlannedStage rebindStageStation(ProductionPlan.PlannedStage stage, WorldStation newStation) {
        if (stage == null || newStation == null || stage.station == newStation) return stage;
        if (stage.station != null && stage.station.pos.equals(newStation.pos)
                && stage.station.type == newStation.type) {
            return stage;
        }
        return new ProductionPlan.PlannedStage(
                stage.stageIndex, stage.recipe, newStation, stage.batches,
                stage.expectedOutputCount, stage.consumedInputs, stage.requiredTools, stage.dependsOn);
    }

    private static boolean exceedsSingleblockLoadCapacity(ProductionPlan.PlannedStage stage, WorldStation assigned) {
        if (stage == null) return false;
        int distinctSolids = StageMetrics.machineSolidInputs(stage.recipe, stage.consumedInputs) + stage.requiredTools.size();
        var inventoryOnly = stage.recipe.inventoryOnlyContainer();
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            ItemKey k = e.getKey();
            int qty = e.getValue() != null ? e.getValue() : 0;
            if (k == null || qty <= 0 || k.isSmelteryFluid()) continue;
            if (k.isFluid()) {
                if (qty > (assigned == null ? 16000 : assigned.inputFluidVolume(16000))) return true;
            } else {
                if (inventoryOnly != null && inventoryOnly.accepts(k)) continue;
                int maxStack = Math.max(1, ProductionPlanner.estimateMaxStackSize(k));
                if (qty > maxStack) return true;
            }
        }
        if (assigned != null && assigned.type == StationType.GT_SINGLEBLOCK
                && distinctSolids > assigned.getItemInputSlots()) {
            return true;
        }
        return false;
    }

    private double findNearestParallelizableWorkDist(Minecraft mc, BlockPos3 fromPos, int excludeStageIdx) {
        double nearest = Double.POSITIVE_INFINITY;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.stage.stageIndex == excludeStageIdx) continue;
            if (r.isReadyForVisit(mc, jobTick) || r.estimateRemainingTicks(jobTick) <= 25L) {
                double d = computeCollectDistanceBlocks(r, fromPos);
                if (d < nearest) nearest = d;
            }
        }
        if (runningStages.size() + 1 < MAX_CONCURRENT_MACHINES) {
            Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == excludeStageIdx || completedStages[i]
                        || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) {
                    continue;
                }
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                // 纯 2x2 随身合成不依赖外部机器读秒，因此离开一台高速机器
                // 稍后再回来重开其 GUI 并不能节省任何并行机器时间。
                if (s.station == null && s.recipe.isCraftingRecipe()) continue;
                if (!areDependenciesComplete(s) || isAnyToolLocked(s.requiredTools)) continue;
                if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
                WorldStation ws = s.station != null ? findFreeCompatibleStation(s, fromPos) : null;
                if (s.station != null && ws == null) continue;
                if (ws != null) {
                    double d = fromPos != null ? Math.sqrt(ws.pos.distSq(fromPos)) : 0.0D;
                    if (d < nearest) nearest = d;
                }
            }
        }
        return nearest;
    }

    private static boolean hasSpaceForCraftOutput(Minecraft mc, ProductionPlan.PlannedStage stage, int emptySlots) {
        ItemKey output = stage.recipe.primaryOutput;
        ItemStack sample = ItemKeyAdapter.toStack(output);
        if (sample == null) return false;
        long space = (long) emptySlots * sample.getMaxStackSize();
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (space >= stage.expectedOutputCount) return true;
            if (stack != null && stack.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(sample, stack)) {
                space += Math.max(0, stack.getMaxStackSize() - stack.stackSize);
            }
        }
        return space >= stage.expectedOutputCount;
    }

    private void offloadAndResume(Minecraft mc, IExecutionStep next, WorldStation station) {
        stepToResume = new SuspendedStep(next, activeStepStageIdx, station);
        offloadForFetchStage = activeStepStageIdx;
        activeStep = null;
        activeStepStageIdx = -1;
        highlightedTarget = null;
        continueOffloadForFetch(mc);
    }

    private void continueOffloadForFetch(Minecraft mc) {
        if (offloadForFetchStage >= 0 && offloadForFetchStage < plan.stages.size()) {
            ProductionPlan.PlannedStage stage = plan.stages.get(offloadForFetchStage);
            ActiveMachineRun run = runningStages.get(offloadForFetchStage);
            Map<ItemKey, Integer> keep = run == null ? stage.consumedInputs : run.getRemainingTopUpDeficits();
            int available = isWaterFill(stage) ? ProductionInventory.freeBackpackSlots(mc.thePlayer.inventory.mainInventory)
                    : ProductionInventory.freeSlots(mc);
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, stage, keep, Math.max(4, available + 1));
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
        }
        pauseForFetchSpace(mc);
    }

    private void pauseForFetchSpace(Minecraft mc) {
        stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                TaskReport.join(RtsI18n.zhEn("取料", "Fetching"), JobReports.stage(plan, offloadForFetchStage, null)),
                RtsI18n.zhEn("背包空间不足，无法继续取料", "Not enough inventory space to fetch inputs"),
                RtsI18n.zhEn("背包空位 ", "Free slots ") + ProductionInventory.freeSlots(mc));
        com.rtsforeman.legacy.FailureLog.record(mc, "合成暂停", diagnosticContext(), "背包空间不足，无法继续取料");
        pauseByUser(mc);
        if (mesOrder != null) {
            com.rtsforeman.legacy.craftorder.CraftOrderRuntime.spaceBlocked(mesOrder, mc, spaceProblem);
            return;
        }
        TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                "背包空间不足，已暂停并保留进度。请腾出背包空格或提供可存入的箱子，再点继续。",
                "Inventory cannot fit the next inputs. Free inventory space or provide writable storage, then resume."));
    }

    private void launchPendingStage(Minecraft mc, ProductionPlan.PlannedStage readyToStart, BlockPos3 feet) {
        if (readyToStart.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                && readyToStart.station != null) {
            // 将熔化工序精准路由至其下游浇铸站点所绑定的同一座冶炼炉
            BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, readyToStart);
            launchParallelSmelteryMelts(mc, readyToStart, targetSmeltery != null ? targetSmeltery : readyToStart.station.pos);
            return;
        }
        // 将非机器工序（CRAFTING_STATION、CAULDRON、WATER_SOURCE、TIC_*）动态重绑定至离玩家最近的可用站点。
        if (!readyToStart.recipe.isMachineRecipe()) {
            WorldStation liveStation = findFreeCompatibleStation(readyToStart, feet);
            if (readyToStart.station != null && liveStation == null) {
                if (stickyFetchStageIdx == readyToStart.stageIndex) stickyFetchStageIdx = -1;
                return;
            }
            readyToStart = rebindStageStation(readyToStart, liveStation);
        }

        int neededFetchSlots = estimateInputSlotsNeeded(
                mc, readyToStart.consumedInputs, readyToStart.recipe.isMachineRecipe());
        int minFree = computeMinFreeSlotsForPendingStage(readyToStart, neededFetchSlots);
        // 若玩家随身已集齐首波可流式启动的机器输入且本轮无需再取物，跳过多余卸货直接前往机器装填
        Map<ItemKey, Integer> pendingLiveInv = reservations.playerStock(mc);
        int pendingFreeSlots = ProductionInventory.freeSlots(mc);
        boolean carryingReadyInitialWave = pendingFreeSlots >= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                && canStreamCarriedWaveNow(mc, pendingLiveInv, readyToStart, null);
        StorageFetchAction fetch = createStorageFetchIfNeeded(mc, readyToStart);
        boolean readyToCraft = fetch == null && readyToStart.recipe.isCraftingRecipe()
                && readyToStart.recipe.extraOutputs.isEmpty() && ProductionPlanner.bucketSlotsPerBatch(readyToStart.recipe) == 0
                && hasAllRequiredInputsAndToolsInInventory(pendingLiveInv, readyToStart)
                && hasSpaceForCraftOutput(mc, readyToStart, pendingFreeSlots);
        if (!(readyToCraft || (carryingReadyInitialWave && fetch == null)) || bucketSlotGrowth(readyToStart) > 0) {
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, readyToStart, readyToStart.consumedInputs, minFree);
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            fetch = createStorageFetchIfNeeded(mc, readyToStart);
        }
        if (fetch != null) {
            stickyFetchStageIdx = readyToStart.stageIndex;
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }
        if (stickyFetchStageIdx == readyToStart.stageIndex) {
            stickyFetchStageIdx = -1;
        }

        // 没有生成存取动作，也可能是背包和箱子都满了。
        // 出发前再确认机器能启动至少一批，工作台合成则要备齐全部材料。
        Map<ItemKey, Integer> postFetchLiveInv = reservations.playerStock(mc);
        int postFetchFreeSlots = ProductionInventory.freeSlots(mc);
        boolean readyWithCarriedInputs = readyToStart.recipe.isMachineRecipe()
                ? canStreamCarriedWaveNow(mc, postFetchLiveInv, readyToStart, null)
                : hasAllRequiredInputsAndToolsInInventory(postFetchLiveInv, readyToStart);
        int bucketGrowth = bucketSlotGrowth(readyToStart);
        if (bucketGrowth > 0 && (postFetchFreeSlots < bucketGrowth + FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                || !surplusBucketSlots(mc, readyToStart, readyToStart.consumedInputs).isEmpty())) {
            if (jobTick - lastDepositZeroTick < 100L) return;
            com.rtsforeman.legacy.FailureLog.record(mc, "合成暂停", diagnosticContext(),
                    "桶没有足够的摆放空间 need=" + bucketGrowth + " freeAfterFetch=" + postFetchFreeSlots);
            stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                    TaskReport.stage(readyToStart, plan.stages.size(), readyToStart.station),
                    RtsI18n.zhEn("背包空间不足或有多余的桶", "Insufficient inventory space or extra buckets"),
                    RtsI18n.zhEn("桶增加占位 ", "Additional bucket slots ") + bucketGrowth
                            + RtsI18n.zhEn(" · 当前空位 ", " · Free ") + postFetchFreeSlots);
            pauseByUser(mc);
            if (mesOrder != null) {
                com.rtsforeman.legacy.craftorder.CraftOrderRuntime.spaceBlocked(mesOrder, mc,
                        "桶需要更多背包空间 · " + spaceProblem);
                return;
            }
            TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                    "桶没有足够的摆放空间，已保留合成进度。请腾出背包或仓库空间后继续。",
                    "Not enough room for filled buckets. Free inventory or storage space and resume."));
            return;
        }
        if (!readyWithCarriedInputs) {
            closeOpenCraftingStationIfAny(mc);
            if (capacityBlockedStage == readyToStart.stageIndex || StorageFullGuardPolicy.shouldAbortForFullInventoryAndStorage(
                    false, false, false, postFetchFreeSlots)) {
                offloadForFetchStage = readyToStart.stageIndex;
                continueOffloadForFetch(mc);
                return;
            } else {
                failureReason = RtsI18n.zhEn(
                        "无法从附近存储容器提取工序所需原料（请检查箱子库存与背包空间）：" + readyToStart,
                        "Could not fetch required inputs from nearby storage for stage: " + readyToStart);
                stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                        TaskReport.stage(readyToStart, plan.stages.size(), readyToStart.station),
                        RtsI18n.zhEn("未能从可读仓储取齐原料", "Could not fetch all inputs from readable storage"), "");
            }
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return;
        }

        BlockPos3 postStageHint = resolvePostStageTargetHint(mc, readyToStart);
        if (readyToStart.recipe.kind == RecipeStep.Kind.NASA_T1_WORKBENCH) {
            if (readyToStart.station == null || readyToStart.station.type != StationType.NASA_T1_WORKBENCH) {
                state = State.FAILED;
                failureReason = "Tier 1 NASA workbench not available";
                return;
            }
            closeOpenCraftingStationIfAny(mc);
            startStep(new NasaWorkbenchAction(readyToStart, postStageHint),
                    readyToStart.stageIndex, false, false, readyToStart.station.pos);
            return;
        }

        if (readyToStart.recipe.isTinkersRecipe()) {
            // 缺料时先补齐，避免空跑部件加工台或模具桌。
            Map<ItemKey, Integer> liveInv = reservations.playerStock(mc);
            for (Map.Entry<ItemKey, Integer> req : readyToStart.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                int have = StorageCapacity.countMatching(liveInv, req.getKey());
                if (have < req.getValue()) {
                    closeOpenCraftingStationIfAny(mc);
                    failureReason = "Missing Part Builder material in inventory: " + req.getKey().displayName
                            + " (need " + req.getValue() + ", have " + have + ")";
                    GtnhRtsMod.LOG.warn("[ParallelJob] Aborting Tinkers stage before opening station: {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
            TinkersCraftAction tic =
                    new TinkersCraftAction(readyToStart)
                            .withNextTargetHint(postStageHint);
            startStep(tic, readyToStart.stageIndex, false, false,
                    tic.getStation() != null ? tic.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.isTinkersSmelteryRecipe()) {
            // 若该浇铸工序此前已通过流式泄放提前浇铸了部分或全部批次，则直接结项或仅补浇剩余尾批（并在尾批结束时取回模具）
            if (readyToStart.recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                    || readyToStart.recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN) {
                int alreadyPoured = streamingCastBatchesDone.getOrDefault(readyToStart.stageIndex, 0);
                if (alreadyPoured >= readyToStart.batches) {
                    markStageCompleted(readyToStart.stageIndex);
                    return;
                }
                if (alreadyPoured > 0) {
                    TinkersSmelteryAction remCast =
                            TinkersSmelteryAction.createStreamingCastSlice(
                                            readyToStart, readyToStart.batches - alreadyPoured, true)
                                    .withNextTargetHint(postStageHint);
                    startStep(remCast, readyToStart.stageIndex, false, false, remCast.getCurrentHighlightPos());
                    return;
                }
            }
            String allowedAlloy = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, readyToStart);
            TinkersSmelteryAction sm =
                    new TinkersSmelteryAction(readyToStart)
                            .withAllowedAlloyOutput(allowedAlloy)
                            .withNextTargetHint(postStageHint);
            startStep(sm, readyToStart.stageIndex, false, false, sm.getCurrentHighlightPos());
            return;
        }
        if (readyToStart.recipe.kind == RecipeStep.Kind.CAULDRON_WASH) {
            CauldronWashAction wash =
                    new CauldronWashAction(readyToStart);
            startStep(wash, readyToStart.stageIndex, false, false,
                    wash.getStation() != null ? wash.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == RecipeStep.Kind.WATER_FILL) {
            WaterFillAction wf =
                    new WaterFillAction(readyToStart);
            startStep(wf, readyToStart.stageIndex, false, false,
                    wf.getStation() != null ? wf.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == RecipeStep.Kind.CHISEL) {
            ChiselCraftAction chisel =
                    new ChiselCraftAction(readyToStart);
            startStep(chisel, readyToStart.stageIndex, false, false, null);
            return;
        }
        if (readyToStart.recipe.isProductionLineRecipe()) {
            String mid = readyToStart.recipe.machineId;
            ProductionLine line = null;
            for (ProductionLine cand : ProductionLineStore.get().getAllLines()) {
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
            ProductionLineAction pla =
                    new ProductionLineAction(
                            run, line, ProductionLineAction.Mode.LOAD_ONLY)
                            .withNextTargetHint(postStageHint);
            startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            return;
        }
        if (!readyToStart.recipe.isMachineRecipe()) {
            boolean reuseOpen = openCraftingStationPos != null
                    && readyToStart.station != null
                    && openCraftingStationPos.equals(readyToStart.station.pos)
                    && HeadlessContainerHelper.getOpenServerContainer(mc) != null;
            boolean keepOpenNext = hasImmediateNextCraftAtSameStation(mc, readyToStart);
            CraftStationAction craft = new CraftStationAction(readyToStart, reuseOpen, keepOpenNext)
                    .withNextTargetHint(keepOpenNext ? null : postStageHint);
            if (!reuseOpen) {
                closeOpenCraftingStationIfAny(mc);
            }
            openCraftingStationPos = (keepOpenNext && readyToStart.station != null) ? readyToStart.station.pos : null;
            startStep(craft, readyToStart.stageIndex, false, false,
                    craft.getStation() != null ? craft.getStation().pos : null);
            return;
        }

        WorldStation assigned = findFreeCompatibleStation(readyToStart, feet);
        if (assigned == null) {
            // 原机器被占用且找不到兼容的空闲机器时，等下一轮再试。
            if (readyToStart.station != null && (dispatch.isOccupied(readyToStart.station.pos)
                    || dispatch.waitingForPeer && readyToStart.recipe.isMachineRecipe())) {
                return;
            }
            // 玩家可能在规划完成后调整了机器黑名单或白名单。
            if (readyToStart.station != null && !MachineDispatch.isStationRuntimePermitted(readyToStart.station, feet)) {
                failureReason = RtsI18n.zhEn(
                        "目标工作站已被黑名单/白名单禁用且无可用替代机器: ",
                        "Assigned station is blocked by blacklist/whitelist and no compatible alternative is available: ")
                        + readyToStart.station.displayName + " @" + readyToStart.station.pos;
                state = State.FAILED;
                return;
            }
            if (readyToStart.recipe.usesReusableInputs()) {
                failureReason = "没有具备所需非消耗材料的可用设备，已停止投料";
                state = State.FAILED;
                return;
            }
            assigned = readyToStart.station;
        }
        BlockPos3 postMachineHint = peekNextReadyPendingStationPos(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        if (postMachineHint == null) {
            postMachineHint = postStageHint;
        }
        // 模式 1（单机显式 I/O 代理产线）：若分配的机器绑定了显式代理产线，
        // 始终通过其 INPUT_PORT / OUTPUT_PORT 配合客户端 VirtualMachineShadow 进行路由。
        ProductionLine singleProxy = assigned != null
                ? ProductionLineStore.get().findSingleMachineProxy(assigned.pos)
                : null;
        if (singleProxy != null) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            run.boundLine = singleProxy;
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching SINGLE_MACHINE_PROXY '{}' on {}@{}: {}",
                    singleProxy.name, assigned.displayName, assigned.pos, readyToStart);
            if (!singleProxy.inputPorts.isEmpty()) {
                ProductionLineAction pla =
                        new ProductionLineAction(
                                run, singleProxy, ProductionLineAction.Mode.LOAD_ONLY)
                                .withNextTargetHint(postMachineHint);
                startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            } else {
                // 单边外置出料口：进料直连机器，收货走绑定出料箱。
                reserveSiblingFluids(run);
                Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(readyToStart.stageIndex);
                if (assigned.type == StationType.GT_MULTIBLOCK) {
                    MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY, prot);
                    startStep(mb, readyToStart.stageIndex, true, false, mb.getCurrentHighlightPos());
                } else {
                    MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, prot)
                            .withNextTargetHint(postMachineHint);
                    startStep(mp, readyToStart.stageIndex, true, false, mp.getStation().pos);
                }
            }
            return;
        }
        if (assigned != null && assigned.type == StationType.RAILCRAFT_COKE_OVEN
                && readyToStart.recipe.primaryOutput.isFluid() && readyToStart.expectedOutputCount % 1000 != 0) {
            int remainder = readyToStart.expectedOutputCount % 1000;
            if (FluidContainers.usableDrainContainers(mc, readyToStart.recipe.primaryOutput, remainder,
                    reservations.reservedSolidItems()) == 0) {
                failureReason = "焦炉投料前检查 @" + assigned.pos + "，收取剩余 " + remainder
                        + " mB 需要可部分装液的空容器（如通用流体单元），请准备后继续";
                state = State.FAILED;
                return;
            }
        }
        boolean isMultiblock = assigned != null && assigned.type == StationType.GT_MULTIBLOCK;
        boolean producesHotUnprotected = HotItemSafetyHelper.stageProducesHotItem(readyToStart)
                && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        int estTicksOnAssigned = assigned != null
                ? WorldStation.estimateDurationTicksOn(assigned, readyToStart.recipe, readyToStart.batches)
                : readyToStart.estimatedDurationTicks();
        boolean isChanced = readyToStart.recipe.outputChance < 10000;
        // 若因不可堆叠流体桶槽位封顶导致当前随身仅携带部分波次原料，强制视同超出单次装填容量（走 LOAD_ONLY 立即返程续取下一波）
        boolean partialStreamingWave = !hasAllRequiredInputsInInventory(
                reservations.playerStock(mc), readyToStart);
        boolean exceedsSingleLoad = exceedsSingleblockLoadCapacity(readyToStart, assigned) || partialStreamingWave;
        double nearestAltDist = findNearestParallelizableWorkDist(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        boolean hasAltWork = Double.isFinite(nearestAltDist);
        boolean runAsync = TravelAwareDispatchPolicy.shouldRunAsync(
                isMultiblock, producesHotUnprotected, isChanced, exceedsSingleLoad,
                estTicksOnAssigned, hasAltWork, nearestAltDist);

        if (assigned != null && assigned.type == StationType.GT_SINGLEBLOCK) {
            String outTankFluid = MachineProcessAction.getActualOutputTankFluid(readyToStart.recipe);
            if (outTankFluid != null) {
                dispatch.recordOutputFluid(assigned.pos, outTankFluid);
            }
        }

        if (runAsync) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            if (isMultiblock) dispatch.assignParallelGroup(run, feet);
            reserveSiblingFluids(run);
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching ASYNC ({} concurrent) on {}@{}: {}",
                    runningStages.size(), assigned != null ? assigned.displayName : "?",
                    assigned != null ? assigned.pos : "?", readyToStart);
            Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(readyToStart.stageIndex);
            if (isMultiblock) {
                MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY, prot);
                startStep(mb, readyToStart.stageIndex, true, false, mb.getCurrentHighlightPos());
            } else {
                MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, prot)
                        .withNextTargetHint(postMachineHint);
                startStep(mp, readyToStart.stageIndex, true, false, mp.getStation().pos);
            }
        } else {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            reserveSiblingFluids(run);
            Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(readyToStart.stageIndex);
            MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.FULL, false, prot)
                    .withNextTargetHint(postStageHint);
            startStep(mp, readyToStart.stageIndex, false, false, mp.getStation().pos);
        }
    }

    private void reserveSiblingFluids(ActiveMachineRun run) {
        if (run.remainingFluidsToLoad.isEmpty()) return;
        for (var stage : plan.stages) {
            if (stage.stageIndex == run.stage.stageIndex || completedStages[stage.stageIndex]) continue;
            var active = runningStages.get(stage.stageIndex);
            var remaining = active == null ? stage.consumedInputs : active.remainingFluidsToLoad;
            for (var key : run.remainingFluidsToLoad.keySet()) {
                int otherNeed = remaining.getOrDefault(key, 0);
                if (otherNeed > 0) {
                    String fn = key.getFluidName().toLowerCase(Locale.ROOT);
                    run.sharedFluidDemand.add(fn);
                    run.sharedFluidDemandMb.merge(fn, otherNeed, Integer::sum);
                }
            }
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
        Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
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
            // 没有隔热装备时，若还要绕路取料，先把高温物品放入缓冲容器。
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

    /** 校验玩家背包快照 {@code playerInv} 是否已备齐工序 {@code s} 的全部固体/流体消耗输入（已抵扣目标机器常备输入槽实量）及必需工具。 */
    private boolean hasAllRequiredInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            ItemKey k = e.getKey();
            int rawNeed = e.getValue() != null ? e.getValue() : 0;
            if (k == null || rawNeed <= 0 || k.isSmelteryFluid()) continue;
            int need = computeNetRequiredAmountAfterStandingTank(s, k, rawNeed);
            if (need <= 0) continue;
            if (k.isFluid()) {
                int haveFluid = FluidContainers.countFluidEquivalentInInventory(playerInv, k.getFluidName());
                if (haveFluid < need) return false;
            } else if (StorageCapacity.countMatching(playerInv, k) < need) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (tool != null && missingCopies(playerInv,s,tool) > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断背包中的高温/深冷危险物品 {@code hotKey} 是否正由当前粘滞分批取物工序或活动步骤作为刚需输入/工具占用，
     * 防止跨箱取齐热锭途中被防烫伤逻辑反复卸回箱子造成死循环。
     */
    private boolean isHotItemReservedByActiveFetchStage(ItemKey hotKey) {
        if (hotKey == null) return false;
        int[] candidateIdxs = new int[]{stickyFetchStageIdx, activeStepStageIdx};
        for (int idx : candidateIdxs) {
            if (idx < 0 || idx >= plan.stages.size() || completedStages[idx] || runningStages.containsKey(idx)) {
                continue;
            }
            ProductionPlan.PlannedStage s = plan.stages.get(idx);
            if (!areDependenciesComplete(s)) continue;
            for (ItemKey in : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, in)) {
                    return true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, tool)) {
                    return true;
                }
            }
        }
        return false;
    }

    // Only eligible physical copies count towards simultaneously occupied tool slots.
    private static int missingCopies(Map<ItemKey,Integer> inventory, ProductionPlan.PlannedStage stage, ItemKey tool) {
        int needed = Collections.frequency(stage.requiredTools,tool);
        if (stage.recipe.usesReusableInputs()) {
            int installed = stage.station == null ? 0 : stage.station.installedInputs().getOrDefault(tool, 0);
            return Math.max(0, needed - installed - StorageCapacity.countMatching(inventory, tool));
        }
        if (!tool.registryId.contains("gt.metatool."))
            return Math.max(0, needed - StorageCapacity.countMatching(inventory,tool));
        var policy = com.rtsforeman.legacy.craftorder.CraftOrderRuntime.runningToolPolicy();
        if (policy == null) return Math.max(0, needed - StorageCapacity.countMatching(inventory,tool));
        for (var e : inventory.entrySet()) {
            if (!e.getKey().matches(tool)) continue;
            int eligible = 0;
            for (var f : e.getKey().tools())
                if (f.uses > 0 && policy.accepts(e.getKey(),f)) eligible += f.copies;
            needed -= Math.min(e.getValue(),eligible);
        }
        return Math.max(0,needed);
    }

    private boolean hasAllNonHotInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() <= 0 || e.getKey().isSmelteryFluid()) continue;
            if (HotItemSafetyHelper.isHotKey(e.getKey())) continue;
            int need = computeNetRequiredAmountAfterStandingTank(s, e.getKey(), e.getValue());
            if (need <= 0) continue;
            if (StorageCapacity.countMatching(playerInv, e.getKey()) < need) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && missingCopies(playerInv,s,tool) > 0) {
                return false;
            }
        }
        return true;
    }

    /** 收取高温产物前，为直接下游工序准备普通材料、工具和背包空间。 */
    private IExecutionStep createDownstreamNonHotPrepStep(Minecraft mc, ActiveMachineRun hotProducer) {
        if (hotProducer == null || hotProducer.stage == null) return null;
        int prodIdx = hotProducer.stage.stageIndex;
        ItemKey hotOut = hotProducer.stage.recipe.primaryOutput;
        BlockPos3 hotCollectHint = resolveCollectTargetPos(hotProducer);
        Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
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
            // 仅当除 hotProducer 以外的所有其他前置依赖均已完成时才提前备料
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
                int netNeed = computeNetRequiredAmountAfterStandingTank(consumer, k, e.getValue());
                if (netNeed <= 0) continue;
                int have = StorageCapacity.countMatching(playerInv, k);
                if (have < netNeed && StorageCapacity.countMatching(totalAvail, k) > have) {
                    missingNonHot.put(k, netNeed - have);
                }
            }
            for (ItemKey tool : consumer.requiredTools) {
                if (tool == null || HotItemSafetyHelper.isHotKey(tool)) continue;
                if (missingCopies(playerInv,consumer,tool) > 0 && missingCopies(totalAvail,consumer,tool) == 0) {
                    missingNonHot.putIfAbsent(tool, missingCopies(playerInv,consumer,tool));
                }
            }
            if (missingNonHot.isEmpty()) continue;
            int minFree = Math.max(4, estimateInputSlotsNeeded(mc, missingNonHot) + 2);
            StorageDepositAction dep = createStorageDepositIfNeeded(mc, consumer, missingNonHot, minFree);
            if (dep != null) {
                if (hotCollectHint != null && !WorldStation.isZeroWalkVirtualStorage(hotCollectHint)) {
                    dep.withNextTargetHint(hotCollectHint);
                }
                GtnhRtsMod.LOG.info("[AntiScald] Freeing slots to pre-fetch non-hot inputs for {} before collecting hot {}",
                        consumer, hotOut.displayName);
                return dep;
            }
            StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, missingNonHot, consumer.stageIndex);
            if (fetch != null) {
                if (hotCollectHint != null && !WorldStation.isZeroWalkVirtualStorage(hotCollectHint)) {
                    fetch.withNextTargetHint(hotCollectHint);
                }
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
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            if (!com.rtsforeman.legacy.world.StorageAccessConfig.get().isStorageWritable(s.pos, null)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (UnifiedStorageBridge.isRestrictedNonDepositTile(te)) continue;
                if (StationRegistry.get().getKnownFreeSlots(s.pos) == 0) continue;
            }
            double d = StationRegistry.effectiveStorageDistSq(s.pos, feet);
            if (d < bestDist) {
                bestDist = d;
                bestChest = s.pos;
            }
        }
        if (bestChest == null) return null;
        return createHotItemOffloadStepAtChest(mc, bestChest, Collections.emptySet());
    }

    /** 创建紧急防烫伤卸货步骤，同时显式豁免当前分批取物工序正在凑齐的保留危险物品集 {@code heldForActiveStage}。 */
    private StorageDepositAction createHotItemOffloadStep(Minecraft mc, Set<ItemKey> heldForActiveStage) {
        StorageDepositAction base = createHotItemOffloadStep(mc);
        if (base == null) return null;
        return createHotItemOffloadStepAtChest(mc, base.getChestPos(), heldForActiveStage);
    }

    /** 在指定安全箱处构建仅卸载无防护且未被活动工序占用的危险源的卸货动作（关闭工具去重以免顺带卸掉在用工具）。 */
    private StorageDepositAction createHotItemOffloadStepAtChest(Minecraft mc, BlockPos3 bestChest, Set<ItemKey> heldForActiveStage) {
        // 保护背包中每一件非高温物品、已受玩家护甲/药水保护的物品、以及当前就绪工序正在分批凑齐的刚需物品。
        Set<ItemKey> keepProtected = new HashSet<>();
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k == null) continue;
            boolean unprotectedHazard = HotItemSafetyHelper.isHotItem(st)
                    && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, st);
            boolean heldByActive = false;
            if (heldForActiveStage != null) {
                for (ItemKey held : heldForActiveStage) {
                    if (held != null && (held.matches(k) || k.matches(held))) {
                        heldByActive = true;
                        break;
                    }
                }
            }
            if (!unprotectedHazard || heldByActive) {
                keepProtected.add(k);
            }
        }
        return new StorageDepositAction(bestChest, keepProtected, 36).withDeduplicateKeptTools(false);
    }

    private void monitorSuspendedFurnaces(Minecraft mc) {
        if (userPaused || !furnaceSuspended) return;
        if (runningStages.isEmpty()) {
            resumeFromPause();
            return;
        }
        // 每 10 tick（0.5 秒）轮询一次燃烧中的熔炉是否完成或预估耗时是否已满，全程不锁定玩家输入控制
        if ((jobTick % 10L) != 0L) return;
        boolean anyStillWorking = false;
        long maxRemTicks = 0L;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r == null) continue;
            if (r.isWorkingInWorld(mc) || r.isProductionLineRun()) {
                anyStillWorking = true;
            }
            long rem = r.estimateRemainingTicks(jobTick);
            if (rem > maxRemTicks) {
                maxRemTicks = rem;
            }
        }
        if (maxRemTicks <= 0L) {
            furnaceOvertimeSuspendedTicks += 10;
        } else {
            furnaceOvertimeSuspendedTicks = 0;
        }
        // 一旦所有熔炉均已停火完工，或预估烧制耗时归零后超时满阈值，无需等待人工按键即自动唤醒继续收集产物
        if (FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                userPaused, furnaceSuspended, anyStillWorking, maxRemTicks, furnaceOvertimeSuspendedTicks)) {
            resumeFromPause();
            String msg = RtsI18n.zhEn(
                    "熔炉/机器烧制就绪，已自动继续收集产物",
                    "Furnace/machine smelting ready; auto-resuming collection");
            try {
                if (mc != null && mc.thePlayer != null) {
                    mc.thePlayer.playSound("random.orb", 0.55F, 1.25F);
                }
            } catch (Throwable ignored) {}
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("烧制继续", "Smelting Resumed"),
                    msg,
                    "ok");
            Builder3DHud.postGlobalToast(msg);
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
            GtnhRtsMod.LOG.info("[ParallelJob] Auto-resumed suspended furnace run(s) (anyStillWorking={}, maxRemTicks={}, overtimeTicks={})",
                    anyStillWorking, maxRemTicks, furnaceOvertimeSuspendedTicks);
        }
    }

    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs) {
        return estimateInputSlotsNeeded(mc, reqs, false);
    }

    /**
     * 结合存储容器内真实容器规格（如不可堆叠水陶桶 vs 64 堆叠流体单元）估算本轮缺口所需的背包输入槽位数，
     * 并对可流式分波次装填的机器工序施加单波次槽位上限封顶。
     */
    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs, boolean streamableMachineOrCollect) {
        if (reqs == null || reqs.isEmpty()) return 0;
        Map<ItemKey, Integer> inv = reservations.playerStock(mc);
        int slots = 0;
        for (Map.Entry<ItemKey, Integer> e : reqs.entrySet()) {
            if (e.getKey().isSmelteryFluid()) continue;
            int deficit = e.getValue() - StorageCapacity.countMatching(inv, e.getKey());
            if (deficit <= 0) continue;
            // 按仓储内真实流体容器堆叠上限（如水陶桶为 1、单元为 64）与单件毫桶容量计算槽位数并做单波次封顶
            int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, null, null, e.getKey());
            int maxStack = Math.max(1, spec[0]);
            int unit = e.getKey().isFluid() ? Math.max(1, spec[1]) : 1;
            int items = (deficit + unit - 1) / unit;
            slots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        return FetchCapacityPolicy.clampSingleWaveSlotEstimate(slots, streamableMachineOrCollect);
    }

    private MultiblockBatch groupForFetch(int index, BlockPos3 feet) {
        if (index < 0 || index >= plan.stages.size()) return null;
        ActiveMachineRun active = runningStages.get(index);
        if (active != null) return active.parallel;
        var stage = plan.stages.get(index);
        if (stage.station == null || stage.station.type != StationType.GT_MULTIBLOCK
                || !FluidContainers.stageConsumesFluid(stage)) return null;
        return dispatch.planGroup(stage, findFreeCompatibleStation(stage, feet), feet);
    }

    private void startStep(IExecutionStep step, int stageIdx, boolean isLoad, boolean isCollect, BlockPos3 highlight) {
        if (step instanceof StorageFetchAction fetch) {
            BlockPos3 cpos = fetch.getChestPos();
            if (fetch.getRequestingStage() >= 0 && fetch.getRequestingStage() < plan.stages.size() && fetch.hasFluidRequest()) {
                int index = fetch.getRequestingStage();
                var group = groupForFetch(index, InputOverrideHandler.getPlayerFeet(Minecraft.getMinecraft().thePlayer));
                fetch.planFluidPortions(plan.stages.get(index), group);
            }
            if (cpos != null) currentSweepVisitedChests.add(cpos);
            if (currentSweepStops <= 0) currentSweepStops = 1;
        } else {
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
        }
        if (openCraftingStationPos != null) {
            boolean reusing = (step instanceof CraftStationAction)
                    && ((CraftStationAction) step).isReusingAlreadyOpen()
                    && ((CraftStationAction) step).getStation() != null
                    && openCraftingStationPos.equals(((CraftStationAction) step).getStation().pos);
            if (!reusing) {
                closeOpenCraftingStationIfAny(Minecraft.getMinecraft());
            }
        }
        cellsBeforeOutput = stageIdx >= 0 && step instanceof IExecutionStep.FluidCollector
                && (plan.stages.get(stageIdx).recipe.producesFluid()
                        || FluidContainers.stageConsumesFluid(plan.stages.get(stageIdx)))
                ? filledCellCounts(Minecraft.getMinecraft()) : null;
        stepStartedAt = jobTick;
        loggedStuckDepositForCurrentStep = false;
        this.activeStep = step;
        if (step instanceof IExecutionStep.FluidCollector collector) {
            ActiveMachineRun run = collector.getRun();
            run.orderTarget = plan.target;
            run.checkingOldOutputs = !isCollect && !run.loadedOnce && run.boundLine == null;
        }
        this.activeStepStageIdx = stageIdx;
        this.activeStepIsLoad = isLoad;
        this.activeStepIsCollect = isCollect;
        this.highlightedTarget = highlight;
        String extra = step instanceof StorageDepositAction dep
                ? " 模式=" + dep.depositModeLabel()
                        + (dep.getDepositContext().isEmpty() ? "" : " " + dep.getDepositContext())
                : "";
        com.rtsforeman.legacy.FailureLog.event("开始 " + stepContext() + extra + " tick=" + jobTick);
    }

    private void closeOpenCraftingStationIfAny(Minecraft mc) {
        if (openCraftingStationPos != null) {
            openCraftingStationPos = null;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    /**
     * 纯 Java 推演 {@code current} 工序完成后的预期背包库存：必须先扣除 {@code current.consumedInputs}，
     * 再计入 {@code current} 产出的成品，严防共用原料被重复计数。
     */
    public static Map<ItemKey, Integer> computeProjectedInventoryAfterStage(
            Map<ItemKey, Integer> currentInv,
            ProductionPlan.PlannedStage current) {
        Map<ItemKey, Integer> projected = new LinkedHashMap<>();
        if (currentInv != null) {
            for (Map.Entry<ItemKey, Integer> e : currentInv.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    projected.put(e.getKey(), e.getValue());
                }
            }
        }
        if (current == null) return projected;

        // 1. 首先扣除当前工序消耗的输入原料 consumedInputs。
        for (Map.Entry<ItemKey, Integer> consumed : current.consumedInputs.entrySet()) {
            ItemKey reqKey = consumed.getKey();
            int remToDeduct = consumed.getValue() != null ? consumed.getValue() : 0;
            if (reqKey == null || remToDeduct <= 0 || reqKey.isSmelteryFluid()) continue;
            for (Map.Entry<ItemKey, Integer> invEntry : projected.entrySet()) {
                if (remToDeduct <= 0) break;
                int have = invEntry.getValue();
                if (have <= 0) continue;
                if (invEntry.getKey().matches(reqKey) || reqKey.matches(invEntry.getKey())) {
                    int take = Math.min(have, remToDeduct);
                    invEntry.setValue(have - take);
                    remToDeduct -= take;
                }
            }
        }

        // 2. 再计入当前工序完成后获得的主产物与额外非流体副产物
        if (current.recipe.primaryOutput != null
                && !current.recipe.primaryOutput.isFluid()
                && !current.recipe.primaryOutput.isSmelteryFluid()
                && current.expectedOutputCount > 0) {
            projected.merge(current.recipe.primaryOutput, current.expectedOutputCount, Integer::sum);
        }
        for (RecipeStep.ItemAmount ex : current.recipe.extraOutputs) {
            if (ex != null && ex.item != null && ex.count > 0
                    && !ex.item.isFluid() && !ex.item.isSmelteryFluid()) {
                projected.merge(ex.item, ex.count * Math.max(1, current.batches), Integer::sum);
            }
        }
        projected.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
        return projected;
    }

    /**
     * 纯 Java 检查：保持 {@code current.station} 窗口不关，是否能让 {@code plan} 中的至少一道后续合成工序
     * 直接利用 {@code current} 完成后的玩家背包库存立即执行。
     */
    public static boolean canChainNextCraftOnOpenStation(ProductionPlan plan,
                                                         boolean[] completedStages,
                                                         Set<Integer> runningStageIndices,
                                                         ProductionPlan.PlannedStage current,
                                                         Map<ItemKey, Integer> livePlayerInv) {
        if (plan == null || current == null || current.station == null) return false;
        if (current.station.type != StationType.CRAFTING_STATION) return false;
        Map<ItemKey, Integer> projectedInv = computeProjectedInventoryAfterStage(livePlayerInv, current);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == current.stageIndex) continue;
            if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
            if (runningStageIndices != null && runningStageIndices.contains(i)) continue;
            ProductionPlan.PlannedStage next = plan.stages.get(i);
            if (next.recipe.isMachineRecipe() || next.recipe.isTinkersRecipe()
                    || next.recipe.isTinkersSmelteryRecipe() || next.recipe.isProductionLineRecipe()
                    || !next.recipe.isCraftingRecipe()) {
                continue;
            }
            if (!current.station.supportsMachine(next.recipe.machineId, next.recipe.minTier,
                    next.recipe.requiredHeat, next.recipe.requiresCleanroom)) {
                continue;
            }
            boolean depsOk = true;
            for (int dep : next.dependsOn) {
                if (dep == current.stageIndex) continue;
                if (dep < 0 || completedStages == null || dep >= completedStages.length || !completedStages[dep]) {
                    depsOk = false;
                    break;
                }
            }
            if (!depsOk) continue;
            boolean invReady = true;
            for (Map.Entry<ItemKey, Integer> req : next.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                if (StorageCapacity.countMatching(projectedInv, req.getKey()) < req.getValue()) {
                    invReady = false;
                    break;
                }
            }
            if (!invReady) continue;
            for (ItemKey tool : next.requiredTools) {
                if (tool != null && missingCopies(projectedInv,next,tool) > 0) {
                    invReady = false;
                    break;
                }
            }
            if (invReady) return true;
        }
        return false;
    }

    private boolean hasImmediateNextCraftAtSameStation(Minecraft mc, ProductionPlan.PlannedStage current) {
        if (current == null || current.station == null) return false;
        Map<ItemKey, Integer> liveInv = reservations.playerStock(mc);
        return canChainNextCraftOnOpenStation(plan, completedStages, runningStages.keySet(), current, liveInv);
    }

    private boolean cellBootstrapPending() {
        return plan.fluidCellBootstrapStageIndex >= 0
                && !completedStages[plan.fluidCellBootstrapStageIndex];
    }

    private ActiveMachineRun pickBestReadyCollect(Minecraft mc, BlockPos3 feet) {
        boolean ufcPending = cellBootstrapPending();
        Map<ItemKey, Integer> reserved = null;
        Map<ItemKey, Integer> drainCounts = new HashMap<>();
        boolean forceUnblockIdle = idleFinishedRunningTicks >= 40;
        ActiveMachineRun best = null;
        double bestScore = Double.MAX_VALUE;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.chancedShortfall) continue;
            if (!run.isReadyForVisit(mc, jobTick)) continue;
            // 防烫伤门控：若该运行实例产出高温热锭且玩家缺乏隔热防护，
            // 仅当下游真空冷冻机或非抽屉普通箱子处于空闲可立即接收状态时才允许前往收取。
            if (!run.isComplete() && HotItemSafetyHelper.stageProducesHotItem(run.stage)
                    && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                    && !hasImmediateHotDestination(mc, feet, run.stage.recipe.primaryOutput)) {
                continue;
            }
            boolean needsTopUp = run.hasRemainingInputsToLoad();
            if (run.prioritizeOutputVisit(jobTick) && (!ufcPending || !run.stage.recipe.primaryOutput.isFluid())) return run;
            boolean producesFluid = run.stage.recipe.producesFluid();
            boolean isBoot = isBootstrapStage(run.stage);
            boolean primaryIsFluid = run.stage.recipe.primaryOutput != null && run.stage.recipe.primaryOutput.isFluid();
            int remPrimaryFluidMb = primaryIsFluid ? Math.max(1, run.stage.expectedOutputCount - run.collectedOutput) : 0;
            int usableCells = 0;
            if (producesFluid && primaryIsFluid && !run.isComplete() && !isBoot && !run.isProductionLineRun()) {
                if (reserved == null) reserved = reservations.reservedSolidItems();
                ItemKey output = run.stage.recipe.primaryOutput;
                Integer cached = remPrimaryFluidMb >= 1000 ? drainCounts.get(output) : null;
                if (cached == null) {
                    cached = FluidContainers.usableDrainContainers(mc, output, remPrimaryFluidMb, reserved);
                    if (remPrimaryFluidMb >= 1000) drainCounts.put(output, cached);
                }
                usableCells = cached;
                // Permit one idle probe for direct/adjacent output. After a confirmed shortage,
                // wait for supplies instead of reopening the same full tank.
                if (usableCells == 0 && run.waitingForCellsVisits > 0 && !run.outputBlockedByInventory) continue;
                if (!CollectEligibilityPolicy.canVisitForCollect(needsTopUp, false, true, remPrimaryFluidMb,
                        usableCells, 0, false, ufcPending, forceUnblockIdle)) continue;
            }
            boolean finished = run.isProductionLineRun() || !run.isWorkingInWorld(mc);
            double dist = computeCollectDistanceBlocks(run, feet);
            if (!Double.isFinite(dist)) dist = 0.0;

            // 通用流体单元（UFC）银行家算法优先级评分：
            // 1. UFC 初始制作启动工序（-1000）
            // 2. 倾倒剩余输入/流体并释放空单元的补料访问（-500）
            // 3. 固体产出工序（无需消耗 UFC，且能立即腾出机器）（-400）
            // 4. 已部分排液、且可用现有兼容容器排完的流体工序（-350）
            // 5. 可一次性排完、且完成后能立即解锁就绪下游消费工序或释放紧缺站点的流体工序（-300）
            // 6. 其他可一次性排完的流体工序（所需空单元越少越优先）（-150 + cells*5）
            // 7. 现有兼容容器不足以一次收完的大流体工序（+600 + cells*10）
            double score;
            if (isBoot) {
                score = -1000.0;
            } else if (needsTopUp) {
                score = -500.0;
            } else if (!producesFluid || !primaryIsFluid) {
                score = -400.0;
            } else {
                int remMb = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
                int cellsToFinish = (remMb + 999) / 1000;
                if (cellsToFinish <= usableCells) {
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
     * 银行家算法辅助判断：完成 {@code stageIdx}（并释放 {@code freedStation}）后，
     * 是否能立即解锁某道下游工序（尤其是消费流体后可回笼空 UFC 的下游工序）。
     */
    private boolean wouldCompletionUnblockReadyConsumer(int stageIdx, WorldStation freedStation) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            // 情形 1：其余前置依赖均已完成的直接下游依赖工序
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
            // 情形 2：所有前置依赖均已完成、正排队等待 freedStation 空出的流体消费工序（如忙碌的 LCR / 蒸馏室）
            if (freedStation != null && FluidContainers.stageConsumesFluid(s) && areDependenciesComplete(s)
                    && StationSelectionPolicy.canPeerStationExecuteStage(freedStation, s)) {
                return true;
            }
        }
        return false;
    }

    private ProductionPlan.PlannedStage pickBestReadyPendingStage(Minecraft mc, BlockPos3 feet, boolean machinesOnly) {
        return pickBestReadyPendingStage(mc, feet, machinesOnly, false);
    }

    private ProductionPlan.PlannedStage pickBestReadyPendingStage(Minecraft mc, BlockPos3 feet,
                                                                boolean machinesOnly, boolean bootstrapOnly) {
        Map<ItemKey, Integer> playerInv = reservations.playerStock(mc);
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
        int totalEmptyUfc = FluidContainers.countTotalEmptyUniversalCells(mc);
        boolean useBucketsFirst = hasBucketWaveInHand(playerInv);
        int bestBucketPriority = Integer.MAX_VALUE;
        boolean lowOnEmptyCells = totalEmptyUfc < 24;
        boolean veryLowOnEmptyCells = totalEmptyUfc < 16;

        // 分配新机器时要扣除运行中机器的蒸汽和 EU 消耗。
        GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        if (!runningStages.isEmpty() && mc.theWorld != null) {
            powerBudget = GtMachineInspector.inspectPowerBudget(
                    mc.theWorld, feet, RtsConfig.stationScanRadius);
        }
        int runningSteamLt = 0;
        long runningEuT = 0L;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.assignedStation == null || run.stage == null) continue;
            runningSteamLt += GtMachineInspector.estimateSteamDemandLt(run.assignedStation);
            int tierEu = run.stage.recipe.minTier > 0 ? (8 << (2 * Math.min(run.stage.recipe.minTier, 6))) : 0;
            runningEuT += GtMachineInspector.estimateElectricDemandEuT(run.assignedStation, tierEu);
        }

        ProductionPlan.PlannedStage best = null;
        double bestScore = Double.MAX_VALUE;

        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (bootstrapOnly && !isBootstrapStage(s)) break;
            if (machinesOnly && !s.recipe.isMachineRecipe()) continue;
            if (!areDependenciesComplete(s)) continue;
            WorldStation freeStation = (s.station != null || (openCraftingStationPos != null && s.recipe.isCraftingRecipe()))
                    ? findFreeCompatibleStation(s, feet)
                    : null;
            if (s.station != null && freeStation == null) continue;
            if (freeStation != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                int candSteamLt = GtMachineInspector.estimateSteamDemandLt(freeStation);
                int candTierEu = s.recipe.minTier > 0 ? (8 << (2 * Math.min(s.recipe.minTier, 6))) : 0;
                long candEuT = GtMachineInspector.estimateElectricDemandEuT(freeStation, candTierEu);
                if (!GtMachineInspector.canDispatchWithinPowerBudget(
                        runningSteamLt, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        runningEuT, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)) {
                    if (powerWait == null) {
                        long steam = powerBudget.activeSteamGenLt > 0 ? powerBudget.activeSteamGenLt : powerBudget.ratedSteamGenLt;
                        long eu = powerBudget.ratedEuGenPerTick;
                        boolean steamLimited = candSteamLt > 0 && runningSteamLt > 0 && runningSteamLt + candSteamLt > steam;
                        powerWait = JobReports.budget(plan, s, freeStation,
                                steamLimited ? runningSteamLt + candSteamLt : runningEuT + candEuT,
                                steamLimited ? steam : eu + (powerBudget.totalStoredEu >= 32768L ? eu / 2 : 0),
                                steamLimited ? "L/t" : "EU/t");
                    }
                    continue;
                }
                if (candSteamLt > 0 && runningSteamLt > 0 && freeStation.type == StationType.GT_SINGLEBLOCK) {
                    int liveBuf = GtMachineInspector.readLiveSteamBufferLt(mc.theWorld, freeStation.pos);
                    if (liveBuf >= 0 && liveBuf < 12000) {
                        if (powerWait == null) powerWait = new TaskReport(TaskReport.State.WAITING, JobReports.target(plan),
                                TaskReport.stage(s, plan.stages.size(), freeStation),
                                RtsI18n.zhEn("蒸汽缓存 ", "Steam buffer ") + liveBuf + " / 12000 L",
                                RtsI18n.zhEn("等待蒸汽补充，检查锅炉、管道和阀门", "Check boiler, pipes and valves"),
                                RtsI18n.zhEn("并行投料暂缓", "Parallel load deferred"));
                        continue;
                    }
                }
            }
            if (s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null) {
                // 解析下游浇铸站点绑定的目标冶炼炉，且仅当存在独立（非自身下游）工序即将消耗冲突液体时才暂缓投炉；
                // 若属无人认领的历史冲突残液则直接放行，交由 launchParallelSmelteryMelts 自动派发排液口抽空
                BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, s);
                BlockPos3 smPos = targetSmeltery != null ? targetSmeltery : s.station.pos;
                TileEntity smTe = mc.theWorld.getTileEntity(smPos.x, smPos.y, smPos.z);
                int cap = TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                if (countCurrentlyMeltingItemsOn(smPos) >= cap) continue;
                String sFluid = s.recipe.primaryOutput.getSmelteryFluidName();
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Map<String, Integer> curSmelteryFluids = TinkersRecipeBridge.smelteryAmounts(smTe);
                // 收集同一冶炼炉上仍在加热熔化中的波次流体，仅在存在独立（非当前工序自身下游）冲突工作时才暂缓派发
                Set<String> activeWaveFluids = new HashSet<>();
                for (ActiveSmelteryMelt am : activeSmelteryMelts.values()) {
                    if (am.waveMelting && smPos.equals(am.smelteryPos) && am.fluidName != null) {
                        String mf = am.fluidName.toLowerCase(Locale.ROOT);
                        curSmelteryFluids.put(mf, Integer.MAX_VALUE);
                        activeWaveFluids.add(mf);
                    }
                }
                List<TinkersRecipeBridge.AlloyReactionRule> possible = TinkersRecipeBridge.applicableAlloys(
                        curSmelteryFluids, sFluid, s.expectedOutputCount, sAllowed);
                if (!possible.isEmpty() && SmelteryMeltGuardPolicy.hasIndependentBlockingSmelteryWork(
                        plan, completedStages, activeWaveFluids, curSmelteryFluids.keySet(), smPos, s.stageIndex,
                        sFluid, sAllowed, possible)) {
                    continue;
                }
            }
            if (isAnyToolLocked(s.requiredTools)) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;

            boolean isBoot = isBootstrapStage(s);
            boolean isMb = freeStation != null && freeStation.type == StationType.GT_MULTIBLOCK;
            boolean isSmelteryMelt = s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT;
            boolean alreadyInHand = hasInputsPhysicallyAvailable(playerInv, s);
            boolean isSticky = (stickyFetchStageIdx >= 0 && i == stickyFetchStageIdx);
            boolean usesOpenCraft = openCraftingStationPos != null && freeStation != null
                    && openCraftingStationPos.equals(freeStation.pos) && alreadyInHand;
            boolean consumesFluid = FluidContainers.stageConsumesFluid(s);
            boolean pureFluidProducer = s.recipe.producesFluid() && !consumesFluid;
            int estTicks = freeStation != null
                    ? WorldStation.estimateDurationTicksOn(freeStation, s.recipe, s.batches)
                    : s.estimatedDurationTicks();
            int cpTicks = plan.getCriticalPathTicks(s.stageIndex);
            double dist = (freeStation != null && !usesOpenCraft) ? Math.sqrt(freeStation.pos.distSq(feet)) : 0.0;

            // 关键路径优先评分 + 粘性多箱连续取物与已打开工作站连续复用：
            double criticalPathBonus = Math.min(1400.0, cpTicks * 0.25 + estTicks * 0.35);
            double score = (isBoot ? -1600.0 : 0.0)
                    - criticalPathBonus
                    + (usesOpenCraft ? -1800.0 : 0.0)
                    + (isSticky ? -550.0 : 0.0)
                    + (consumesFluid ? (lowOnEmptyCells ? -900.0 : -300.0) : 0.0)
                    + (veryLowOnEmptyCells && pureFluidProducer && cpTicks < 600 ? 250.0 : 0.0)
                    + (isMb ? -1000.0 : 0.0)
                    + (isSmelteryMelt ? -450.0 : 0.0)
                    + (alreadyInHand ? -220.0 : 0.0)
                    + i * 0.25
                    + dist * 1.2;
            int bucketPriority = 0;
            if (useBucketsFirst) {
                int growth = bucketSlotGrowth(s);
                if (growth < 0 && alreadyInHand) bucketPriority = -1;
                else if (growth > 0) bucketPriority = 1;
            }
            if (bucketPriority < bestBucketPriority || (bucketPriority == bestBucketPriority && score < bestScore)) {
                bestBucketPriority = bucketPriority;
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private WorldStation findFreeCompatibleStation(ProductionPlan.PlannedStage stage, BlockPos3 feet) {
        return dispatch.findFree(stage, feet, openCraftingStationPos);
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

    private boolean isAnyToolLocked(List<ItemKey> tools) {
        for (ItemKey t : tools) {
            for (ActiveMachineRun r : runningStages.values()) {
                if (r.locksTool(t)) return true;
            }
        }
        return false;
    }

    /** 提取工序首个消耗性流体输入的流体注册名（用于单方块输入槽亲和度选机，无流体输入则返回 null）。 */
    /** 按空闲机器的实际坐标分配输入槽已有的流体，优先满足正在取料和已经就绪的工序。 */
    private Map<Integer, Map<String, Integer>> getStandingInputFluidCredits() {
        if (cachedStandingCreditsTick == jobTick && cachedStandingFluidCredits != null) {
            return cachedStandingFluidCredits;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            cachedStandingCreditsTick = jobTick;
            cachedStandingFluidCredits = Collections.emptyMap();
            return cachedStandingFluidCredits;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<Integer> orderedStages = new ArrayList<>(plan.stages.size());
        Set<Integer> seenStages = new HashSet<>();
        if (stickyFetchStageIdx >= 0 && stickyFetchStageIdx < plan.stages.size()
                && !completedStages[stickyFetchStageIdx]
                && !runningStages.containsKey(stickyFetchStageIdx)) {
            orderedStages.add(stickyFetchStageIdx);
            seenStages.add(stickyFetchStageIdx);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || seenStages.contains(i)) continue;
            if (areDependenciesComplete(plan.stages.get(i))) {
                orderedStages.add(i);
                seenStages.add(i);
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || seenStages.contains(i)) continue;
            orderedStages.add(i);
            seenStages.add(i);
        }

        Map<BlockPos3, Map<String, Integer>> availableByStationFluid = new LinkedHashMap<>();
        Set<BlockPos3> probedStations = new HashSet<>();
        Set<BlockPos3> taintedConflictStations = new HashSet<>();
        Map<Integer, Map<String, Integer>> creditsByStage = new LinkedHashMap<>();

        for (int idx : orderedStages) {
            ProductionPlan.PlannedStage s = plan.stages.get(idx);
            if (!s.recipe.isMachineRecipe() || s.station == null || !FluidContainers.stageConsumesFluid(s)) continue;
            WorldStation ws = findFreeCompatibleStation(s, feet);
            if (ws == null || ws.pos == null || ws.type != StationType.GT_SINGLEBLOCK || dispatch.isOccupied(ws.pos)) {
                continue;
            }
            if (ProductionLineStore.get().findSingleMachineProxy(ws.pos) != null) {
                continue;
            }
            if (probedStations.add(ws.pos)) {
                String liveFluid = GtMachineInspector.getSingleblockInputFluidName(mc.theWorld, ws.pos);
                if (liveFluid != null && !liveFluid.isEmpty()) {
                    int liveMb = GtMachineInspector.getSingleblockInputFluidAmount(mc.theWorld, ws.pos, liveFluid);
                    if (liveMb > 0) {
                        Map<String, Integer> tankMap = new LinkedHashMap<>();
                        tankMap.put(liveFluid.trim().toLowerCase(Locale.ROOT), liveMb);
                        availableByStationFluid.put(ws.pos, tankMap);
                    }
                }
            }
            Map<String, Integer> stageFluidNeeds = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey() != null && req.getKey().isFluid() && req.getValue() != null && req.getValue() > 0) {
                    String fn = req.getKey().getFluidName();
                    if (fn != null && !fn.isEmpty()) {
                        stageFluidNeeds.merge(fn.trim().toLowerCase(Locale.ROOT), req.getValue(), Integer::sum);
                    }
                }
            }
            Map<String, Integer> stageCredits = PipedInputFluidPolicy.allocateStageCreditsForStation(
                    availableByStationFluid, taintedConflictStations, ws.pos, stageFluidNeeds);
            if (!stageCredits.isEmpty()) {
                creditsByStage.put(idx, stageCredits);
            }
        }
        cachedStandingCreditsTick = jobTick;
        cachedStandingFluidCredits = creditsByStage.isEmpty() ? Collections.emptyMap() : creditsByStage;
        return cachedStandingFluidCredits;
    }

    /** 计算待启动工序 {@code stage} 在抵扣其目标单方块机器输入槽常备同种流体后的真实净需取料量。 */
    private int computeNetRequiredAmountAfterStandingTank(ProductionPlan.PlannedStage stage, ItemKey key, int rawNeed) {
        if (rawNeed <= 0 || stage == null || key == null || !key.isFluid()) {
            return Math.max(0, rawNeed);
        }
        if (stage.stageIndex < 0 || stage.stageIndex >= completedStages.length
                || completedStages[stage.stageIndex] || runningStages.containsKey(stage.stageIndex)) {
            return rawNeed;
        }
        String fn = key.getFluidName();
        if (fn == null || fn.isEmpty()) return rawNeed;
        Map<String, Integer> stageCredits = getStandingInputFluidCredits().get(stage.stageIndex);
        if (stageCredits == null || stageCredits.isEmpty()) return rawNeed;
        int credit = stageCredits.getOrDefault(fn.trim().toLowerCase(Locale.ROOT), 0);
        return Math.max(0, rawNeed - Math.max(0, credit));
    }

    private boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s) {
        // 匠魂冶炼炉内的合金会在两种熔融金属进入炉缸的瞬间自动混合生成；
        // 一旦目标合金流体已存在于冶炼炉中，立即放行合金校验工序。
        if (s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY
                && StorageCapacity.countMatching(totalAvail, s.recipe.primaryOutput) >= s.expectedOutputCount) {
            return true;
        }
        for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
            if (req.getValue() <= 0) continue;
            int netNeed = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
            if (netNeed <= 0) continue;
            if (StorageCapacity.countMatching(totalAvail, req.getKey()) < netNeed) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (missingCopies(totalAvail,s,tool) > 0) {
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
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        highlightedTarget = null;
        if (state == State.RUNNING) {
            state = State.CANCELED;
        }
    }

    /** 装水、拌混凝土、做砖共用桶位。输入桶可以在工作台上腾出自己的格子。 */
    static int bucketSlotGrowth(ProductionPlan.PlannedStage stage) {
        int outputs = stage.recipe.primaryOutput.isWaterOrConcreteBucket() ? stage.expectedOutputCount : 0;
        for (RecipeStep.ItemAmount extra : stage.recipe.extraOutputs) {
            if (extra.item.isWaterOrConcreteBucket()) outputs += extra.count * stage.batches;
        }
        int inputs = 0;
        for (Map.Entry<ItemKey, Integer> input : stage.consumedInputs.entrySet()) {
            if (input.getKey().isWaterOrConcreteBucket()) inputs += input.getValue();
        }
        return outputs - inputs;
    }

    private Map<Integer, ItemKey> surplusBucketSlots(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                     Map<ItemKey, Integer> keepInputs) {
        if (stage == null) return Collections.emptyMap();
        Map<ItemKey, Integer> needed = new LinkedHashMap<>();
        int untypedWater = 0;
        if (keepInputs != null) {
            for (Map.Entry<ItemKey, Integer> input : keepInputs.entrySet()) {
                ItemKey key = input.getKey();
                if (key.isWaterOrConcreteBucket()) needed.put(key, input.getValue());
                if ("water".equals(key.getFluidName())) {
                    int water = FluidContainers.waterCarryRequirement(stage, key, input.getValue(), null);
                    untypedWater = (int) ((water + 999L) / 1000);
                }
            }
        }
        int keepLimit = Math.max(0, ProductionPlanner.BUCKETS_PER_WAVE - Math.max(0, bucketSlotGrowth(stage)));
        Map<Integer, ItemKey> bucketSlots = new LinkedHashMap<>();
        ItemStack[] items = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; slot < ProductionInventory.limit(items); slot++) {
            ItemStack st = items[slot];
            if (st == null || st.stackSize <= 0 || st.getMaxStackSize() != 1) continue;
            ItemKey key = ItemKeyAdapter.fromStack(st);
            if (key != null && key.isWaterOrConcreteBucket()) bucketSlots.put(slot, key);
        }
        return selectSurplusBuckets(bucketSlots, needed, untypedWater, keepLimit);
    }

    static Map<Integer, ItemKey> selectSurplusBuckets(Map<Integer, ItemKey> bucketSlots, Map<ItemKey, Integer> inputs,
                                                      int untypedWater, int keepLimit) {
        Map<Integer, ItemKey> excess = new LinkedHashMap<>();
        Map<ItemKey, Integer> needed = new LinkedHashMap<>(inputs);
        int kept = 0;
        for (Map.Entry<Integer, ItemKey> entry : bucketSlots.entrySet()) {
            int slot = entry.getKey();
            ItemKey key = entry.getValue();
            int required = needed.getOrDefault(key, 0);
            if (required > 0) needed.put(key, required - 1);
            else if (key.isFilledWaterBucket() && untypedWater > 0) untypedWater--;
            else if (slot >= 9) {
                excess.put(slot, key);
                continue;
            }
            kept++;
        }
        Iterator<Integer> optionalSlots = excess.keySet().iterator();
        while (kept < keepLimit && optionalSlots.hasNext()) {
            optionalSlots.next();
            optionalSlots.remove();
            kept++;
        }
        return excess;
    }

    private String spaceProblem = "背包空间不足，无法自动归仓";

    private StorageDepositAction createStorageDepositIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                              Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        boolean filling = isWaterFill(stage);
        if (mesOrder != null) {
            minFreeSlots = Math.max(4, minFreeSlots);
            spaceProblem = "存储区已满或无可用容器 · 需要 " + minFreeSlots + " 个空位";
        }
        StorageDepositAction deposit = selectStorageDeposit(mc, stage, keepInputs, minFreeSlots, filling);
        return filling && deposit != null ? deposit.forWaterFill() : deposit;
    }

    private boolean isWaterFill(ProductionPlan.PlannedStage stage) {
        return stage != null && (stage.recipe.kind == RecipeStep.Kind.WATER_FILL
                || (stepToResume != null && stepToResume.action() instanceof CauldronWashAction));
    }

    private StorageDepositAction selectStorageDeposit(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                      Map<ItemKey, Integer> keepInputs, int minFreeSlots,
                                                      boolean filling) {
        int freeSlots = filling ? ProductionInventory.freeBackpackSlots(mc.thePlayer.inventory.mainInventory)
                : ProductionInventory.freeSlots(mc);
        if (offloadForFetchStage < 0 && jobTick - lastDepositZeroTick < 100L) return null;
        Map<Integer, ItemKey> surplusBuckets = surplusBucketSlots(mc, stage, keepInputs);
        if (freeSlots >= minFreeSlots && surplusBuckets.isEmpty()) return null;

        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();

        // 取存保护对称性：始终保护 plan.target、当前工序输入/工具，以及当前工序与所有并行运行中涉液机器所需的空排液容器。
        Set<ItemKey> immediateKeep = new HashSet<>();
        if (keepInputs != null) immediateKeep.addAll(keepInputs.keySet());
        if (stage != null) immediateKeep.addAll(stage.requiredTools);
        immediateKeep.addAll(reservations.protectedDrainContainers(stage, false));
        if (filling && stage.recipe.kind == RecipeStep.Kind.CAULDRON_WASH) {
            // 炼药锅按背包成品的增量计数，续洗前不要存走洗好的矿或补水用的空桶。
            immediateKeep.add(stage.recipe.primaryOutput);
            immediateKeep.add(ItemKey.of("minecraft:bucket"));
            immediateKeep.add(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired"));
        }
        // 收料已实测无空位时，先前收好的成品也可以归仓；当前投料和工具仍在保留名单内。
        boolean storingFinishedOutput = offloadForFetchStage >= 0 && !filling
                && (stepToResume != null || runningStages.containsKey(offloadForFetchStage));
        if (!storingFinishedOutput && plan.target != null
                && (HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                        || !HotItemSafetyHelper.isHotKey(plan.target))) {
            immediateKeep.add(plan.target);
        }

        Set<ItemKey> allUpcomingKeep = new HashSet<>(immediateKeep);
        allUpcomingKeep.addAll(reservations.protectedDrainContainers(stage, true));
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : ps.consumedInputs.entrySet()) {
                if (e.getValue() > 0) allUpcomingKeep.add(e.getKey());
            }
            allUpcomingKeep.addAll(ps.requiredTools);
        }

        StorageDepositAction barrel = null;
        double barrelDistance = Double.MAX_VALUE;
        List<StationRegistry.StorageSelector.DepositCandidate> depositCandidates = new ArrayList<>();
        List<StationRegistry.StorageSelector.DepositCandidate> partialMergeCandidates = new ArrayList<>();
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            var access = com.rtsforeman.legacy.world.StorageAccessConfig.get();
            if (!access.isStorageWritable(s.pos, null)) continue;
            // 临时存入的水和中间产物还要取回来。
            if ((filling || mesOrder != null) && !access.isStorageReadable(s.pos, null)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                // 常规背包满溢卸货时，跳过受限容器 / 单物品抽屉 / 样板专用容器 / AE2 ME 驱动器以及漏斗/熔炉/机器自动化缓存箱。
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (UnifiedStorageBridge.isJabbaBarrel(te)) {
                    if (!filling && freeSlots < minFreeSlots && access.isStorageReadable(s.pos, null)
                            && s.pos.distSq(feet) < barrelDistance
                            && !StationRegistry.get().isAutomationBufferStorage(mc.theWorld, s.pos)) {
                        StorageDepositAction candidate = StorageDepositAction.forBarrel(
                                s.pos, te, mc.thePlayer.inventory.mainInventory, allUpcomingKeep);
                        if (candidate != null) {
                            barrel = candidate;
                            barrelDistance = s.pos.distSq(feet);
                        }
                    }
                    continue;
                }
                if (UnifiedStorageBridge.isRestrictedNonDepositTile(te)
                        || StationRegistry.get().isAutomationBufferStorage(mc.theWorld, s.pos)) {
                    continue;
                }
            }
            int affinity = isWireless ? 0 : StationRegistry.countMatchingDepositableTypes(
                    mc.thePlayer.inventory, snap.get(s.pos), immediateKeep);
            int knownFree = isWireless ? 9999 : StationRegistry.get().getKnownFreeSlots(s.pos);
            if (knownFree == 0 || (mesOrder != null && affinity > 0)) {
                // 即便箱子空槽为 0（如 54/54 满箱），只要箱内已有同类未满组堆叠能完整吞并玩家背包杂物格，即纳入半组合并候选箱
                int mergeSlots = StorageCapacity.countMergeablePlayerSlotsIntoFullChest(mc, snap.get(s.pos), immediateKeep);
                if (mergeSlots > 0) {
                    partialMergeCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(
                            s.pos, mergeSlots + Math.max(0, knownFree), affinity));
                }
                if (knownFree == 0) continue;
            }
            int estFree = knownFree > 0 ? knownFree : Math.max(1, 27 - (snap.containsKey(s.pos) ? snap.get(s.pos).size() : 0));
            depositCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, estFree, affinity));
        }
        int neededToFree = Math.max(surplusBuckets.size(), Math.max(4, minFreeSlots - freeSlots + 2));
        BlockPos3 bestChest = mesOrder == null ? null
                : StationRegistry.StorageSelector.selectBestDeposit(partialMergeCandidates, feet, neededToFree);
        if (bestChest == null)
            bestChest = StationRegistry.StorageSelector.selectBestDeposit(depositCandidates, feet, neededToFree);
        // 当所有箱子均无完整空槽时，回退选用可通过未满组同类堆叠吞并玩家杂物槽的满箱候选
        if (bestChest != null && !surplusBuckets.isEmpty()) {
            return new StorageDepositAction(bestChest, Collections.emptySet(), 36)
                    .onlySurplusBucketSlots(surplusBuckets)
                    .withDiagnosticContext("触发=多余水桶(" + surplusBuckets.size() + "格) 空槽=" + freeSlots + "/" + minFreeSlots);
        }
        if (freeSlots >= minFreeSlots) return null;
        if (barrel != null && (bestChest == null || barrelDistance <= bestChest.distSq(feet))) {
            return barrel.withDiagnosticContext("触发=JABBA桶腾槽 空槽=" + freeSlots + "/" + minFreeSlots);
        }
        if (bestChest == null && !partialMergeCandidates.isEmpty()) {
            bestChest = StationRegistry.StorageSelector.selectBestDeposit(partialMergeCandidates, feet, 1);
        }
        if (bestChest == null) return null;

        int junkSlots = 0;
        // 同步追踪仅保留首组空通用流体单元及去重后单件工具时的可立即驱逐槽位数
        int immediateEvictableSlots = 0;
        List<String> junkPreview = new ArrayList<>();
        List<String> immediatePreview = new ArrayList<>();
        boolean keptOneEmptyPartialCell = false;
        Set<String> seenSingleTools = new HashSet<>();
        ItemStack[] inventory = mc.thePlayer.inventory.mainInventory;
        for (int slot = filling ? 9 : 0; slot < ProductionInventory.limit(inventory); slot++) {
            if (TaskManager.isReservedProductionHotbarSlot(slot)) continue;
            if (mesOrder != null && slot == mc.thePlayer.inventory.currentItem) continue;
            ItemStack st = inventory[slot];
            if (st == null || st.stackSize <= 0) continue;
            if (UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            boolean emptyPartialCell = !(st.getItem() instanceof ItemBlock)
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st);
            boolean isFluidCont = emptyPartialCell || ItemKeyAdapter.getContainedFluid(st) != null;
            boolean needed = false;
            for (ItemKey k : allUpcomingKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    needed = true;
                    break;
                }
            }
            if (!needed && !emptyPartialCell) {
                junkSlots++;
                if (junkPreview.size() < 6) junkPreview.add(st.getDisplayName() + "×" + st.stackSize + "[槽" + slot + "]");
            }

            // 统计即便在仅保护当前工序刚需（immediateKeep）时仍可被卸载腾槽的格数（含报废工具与多余同类单件工具）
            boolean neededImmediate = false;
            for (ItemKey k : immediateKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    neededImmediate = true;
                    break;
                }
            }
            if (!neededImmediate && emptyPartialCell && !keptOneEmptyPartialCell) {
                keptOneEmptyPartialCell = true;
                neededImmediate = true;
            }
            boolean brokenOrDupTool = false;
            if (!isFluidCont && ToolSet1710.isUnusableForCrafting(st)) {
                brokenOrDupTool = true;
            } else if (neededImmediate) {
                ItemKey ik = ItemKeyAdapter.fromStack(st);
                if (ik != null && StorageDepositAction.EvictionPolicy.isReusableSingleToolId(
                        ik.registryId, st.getMaxStackSize(),
                        st.isItemStackDamageable() && !ToolSet1710.isNonShatteringGaugeItem(st),
                        isFluidCont)) {
                    String toolSig = ik.registryId + "@" + ik.meta;
                    if (!seenSingleTools.add(toolSig)) {
                        brokenOrDupTool = true;
                    }
                }
            }
            if (!neededImmediate || brokenOrDupTool) {
                immediateEvictableSlots++;
                if (immediatePreview.size() < 6) immediatePreview.add(st.getDisplayName() + "×" + st.stackSize + "[槽" + slot + "]");
            }
        }
        if (immediateEvictableSlots <= 0) {
            if (mesOrder != null) spaceProblem = "没有可安全归仓的物品 · 空位 " + freeSlots + "/" + minFreeSlots;
            if (stage != null && stage.recipe.isCraftingRecipe() && keepInputs == stage.consumedInputs) {
                Set<ItemKey> protectedItems = new HashSet<>(stage.requiredTools);
                protectedItems.addAll(reservations.protectedDrainContainers(stage, false));
                if (!storingFinishedOutput && plan.target != null) protectedItems.add(plan.target);
                for (int slot = 9; slot < ProductionInventory.limit(inventory); slot++) {
                    ItemStack inventorySlotForCheck = inventory[slot];
                    if (StorageDepositAction.isSurplusSolidSlot(inventory, slot, keepInputs)
                            && protectedItems.stream().noneMatch(key -> ItemKeyAdapter.stackMatches(inventorySlotForCheck, key))) {
                        return new StorageDepositAction(bestChest, protectedItems, minFreeSlots)
                                .onlySurplusSolidInputs(keepInputs)
                                .withDiagnosticContext("触发=多余固体原料 空槽=" + freeSlots + "/" + minFreeSlots
                                        + " 首个=" + inventorySlotForCheck.getDisplayName() + "×" + inventorySlotForCheck.stackSize);
                    }
                }
            }
            return null;
        }

        BlockPos3 postDepositHint = stage != null ? resolvePostFetchTargetHint(stage.stageIndex, bestChest) : null;
        boolean keepDuplicates = stage != null && new HashSet<>(stage.requiredTools).size() < stage.requiredTools.size();
        if (freeSlots + junkSlots >= minFreeSlots) {
            int targetFree = StorageFullGuardPolicy.depositTarget(freeSlots, junkSlots, minFreeSlots);
            return new StorageDepositAction(bestChest, allUpcomingKeep, targetFree, postDepositHint)
                    .withDeduplicateKeptTools(!keepDuplicates)
                    .withDiagnosticContext("触发=杂物腾槽 空槽=" + freeSlots + "/" + minFreeSlots + " 杂物=" + junkSlots
                            + " 候选=" + junkPreview);
        }
        return new StorageDepositAction(bestChest, immediateKeep, StorageFullGuardPolicy.depositTarget(freeSlots, immediateEvictableSlots, minFreeSlots), postDepositHint)
                .withDeduplicateKeptTools(!keepDuplicates)
                .withDiagnosticContext("触发=当步腾槽 空槽=" + freeSlots + "/" + minFreeSlots + " 可驱逐=" + immediateEvictableSlots
                        + " 候选=" + immediatePreview);
    }

    private static String summarizePlayerInventoryForLog() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return "背包 无玩家";
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int limit = ProductionInventory.limit(inv);
        int free = 0;
        List<String> items = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            ItemStack st = inv[i];
            if (st == null || st.stackSize <= 0) {
                free++;
            } else if (items.size() < 24) {
                items.add("[" + i + "]" + st.getDisplayName() + "×" + st.stackSize);
            }
        }
        if (limit - free > items.size()) items.add("...");
        return "背包 空槽=" + free + "/" + limit + " 物品=" + items;
    }

    /**
     * P0：刷新未启动原版熔炉的燃料预留与预取需求。
     * 只统计未完成、未运行且站点为原版熔炉的 stage；未来阶段尚未投料，按完整 batches 估算
     * （等价 confirmedEmpty=true，不读取/抵扣炉内余燃和已装燃料）。
     */
    private void refreshUpcomingFurnaceFuelHold(Minecraft mc) {
        upcomingFurnaceFuelHold.clear();
        upcomingFuelPrefetchDemand.clear();
        upcomingFuelNearReadyDemand.clear();
        upcomingFuelFutureDemand.clear();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;
        List<Integer> stageIndices = new ArrayList<>();
        List<Integer> burnTicks = new ArrayList<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.station == null || s.station.type != StationType.VANILLA_FURNACE) continue;
            if (ProductionLineStore.get().findSingleMachineProxy(s.station.pos) != null) continue;
            int burn = StageSupplies.upcomingFurnaceBurnTicks(s);
            if (burn <= 0) continue;
            stageIndices.add(i);
            burnTicks.add(burn);
        }
        if (stageIndices.isEmpty()) return;
        Map<ItemKey, Integer> globalSolidStock = FluidContainerReservationPolicy.collectAllOtherStoragesSolidStock(
                StationRegistry.get().getStorageContentsSnapshot(), null);
        StageSupplies.UpcomingFuelPlan fuelPlan = StageSupplies.planUpcomingFurnaceFuel(
                burnTicks,
                StageSupplies.collectCarriedSafeFurnaceFuel(mc),
                StageSupplies.buildFurnaceFuelOptions(globalSolidStock));
        for (int k = 0; k < stageIndices.size(); k++) {
            int stageIdx = stageIndices.get(k);
            Map<ItemKey, Integer> need = k < fuelPlan.perStage.size() ? fuelPlan.perStage.get(k) : null;
            if (need == null || need.isEmpty()) continue;
            upcomingFurnaceFuelHold.put(stageIdx, need);
            boolean nearReady = true;
            for (int dep : plan.stages.get(stageIdx).dependsOn) {
                if (dep >= 0 && dep < completedStages.length
                        && !completedStages[dep] && !runningStages.containsKey(dep)) {
                    nearReady = false;
                    break;
                }
            }
            Map<ItemKey, Integer> bucket = nearReady ? upcomingFuelNearReadyDemand : upcomingFuelFutureDemand;
            for (Map.Entry<ItemKey, Integer> e : need.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    bucket.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        upcomingFuelPrefetchDemand.putAll(fuelPlan.prefetchDemand);
    }

    /** 运行中机器的剩余 top-up 需求（按 topUpRequirements 的多方块总线限流口径），key=stageIndex。 */
    private Map<Integer, Map<ItemKey, Integer>> collectRunningTopUpDemand() {
        if (runningStages.isEmpty()) return Collections.emptyMap();
        Map<Integer, Map<ItemKey, Integer>> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, ActiveMachineRun> entry : runningStages.entrySet()) {
            ActiveMachineRun run = entry.getValue();
            if (run == null) continue;
            Map<ItemKey, Integer> need = StageSupplies.topUpRequirements(run);
            if (need != null && !need.isEmpty()) {
                out.put(entry.getKey(), new LinkedHashMap<>(need));
            }
        }
        return out;
    }

    /**
     * P0：未启动站点的可复用耗材需求（GT 维护工具/软锤、炼药锅水桶）。
     * 燃料由 {@link #refreshUpcomingFurnaceFuelHold} 统一估算；这里只补充工具/水桶。
     */
    private Map<Integer, Map<ItemKey, Integer>> buildUpcomingSharedSupplyDemand(Minecraft mc) {
        if (plan.stages.isEmpty()) return Collections.emptyMap();
        Map<Integer, Map<ItemKey, Integer>> out = new LinkedHashMap<>();
        Map<ItemKey, Integer> globalSolidStock = null;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.station == null || s.recipe == null) continue;
            boolean multiblock = s.station.type == StationType.GT_MULTIBLOCK;
            boolean cauldron = s.recipe.kind == RecipeStep.Kind.CAULDRON_WASH;
            if (!multiblock && !cauldron) continue;
            if (globalSolidStock == null) {
                globalSolidStock = FluidContainerReservationPolicy.collectAllOtherStoragesSolidStock(
                        StationRegistry.get().getStorageContentsSnapshot(), null);
            }
            Map<ItemKey, Integer> need = supplies.planUpcomingSharedSupplies(mc, s, globalSolidStock);
            if (need != null && !need.isEmpty()) {
                out.put(i, need);
            }
        }
        return out;
    }

    private StorageFetchAction createStorageFetchForCollect(Minecraft mc, ActiveMachineRun run) {
        Map<ItemKey, Integer> inv = reservations.playerStock(mc);
        Map<ItemKey, Integer> deficits = supplies.forCollection(mc, run, inv);
        StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, inv, deficits, run.stage.stageIndex);
        if (fetch != null) {
            BlockPos3 collectPos = resolveCollectTargetPos(run);
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                fetch.withNextTargetHint(collectPos);
            }
        }
        return fetch;
    }

    private StorageFetchAction createStorageFetchIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage) {
        Map<ItemKey, Integer> inv = reservations.playerStock(mc);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();

        boolean consumesUncoveredFluid = false;
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey().isSmelteryFluid()) continue;
            int netReq = computeNetRequiredAmountAfterStandingTank(stage, req.getKey(), req.getValue());
            if (netReq <= 0) continue;
            if (req.getKey().isFluid()) {
                consumesUncoveredFluid = true;
            }
            netReq = FluidContainers.waterCarryRequirement(stage, req.getKey(), netReq, null);
            int have = StorageCapacity.countMatching(inv, req.getKey());
            if (have < netReq) {
                deficits.put(req.getKey(), netReq - have);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            int missing = missingCopies(inv,stage,tool);
            if (missing > 0) deficits.merge(tool,missing,Math::max);
        }

        FluidContainers.addStartContainers(mc, stage, consumesUncoveredFluid, deficits);
        supplies.addStationSupplies(mc, stage, deficits);
        return buildBatchFetchFromDeficits(mc, inv, deficits, stage.stageIndex);
    }

    /**
     * 智能单趟箱子批量预取器：
     * 挑选能覆盖当前工序最多缺失物料的箱子，并在保证至少留出 {@value #MIN_FREE_SLOTS_AFTER_PREFETCH} 个空闲背包槽位的前提下，
     * 顺带捎上同一个箱子里存放的其他就绪/后续工序所需的原料与工具，让玩家跑一趟就能一扫而空。
     */
    private StorageFetchAction buildBatchFetchFromDeficits(Minecraft mc, Map<ItemKey, Integer> inv,
                                                           Map<ItemKey, Integer> mandatoryDeficits,
                                                           int primaryStageIdx) {
        return buildBatchFetchFromDeficits(mc, inv, mandatoryDeficits, primaryStageIdx, false);
    }

    private StorageFetchAction buildBatchFetchFromDeficits(Minecraft mc, Map<ItemKey, Integer> inv,
                                                           Map<ItemKey, Integer> mandatoryDeficits,
                                                           int primaryStageIdx, boolean exactTrip) {
        capacityBlockedStage = -1;
        if (mandatoryDeficits.isEmpty()) return null;

        // 没有隔热装备时，普通材料先取，高温物品在即将装机时再取。
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        mandatoryDeficits = HotItemSafetyHelper.filterDeferredHotDeficits(mandatoryDeficits, heatProtected);
        boolean fetchingHotFinalStep = !heatProtected && HotItemSafetyHelper.containsAnyHotKey(mandatoryDeficits);

        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
        Map<ItemKey, Integer> globalSolidReserve = reservations.reservedSolidItems();
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = FluidContainerReservationPolicy
                .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        // 1. 相对于玩家实时脚下位置，在已剔除本箱净实体预留流体与零进展耗尽箱子的真实可取快照上选择最近存储容器，
        //    并在平局决胜时综合考量后续工序输入、必需工具与通用流体单元（UFC）覆盖数。
        Set<ItemKey> allUpcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        BlockPos3 chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                chestSnap, mandatoryDeficits, allUpcomingKeys, feet, currentSweepVisitedChests);
        if (chosenChest == null && !currentSweepVisitedChests.isEmpty()) {
            chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                    chestSnap, mandatoryDeficits, allUpcomingKeys, feet, Collections.emptySet());
        }
        if (chosenChest == null) return null;

        // 若选定的取液目标为 GT 超级缸或独立世界储罐（ExtraUtilities 铁桶 / BuildCraft 流体储罐），
        // 且玩家随身尚未持有兼容的空流体单元或空桶，则优先从存有空容器的仓储中预取空容器后再前往储罐取液。
        if (!WorldStation.isZeroWalkVirtualStorage(chosenChest) && mc.theWorld != null) {
            TileEntity chosenTe = mc.theWorld.getTileEntity(chosenChest.x, chosenChest.y, chosenChest.z);
            boolean isDigitalTank = UnifiedStorageBridge.isGtDigitalTank(chosenTe);
            boolean isStandaloneTank = UnifiedStorageBridge.isStandaloneFluidTank(chosenTe);
            if (isDigitalTank || isStandaloneTank) {
                FluidStack tankFluid = isStandaloneTank
                        ? UnifiedStorageBridge.readStandaloneFluidTank(chosenTe)
                        : UnifiedStorageBridge.readGtDigitalTank(chosenTe);
                int tankFluidNeedMb = 0;
                for (Map.Entry<ItemKey, Integer> de : mandatoryDeficits.entrySet()) {
                    ItemKey key = de.getKey();
                    if (key == null || !key.isFluid() || de.getValue() == null || de.getValue() <= 0) continue;
                    if (tankFluid == null) {
                        int stock = StorageCapacity.countMatching(chestSnap.getOrDefault(chosenChest, Collections.emptyMap()), key);
                        if (stock > 0) tankFluid = ItemKeyAdapter.toFluidStack(key, stock);
                    }
                    if (tankFluid == null || !tankFluid.getFluid().getName().equalsIgnoreCase(key.getFluidName())) continue;
                    tankFluidNeedMb = de.getValue();
                    var group = groupForFetch(primaryStageIdx, feet);
                    if (group != null) tankFluidNeedMb = Math.min(tankFluidNeedMb, group.portion(key));
                    break;
                }
                if (tankFluidNeedMb > 0 && !FluidContainers.hasCompatibleEmptyFluidContainerInPlayerInv(
                        mc, tankFluid, isStandaloneTank, tankFluidNeedMb, globalSolidReserve)) {
                    StorageFetchAction emptyPreFetch = FluidContainers.tryBuildEmptyContainerPreFetchForTank(
                            chestSnap, rawChestSnap, globalSolidReserve, feet, chosenChest,
                            tankFluidNeedMb, tankFluid, isStandaloneTank);
                    if (emptyPreFetch != null) {
                        return emptyPreFetch.forStage(primaryStageIdx);
                    }
                }
            }
        }

        BlockPos3 postFetchHint = resolvePostFetchTargetHint(primaryStageIdx, chosenChest);
        Map<ItemKey, Integer> chestStock = chestSnap.get(chosenChest);
        ProductionPlan.PlannedStage primaryStage = (primaryStageIdx >= 0 && primaryStageIdx < plan.stages.size())
                ? plan.stages.get(primaryStageIdx)
                : null;
        ActiveMachineRun activeRun = primaryStageIdx >= 0 ? runningStages.get(primaryStageIdx) : null;

        // 2. 以 chosenChest 中现存的当前工序刚需缺口为起点，按真实容器 maxStackSize（如 clayBucketWater@0 为 1）
        //    与当前空闲背包槽位构建单趟取物清单，杜绝一次性请求 16 个不可堆叠陶桶塞爆 12 格空闲槽位。
        Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
        int freeSlots = ProductionInventory.freeSlots(mc);
        int estimatedUsedSlots = 0;
        // 预先统计当前背包尚未凑齐首波最低 1 批用量的刚需项数量，为其预留保底槽位（otherUnmetReserve），防止单一大量原料独占全部空槽
        int unmetFirstBatchCount = 0;
        Set<ItemKey> unmetFirstBatchKeys = new HashSet<>();
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, chosenChest, chestStock, e.getKey());
            int perUnit = e.getKey().isFluid() ? Math.max(1, spec[1]) : 1;
            int minBatch = StorageCapacity.computeSingleBatchMinForKey(primaryStage, activeRun, e.getKey(), perUnit);
            if (StorageCapacity.countMatching(inv, e.getKey()) < minBatch) {
                unmetFirstBatchKeys.add(e.getKey());
                unmetFirstBatchCount++;
            }
        }
        int slotCappedZeroCount = 0;
        int matchedInChestCount = 0;
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            ItemKey reqKey = e.getKey();
            int availInChest = (chestStock == null || chestStock.isEmpty())
                    ? e.getValue()
                    : StorageCapacity.countMatching(chestStock, reqKey);
            if (availInChest <= 0) continue;
            matchedInChestCount++;
            int rawWant = Math.min(e.getValue(), availInChest);
            int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, chosenChest, chestStock, reqKey);
            int maxStack = Math.max(1, spec[0]);
            int unit = reqKey.isFluid() ? Math.max(1, spec[1]) : 1;
            ItemStack proto = StorageCapacity.resolveStoredContainerPrototype(mc, chosenChest, chestStock, reqKey);
            int mergeSpace = StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, reqKey, proto, maxStack);
            int alreadyCarried = StorageCapacity.countMatching(inv, reqKey);
            int singleBatchMin = StorageCapacity.computeSingleBatchMinForKey(primaryStage, activeRun, reqKey, unit);
            boolean selfUnmet = unmetFirstBatchKeys.contains(reqKey);
            int otherUnmetReserve = Math.max(0, unmetFirstBatchCount - (selfUnmet ? 1 : 0));
            int effectiveFree = Math.max(0, freeSlots - estimatedUsedSlots - otherUnmetReserve);
            int take = FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                    rawWant, effectiveFree, maxStack, unit, mergeSpace, alreadyCarried, singleBatchMin);
            if (take <= 0) {
                slotCappedZeroCount++;
                continue;
            }
            batchList.put(reqKey, take);
            if (selfUnmet && (alreadyCarried + take) >= singleBatchMin) {
                unmetFirstBatchKeys.remove(reqKey);
                unmetFirstBatchCount = Math.max(0, unmetFirstBatchCount - 1);
            }
            int items = (take + unit - 1) / unit;
            int nonMergedItems = Math.max(0, items - mergeSpace);
            int newSlots = nonMergedItems > 0 ? Math.max(1, (nonMergedItems + maxStack - 1) / maxStack) : 0;
            estimatedUsedSlots += newSlots;
        }
        if (batchList.isEmpty()) {
            // 若因槽位封顶导致本轮取量为 0，但玩家随身已满足首波流式投料条件，直接返回 null 放行去机器装填当前波次
            if (slotCappedZeroCount > 0 && unmetFirstBatchCount == 0
                    && canStreamCarriedWaveNow(mc, inv, primaryStage, activeRun)) {
                return null;
            }
            if (matchedInChestCount > 0 && slotCappedZeroCount == matchedInChestCount) capacityBlockedStage = primaryStageIdx;
            return null;
        }

        // 3. 从同一个箱子 / AE2 / 背包执行多物品智能批量预取（固体上限提升至 Math.min(256, demand)）：
        //    （若当前是最后一步提取高温危险物品，则跳过顺带预取，确保携带高温物品直奔真空冷冻机/目标机器）
        Map<ItemKey, Integer> localChestSolidReserve = FluidContainerReservationPolicy
                .computeLocalChestSolidReservations(rawChestSnap, chosenChest, globalSolidReserve);
        // 补工具时不顺带取其他材料，给新工具留一个空位。跨箱缺料交回正常规划处理。
        if (exactTrip && (estimatedUsedSlots >= freeSlots || !coversCurrentDeficits(batchList, mandatoryDeficits))) {
            return null;
        }
        if (fetchingHotFinalStep || exactTrip) {
            return new StorageFetchAction(chosenChest, batchList, postFetchHint).forStage(primaryStageIdx)
                    .withReservedSolidItems(localChestSolidReserve);
        }
        int minFreeAfterFetch = Math.max(
                MIN_FREE_SLOTS_AFTER_PREFETCH,
                computeMinFreeSlotsForPendingStage(primaryStage, 0));
        int extraSlotBudget = Math.max(0, freeSlots - minFreeAfterFetch - estimatedUsedSlots);
        // 传入当前选定容器坐标 chosenChest，以便顺路预取精确识别储物抽屉或箱内真实流体容器堆叠上限。
        // P0：放宽 coversCurrentDeficits 门——当前 stage 跨箱未取全时，仍把本箱能供的未来需求顺路带走，
        // 当前缺口由 stickyFetchStageIdx 继续从其它箱补齐；batchList 为空时本方法已提前返回 null。
        if (UpcomingDemandPlanner.shouldPiggybackPreFetch(batchList)) {
            populatePiggybackPreFetch(mc, chosenChest, inv, chestStock, primaryStageIdx, batchList, extraSlotBudget);
        }

        if (batchList.size() > mandatoryDeficits.size()
                || totalMapValues(batchList) > totalMapValues(mandatoryDeficits)) {
            GtnhRtsMod.LOG.info("[ParallelJob] Single-trip chest batch pre-fetch @{} (freeSlots={}, items={}): {}",
                    chosenChest, freeSlots, batchList.size(), batchList);
        }
        return new StorageFetchAction(chosenChest, batchList, postFetchHint).forStage(primaryStageIdx)
                .withReservedSolidItems(localChestSolidReserve);
    }

    private BlockPos3 resolvePostFetchTargetHint(int stageIdx, BlockPos3 currentChest) {
        if (stageIdx >= 0 && stageIdx < plan.stages.size()) {
            ProductionPlan.PlannedStage s = plan.stages.get(stageIdx);
            WorldStation ws = s.station != null ? findFreeCompatibleStation(s, currentChest) : null;
            if (ws != null && ws.pos != null && !WorldStation.isZeroWalkVirtualStorage(ws.pos)) {
                return ws.pos;
            }
        }
        return null;
    }

    private Set<ItemKey> collectAllUpcomingMissingKeys(Minecraft mc, Map<ItemKey, Integer> inv) {
        Set<ItemKey> allUpcomingKeys = new HashSet<>();
        boolean anyUncoveredFluidWork = false;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            if (ps.recipe.producesFluid()) {
                anyUncoveredFluidWork = true;
            }
            for (Map.Entry<ItemKey, Integer> r : ps.consumedInputs.entrySet()) {
                if (r.getValue() <= 0 || r.getKey().isSmelteryFluid()) continue;
                int netReq = computeNetRequiredAmountAfterStandingTank(ps, r.getKey(), r.getValue());
                if (netReq <= 0) continue;
                if (r.getKey().isFluid()) {
                    anyUncoveredFluidWork = true;
                }
                if (!HotItemSafetyHelper.isHotKey(r.getKey()) && StorageCapacity.countMatching(inv, r.getKey()) < netReq) {
                    allUpcomingKeys.add(r.getKey());
                }
            }
            for (ItemKey tool : ps.requiredTools) {
                if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && missingCopies(inv,ps,tool) > 0) {
                    allUpcomingKeys.add(tool);
                }
            }
        }
        // P0：未来站点燃料（已按随身燃料调整）、运行中机器剩余 top-up 与共享维护工具/水桶，
        // 同样计入“后续缺失键”，让选箱与串联扫货能看到燃料/补料需求（水/桶与热物品仍按既有策略过滤）。
        for (Map.Entry<ItemKey, Integer> fuel : upcomingFuelPrefetchDemand.entrySet()) {
            addUpcomingMissingKey(allUpcomingKeys, inv, fuel.getKey(), fuel.getValue());
        }
        for (Map<ItemKey, Integer> topUp : collectRunningTopUpDemand().values()) {
            for (Map.Entry<ItemKey, Integer> e : topUp.entrySet()) {
                addUpcomingMissingKey(allUpcomingKeys, inv, e.getKey(), e.getValue());
            }
        }
        for (Map<ItemKey, Integer> shared : buildUpcomingSharedSupplyDemand(mc).values()) {
            for (Map.Entry<ItemKey, Integer> e : shared.entrySet()) {
                addUpcomingMissingKey(allUpcomingKeys, inv, e.getKey(), e.getValue());
            }
        }
        if (anyUncoveredFluidWork && FluidGuiHelper.countEmptyFluidContainersInInventory(mc) < 16) {
            allUpcomingKeys.add(ItemKeyAdapter.getUniversalFluidCellKey());
        }
        allUpcomingKeys.removeIf(ProductionJob::fetchOnlyForCurrentStage);
        return allUpcomingKeys;
    }

    private static void addUpcomingMissingKey(Set<ItemKey> out, Map<ItemKey, Integer> inv,
                                              ItemKey key, Integer need) {
        int amount = need != null ? need : 0;
        if (key == null || amount <= 0 || !UpcomingDemandPlanner.piggybackEligibleKey(key)) return;
        if (StorageCapacity.countMatching(inv, key) < amount) {
            out.add(key);
        }
    }

    /** 判断玩家背包快照中是否已携带有运行中机器 {@code run} 尚待补充装填的任意剩余输入物料。 */
    private static boolean hasCarriedTopUpPayloadForRun(Map<ItemKey, Integer> inv, ActiveMachineRun run) {
        if (inv == null || run == null) return false;
        for (Map.Entry<ItemKey, Integer> req : run.getRemainingTopUpDeficits().entrySet()) {
            if (req.getKey() != null && req.getValue() != null && req.getValue() > 0
                    && StorageCapacity.countMatching(inv, req.getKey()) > 0) {
                return true;
            }
        }
        return false;
    }

    /** 判断当前随身背包物料是否足以对运行中机器或待启动机器/冶炼炉工序立刻发起一轮流式装填或收料访问。 */
    private boolean canStreamCarriedWaveNow(Minecraft mc,
                                            Map<ItemKey, Integer> inv,
                                            ProductionPlan.PlannedStage primaryStage,
                                            ActiveMachineRun activeRun) {
        if (inv == null) return false;
        if (activeRun != null) {
            return hasCarriedTopUpPayloadForRun(inv, activeRun)
                    || activeRun.isReadyToCollectNow(mc, jobTick);
        }
        if (primaryStage == null) return false;
        boolean streamable = primaryStage.recipe.isMachineRecipe()
                || primaryStage.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT;
        if (!streamable) {
            return false;
        }
        boolean allToolsCarried = true;
        for (ItemKey tool : primaryStage.requiredTools) {
            if (tool != null && missingCopies(inv,primaryStage,tool) > 0) {
                allToolsCarried = false;
                break;
            }
        }
        if (!allToolsCarried) {
            return false;
        }
        boolean atLeastOneBatchCarried = true;
        int batches = Math.max(1, primaryStage.batches);
        for (Map.Entry<ItemKey, Integer> req : primaryStage.consumedInputs.entrySet()) {
            ItemKey k = req.getKey();
            int rawTotalNeed = req.getValue() != null ? req.getValue() : 0;
            if (k == null || rawTotalNeed <= 0 || k.isSmelteryFluid()) continue;
            int totalNeed = computeNetRequiredAmountAfterStandingTank(primaryStage, k, rawTotalNeed);
            if (totalNeed <= 0) continue;
            int minBatch = Math.min(totalNeed, Math.max(1, (rawTotalNeed + batches - 1) / batches));
            if (StorageCapacity.countMatching(inv, k) < minBatch) {
                atLeastOneBatchCarried = false;
                break;
            }
        }
        return FetchCapacityPolicy.canStreamPartialWaveToMachine(true, allToolsCarried, atLeastOneBatchCarried, true);
    }

    /** 严格校验玩家背包快照是否同时备齐待启动非流式工序 {@code stage} 的全部消耗原料与必需工具。 */
    private boolean hasAllRequiredInputsAndToolsInInventory(Map<ItemKey, Integer> playerInv,
                                                            ProductionPlan.PlannedStage stage) {
        if (stage == null) return true;
        if (!hasAllRequiredInputsInInventory(playerInv, stage)) {
            return false;
        }
        for (ItemKey tool : stage.requiredTools) {
            if (tool != null && missingCopies(playerInv,stage,tool) > 0) {
                return false;
            }
        }
        return true;
    }

    static boolean fetchOnlyForCurrentStage(ItemKey key) {
        return key.isWaterOrConcreteBucket() || "water".equals(key.getFluidName())
                || "water".equals(FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(key))
                || "minecraft:bucket".equals(key.registryId)
                || "IguanaTweaksTConstruct:clayBucketFired".equals(key.registryId);
    }

    private int populatePiggybackPreFetch(Minecraft mc,
                                          BlockPos3 storagePos,
                                          Map<ItemKey, Integer> inv,
                                          Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx,
                                          Map<ItemKey, Integer> batchList,
                                          int extraSlotBudget) {
        if (chestStock == null || chestStock.isEmpty()) return extraSlotBudget;
        // P0：需求口径 = 未来配方输入/工具 + 站点耗材（未启动原版炉燃料按 confirmedEmpty=true 估算、共享维护工具/水桶）
        // + 运行中机器剩余 top-up；只统计当前选中箱确实有库存的 key，未覆盖的当前缺口继续由 sticky 补齐。
        UpcomingDemandPlanner.DemandContext demand = new UpcomingDemandPlanner.DemandContext(
                plan.stages, completedStages, runningStages,
                this::computeNetRequiredAmountAfterStandingTank,
                upcomingFuelNearReadyDemand,
                upcomingFuelFutureDemand,
                buildUpcomingSharedSupplyDemand(mc),
                collectRunningTopUpDemand(),
                chestStock);
        Map<ItemKey, Integer> nearReadyNeed = UpcomingDemandPlanner.accumulateUpcomingDemand(
                demand, primaryStageIdx, true);
        Map<ItemKey, Integer> futureNeed = UpcomingDemandPlanner.accumulateUpcomingDemand(
                demand, primaryStageIdx, false);
        Map<ItemKey, Integer> sameKeyFutureNeed = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                demand, batchList.keySet());

        // 阶段 A：合并已在取物清单中的物料的后续工序额外需求（固体上限 Math.min(256, actualUpcomingDemand)）
        for (Map.Entry<ItemKey, Integer> up : sameKeyFutureNeed.entrySet()) {
            ItemKey key = up.getKey();
            if (!UpcomingDemandPlanner.piggybackEligibleKey(key)) continue;
            int availInChest = StorageCapacity.countMatching(chestStock, key);
            int alreadyHave = StorageCapacity.countMatching(inv, key);
            int alreadyPlanned = batchList.getOrDefault(key, 0);
            // 顺路预取同样按箱内真实流体容器堆叠上限与单件容量计算槽位占用
            int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, storagePos, chestStock, key);
            int maxStack = Math.max(1, spec[0]);
            int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
            int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                    alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
            if (cappedTotal > alreadyPlanned) {
                int slotsBefore = Math.max(1, ((alreadyPlanned + unit - 1) / unit + maxStack - 1) / maxStack);
                int slotsAfter = Math.max(1, ((cappedTotal + unit - 1) / unit + maxStack - 1) / maxStack);
                int extraSlots = Math.max(0, slotsAfter - slotsBefore);
                batchList.put(key, cappedTotal);
                extraSlotBudget = Math.max(0, extraSlotBudget - extraSlots);
            }
        }

        // 阶段 B1 + B2：顺带预取同一存储容器内的其他后续工序输入原料、工具以及空通用流体单元（UFC）
        if (extraSlotBudget > 0) {
            ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
            if (StorageCapacity.countMatching(chestStock, ufc) > 0 && anyUpcomingFluidStages()) {
                int haveUfc = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
                if (haveUfc < RtsConfig.fluidCellReserve) {
                    nearReadyNeed.merge(ufc, RtsConfig.fluidCellReserve - haveUfc, Integer::sum);
                }
            }
            List<Map<ItemKey, Integer>> demandPasses = Arrays.asList(nearReadyNeed, futureNeed);
            for (Map<ItemKey, Integer> passMap : demandPasses) {
                for (Map.Entry<ItemKey, Integer> up : passMap.entrySet()) {
                    if (extraSlotBudget <= 0) break;
                    ItemKey key = up.getKey();
                    if (!UpcomingDemandPlanner.piggybackEligibleKey(key)) continue;
                    int availInChest = StorageCapacity.countMatching(chestStock, key);
                    if (availInChest <= 0) continue;
                    int alreadyHave = StorageCapacity.countMatching(inv, key);
                    int alreadyPlanned = batchList.getOrDefault(key, 0);
                    // 远期顺路预取按真实容器堆叠上限与单件容量折算槽位预算
                    int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, storagePos, chestStock, key);
                    int maxStack = Math.max(1, spec[0]);
                    int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
                    int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                            alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
                    if (cappedTotal <= alreadyPlanned) continue;

                    int itemsBefore = alreadyPlanned > 0 ? (alreadyPlanned + unit - 1) / unit : 0;
                    int itemsAfter = (cappedTotal + unit - 1) / unit;
                    int slotsBefore = itemsBefore > 0 ? Math.max(1, (itemsBefore + maxStack - 1) / maxStack) : 0;
                    int slotsAfter = Math.max(1, (itemsAfter + maxStack - 1) / maxStack);
                    int extraSlotsNeeded = Math.max(0, slotsAfter - slotsBefore);
                    batchList.put(key, cappedTotal);
                    extraSlotBudget = Math.max(0, extraSlotBudget - extraSlotsNeeded);
                }
            }
        }
        return extraSlotBudget;
    }

    /**
     * 多箱串联扫货（Multi-Chest Chained Shopping Sweep）：
     * 在一次 {@link StorageFetchAction} 刚结束、尚未跑出 30+ 格前往机器房之前，
     * 检查玩家实时脚下 {@code feet} 周围 {@code 14} 格内（或零走位虚拟存储）是否还有其他未访问的可读存储容器
     * 存有剩余刚需缺口或后续工序输入/工具/UFC，在仓储区内一趟最多串联 {@value ShoppingSweepPolicy#MAX_SWEEP_STOPS} 站。
     */
    private StorageFetchAction tryCreateChainedSweepFetch(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return null;
        if (userPaused || furnaceSuspended || pauseNewDispatches) return null;
        int freeSlots = ProductionInventory.freeSlots(mc);
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        boolean carryingUnprotectedHot = !heatProtected && !HotItemSafetyHelper.findAllHotItemsInInventory(mc).isEmpty();
        if (!ShoppingSweepPolicy.canContinueSweep(currentSweepStops, freeSlots, carryingUnprotectedHot)) {
            return null;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> inv = reservations.playerStock(mc);
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
        if (rawChestSnap.isEmpty()) return null;
        Map<ItemKey, Integer> globalSolidReserve = reservations.reservedSolidItems();
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = FluidContainerReservationPolicy
                .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
        if (chestSnap.isEmpty()) return null;

        // 1. 收集 stickyFetchStageIdx（或任何已就绪待办工序）剩余的刚需物料缺口
        Map<ItemKey, Integer> mandatoryDeficits = new LinkedHashMap<>();
        int refStageIdx = stickyFetchStageIdx;
        if (refStageIdx >= 0 && refStageIdx < plan.stages.size()
                && !completedStages[refStageIdx]
                && !runningStages.containsKey(refStageIdx)
                && areDependenciesComplete(plan.stages.get(refStageIdx))) {
            ProductionPlan.PlannedStage current = plan.stages.get(refStageIdx);
            collectStageNonHotDeficits(mc, inv, current, mandatoryDeficits);
            if (current.recipe.isCraftingRecipe() && hasAllRequiredInputsAndToolsInInventory(inv, current)) return null;
        }
        if (mandatoryDeficits.isEmpty()) {
            for (int i = 0; i < plan.stages.size(); i++) {
                if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                if (!areDependenciesComplete(s)) continue;
                if (s.station != null && findFreeCompatibleStation(s, feet) == null) continue;
                collectStageNonHotDeficits(mc, inv, s, mandatoryDeficits);
                if (!mandatoryDeficits.isEmpty() && refStageIdx < 0) {
                    refStageIdx = i;
                }
            }
        }

        // 2. 汇总所有未完成工序的后续缺失物料键总量（输入原料 + 工具 + UFC）
        mandatoryDeficits.keySet().removeIf(ProductionJob::fetchOnlyForCurrentStage);
        Set<ItemKey> upcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        if (mandatoryDeficits.isEmpty() && upcomingKeys.isEmpty()) {
            return null;
        }

        // 3. 对 14m 内的所有未访问可读存储（及零走位虚拟存储）打分排序，依次尝试直至构建出非空预取批次
        Set<BlockPos3> triedInLoop = new HashSet<>(currentSweepVisitedChests);
        for (int attempt = 0; attempt < 4; attempt++) {
            List<StationRegistry.StorageSelector.FetchCandidate> candidates = new ArrayList<>();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : chestSnap.entrySet()) {
                BlockPos3 cPos = entry.getKey();
                Map<ItemKey, Integer> cStock = entry.getValue();
                if (cPos == null || cStock == null || cStock.isEmpty() || triedInLoop.contains(cPos)) continue;
                if (!ShoppingSweepPolicy.isWithinSweepRange(feet, cPos)) continue;

                int mandMatches = 0;
                boolean satisfiesAllMand = true;
                int availQty = 0;
                for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                    int avail = StorageCapacity.countMatching(cStock, req.getKey());
                    if (avail > 0) {
                        mandMatches++;
                        availQty += Math.min(avail, Math.max(1, req.getValue()));
                        if (avail < req.getValue()) satisfiesAllMand = false;
                    }
                }
                int upMatches = 0;
                for (ItemKey uk : upcomingKeys) {
                    if (mandatoryDeficits.containsKey(uk)) continue;
                    int avail = StorageCapacity.countMatching(cStock, uk);
                    if (avail > 0) {
                        upMatches++;
                        availQty += Math.min(avail, 64);
                    }
                }
                if (mandMatches > 0 || upMatches > 0) {
                    candidates.add(new StationRegistry.StorageSelector.FetchCandidate(
                            cPos, mandMatches, upMatches, mandMatches > 0 && satisfiesAllMand, availQty));
                }
            }

            BlockPos3 nextChest = ShoppingSweepPolicy.selectNextSweepChest(
                    candidates, feet, triedInLoop, currentSweepStops, freeSlots, carryingUnprotectedHot);
            if (nextChest == null) return null;
            triedInLoop.add(nextChest);

            Map<ItemKey, Integer> chestStock = chestSnap.get(nextChest);
            if (chestStock == null || chestStock.isEmpty()) continue;

            Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
            int estimatedUsedSlots = 0;
            for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
                if (e.getValue() <= 0 || HotItemSafetyHelper.isHotKey(e.getKey())) continue;
                ItemKey reqKey = e.getKey();
                int availInChest = StorageCapacity.countMatching(chestStock, reqKey);
                if (availInChest <= 0) continue;
                int rawTake = Math.min(e.getValue(), availInChest);
                // 多箱连扫时按该箱真实容器堆叠上限与单件容量限制提取数量，确保不突破预留空槽底线
                int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, nextChest, chestStock, reqKey);
                int maxStack = Math.max(1, spec[0]);
                int unit = reqKey.isFluid() ? Math.max(1, spec[1]) : 1;
                int availSweepSlots = Math.max(0, freeSlots - estimatedUsedSlots - MIN_FREE_SLOTS_AFTER_PREFETCH);
                if (availSweepSlots <= 0) continue;
                int take = Math.min(rawTake, availSweepSlots * maxStack * unit);
                if (take <= 0) continue;
                int items = (take + unit - 1) / unit;
                int slotsNeeded = Math.max(1, (items + maxStack - 1) / maxStack);
                if (freeSlots - (estimatedUsedSlots + slotsNeeded) < MIN_FREE_SLOTS_AFTER_PREFETCH) continue;
                batchList.put(reqKey, take);
                estimatedUsedSlots += slotsNeeded;
            }
            int extraSlotBudget = Math.max(0, freeSlots - MIN_FREE_SLOTS_AFTER_PREFETCH - estimatedUsedSlots);
            // P0：本箱即使只覆盖部分当前刚需，也把本箱能供的未来需求顺路带走（不再要求 coversCurrentDeficits）。
            if (UpcomingDemandPlanner.shouldPiggybackPreFetch(batchList)) {
                populatePiggybackPreFetch(mc, nextChest, inv, chestStock, refStageIdx, batchList, extraSlotBudget);
            }

            if (!batchList.isEmpty()) {
                GtnhRtsMod.LOG.info("[ParallelJob] Chained storage sweep stop #{}/{} @{} (freeSlots={}, items={}): {}",
                        currentSweepStops + 1, ShoppingSweepPolicy.MAX_SWEEP_STOPS, nextChest, freeSlots, batchList.size(), batchList);
                currentSweepVisitedChests.addAll(triedInLoop);
                BlockPos3 hintAfterSweep = ShoppingSweepPolicy.selectNextSweepChest(
                        candidates, nextChest, triedInLoop, currentSweepStops + 1,
                        Math.max(0, freeSlots - estimatedUsedSlots), carryingUnprotectedHot);
                if (hintAfterSweep == null || WorldStation.isZeroWalkVirtualStorage(hintAfterSweep)) {
                    hintAfterSweep = resolvePostFetchTargetHint(refStageIdx, nextChest);
                }
                Map<ItemKey, Integer> localSweepReserve = FluidContainerReservationPolicy
                        .computeLocalChestSolidReservations(rawChestSnap, nextChest, globalSolidReserve);
                return new StorageFetchAction(nextChest, batchList, hintAfterSweep).forStage(refStageIdx)
                        .withReservedSolidItems(localSweepReserve);
            }
        }
        return null;
    }

    private static boolean coversCurrentDeficits(Map<ItemKey, Integer> pickup, Map<ItemKey, Integer> required) {
        for (Map.Entry<ItemKey, Integer> input : required.entrySet()) {
            if (pickup.getOrDefault(input.getKey(), 0) < input.getValue()) return false;
        }
        return true;
    }

    private void collectStageNonHotDeficits(Minecraft mc,
                                            Map<ItemKey, Integer> inv,
                                            ProductionPlan.PlannedStage stage,
                                            Map<ItemKey, Integer> deficitsOut) {
        boolean consumesUncoveredFluid = false;
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
            int netReq = computeNetRequiredAmountAfterStandingTank(stage, req.getKey(), req.getValue());
            if (netReq <= 0) continue;
            if (req.getKey().isFluid()) {
                consumesUncoveredFluid = true;
            }
            if (HotItemSafetyHelper.isHotKey(req.getKey())) continue;
            int have = StorageCapacity.countMatching(inv, req.getKey());
            int need = netReq - have;
            if (need > deficitsOut.getOrDefault(req.getKey(), 0)) {
                deficitsOut.put(req.getKey(), need);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            if (tool == null || HotItemSafetyHelper.isHotKey(tool)) continue;
            int missing = missingCopies(inv,stage,tool);
            if (missing > 0) deficitsOut.merge(tool,missing,Math::max);
        }
        FluidContainers.addStartContainers(mc, stage, consumesUncoveredFluid, deficitsOut);
    }

    private boolean anyUpcomingFluidStages() {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            if (ps.recipe.producesFluid() || FluidContainers.stageConsumesFluid(ps)) return true;
        }
        return false;
    }

    private static int totalMapValues(Map<ItemKey, Integer> m) {
        int sum = 0;
        for (int v : m.values()) sum += v;
        return sum;
    }

    /** 查找基地已注册工作站中距离玩家脚下 {@code feet} 最近的流体垃圾桶站点。 */
    private static WorldStation findNearestFluidTrash(BlockPos3 feet) {
        var access = com.rtsforeman.legacy.world.StorageAccessConfig.get();
        BlockPos3 bound = access.disposalTank();
        if (bound != null) {
            // 显式绑定后只向这个储罐排液。离线、被替换或禁止存入时保留单元。
            if (!access.canDisposeInto(bound, feet)
                    || !com.rtsforeman.legacy.compat.UnifiedStorageBridge.isDisposalTank(Minecraft.getMinecraft().theWorld, bound)) return null;
            return WorldStation.storage(bound, RtsI18n.zhEn("专用废液罐", "Waste tank"));
        }
        List<WorldStation> trashes = StationRegistry.get().getStationsOfType(StationType.FLUID_TRASH);
        if (trashes.isEmpty()) return null;
        WorldStation trash = trashes.get(0);
        double bestDist = feet != null ? trash.pos.distSq(feet) : 0.0D;
        for (int i = 1; i < trashes.size(); i++) {
            double d = feet != null ? trashes.get(i).pos.distSq(feet) : 0.0D;
            if (d < bestDist) {
                bestDist = d;
                trash = trashes.get(i);
            }
        }
        return trash;
    }

    private record FilledCells(int count, int amountMb) {
        static final FilledCells NONE = new FilledCells(0, 0);

        FilledCells plus(FilledCells other) {
            return new FilledCells(count + other.count, amountMb + other.amountMb);
        }
    }

    private static Map<String, FilledCells> filledCellCounts(Minecraft mc) {
        Map<String, FilledCells> counts = new HashMap<>();
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            FluidStack fs = FluidDisposeAction.filledUniversalCell(st);
            if (fs != null) counts.merge(fs.getFluid().getName().toLowerCase(Locale.ROOT),
                    new FilledCells(st.stackSize, fs.amount * st.stackSize), FilledCells::plus);
        }
        return counts;
    }

    private void updateRecyclableCells(Minecraft mc, int stageIdx) {
        if (cellsBeforeOutput == null && recyclableCells.isEmpty()) return;
        Map<String, FilledCells> after = filledCellCounts(mc);
        if (cellsBeforeOutput != null && activeStep instanceof IExecutionStep.FluidCollector collector) {
            RecipeStep recipe = plan.stages.get(stageIdx).recipe;
            recordFluidOutput(collector, recipe.primaryOutput, after, false);
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) recordFluidOutput(collector, extra.item, after, true);
            for (ItemKey input : plan.stages.get(stageIdx).consumedInputs.keySet()) {
                if (!input.isFluid()) continue;
                String name = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(input);
                FilledCells before = cellsBeforeOutput.getOrDefault(name, FilledCells.NONE);
                FilledCells now = after.getOrDefault(name, FilledCells.NONE);
                if (now.count() > 0 && !initialCellFluids.contains(name)
                        && (now.amountMb() < before.amountMb() || collector.drainedFluidMb(name) > 0)) {
                    recyclableCells.put(name, now);
                    verifiedByproducts.remove(name);
                }
            }
            cellsBeforeOutput = null;
        }
        // 取料、存放、消耗或人为改动后，数量无法对上就不再自动处理这种单元。
        recyclableCells.entrySet().removeIf(e -> !e.getValue().equals(after.get(e.getKey())));
        verifiedByproducts.retainAll(recyclableCells.keySet());
    }

    private void recordFluidOutput(IExecutionStep.FluidCollector collector, ItemKey output,
                                   Map<String, FilledCells> after, boolean byproduct) {
        if (!output.isFluid()) return;
        String name = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(output);
        if (name == null) return;
        FilledCells before = cellsBeforeOutput.getOrDefault(name, FilledCells.NONE);
        FilledCells now = after.getOrDefault(name, FilledCells.NONE);
        // 只有机器确认排出的毫桶数与通用单元净增量一致，且之前没有混入其他单元，才可回收。
        int drained = collector.drainedFluidMb(name);
        if (drained > 0 && now.amountMb() - before.amountMb() == drained && now.count() > before.count()
                && before.equals(recyclableCells.getOrDefault(name, FilledCells.NONE))) {
            recyclableCells.put(name, now);
            if (byproduct && (before.count() == 0 || verifiedByproducts.contains(name))) verifiedByproducts.add(name);
            else verifiedByproducts.remove(name);
        }
    }

    private boolean tryRecycleCells(Minecraft mc, BlockPos3 feet) {
        return tryRecycleCells(mc, feet, false);
    }

    private boolean tryRecycleCells(Minecraft mc, BlockPos3 feet, boolean finishing) {
        if (!RtsConfig.recycleFluidCells) return false;
        FluidDisposeAction recycle = recyclableCells.isEmpty() ? null : createUnneededFluidRecycleStep(mc, feet, finishing);
        if (recycle != null) {
            startStep(recycle, -1, false, false, recycle.getTargetPos());
            return true;
        }
        if (finishing || !RtsConfig.recoverStoredCells || !RtsConfig.returnFluidToTanks
                || !anyUpcomingFluidStages() || ProductionInventory.freeSlots(mc) < 2
                || FluidContainers.countTotalEmptyUniversalCells(mc) >= RtsConfig.fluidCellReserve) return false;
        return tryStoredPartialCell(mc, feet);
    }

    private boolean tryStoredPartialCell(Minecraft mc, BlockPos3 feet) {
        var registry = StationRegistry.get();
        var access = com.rtsforeman.legacy.world.StorageAccessConfig.get();
        Set<String> skip = new HashSet<>(failedCellReturns);
        skip.addAll(undisposableFluids);
        skip.addAll(filledCellCounts(mc).keySet());
        skip.add(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(plan.target));
        Map<ItemKey, Integer> reserved = reservations.protectedIngredients();
        for (ItemKey key : reserved.keySet()) skip.add(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key));
        for (var storage : registry.getStorageContentsSnapshot().entrySet()) {
            BlockPos3 pos = storage.getKey();
            if (registry.partialCellsAt(pos).isEmpty() || !access.isStorageReadable(pos, feet)
                    || registry.isAutomationBufferStorage(mc.theWorld, pos)) continue;
            for (var sample : registry.partialCellsAt(pos).entrySet()) {
                ItemKey key = sample.getKey();
                if (storage.getValue().getOrDefault(key, 0) <= 0 || !access.isStorageReadable(pos, feet, key)
                        || FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, key) > 0) continue;
                FluidStack fs = FluidDisposeAction.filledUniversalCell(sample.getValue());
                if (fs == null) continue;
                String name = fs.getFluid().getName().toLowerCase(Locale.ROOT);
                if (skip.contains(name)) continue;
                WorldStation tank = returnTank(mc, feet, fs);
                if (tank == null || tank.pos.equals(pos)) continue;
                recoveryFluid = name;
                recoveryDestination = tank;
                recoveryFetch = new StorageFetchAction(pos, Collections.singletonMap(key, 1), tank.pos)
                        .forCellReturn(stack -> {
                            FluidStack actual = FluidDisposeAction.filledUniversalCell(stack);
                            return actual != null && actual.amount == fs.amount && actual.isFluidEqual(fs)
                                    && actual.amount < ItemKeyAdapter.getContainerCapacity(stack)
                                    && access.isStorageReadable(pos, null, key)
                                    && canReturnTo(mc, tank.pos, actual) && !filledCellCounts(mc).containsKey(name);
                        });
                startStep(recoveryFetch, -1, false, false, pos);
                return true;
            }
        }
        return false;
    }

    private static boolean canReturnTo(Minecraft mc, BlockPos3 pos, FluidStack fs) {
        var access = com.rtsforeman.legacy.world.StorageAccessConfig.get();
        return RtsConfig.recycleFluidCells && RtsConfig.returnFluidToTanks && !WorldStation.isZeroWalkVirtualStorage(pos)
                && access.isStorageWritable(pos, null) && access.isStorageReadable(pos, null)
                && UnifiedStorageBridge.isDisposalTank(mc.theWorld, pos)
                && !StationRegistry.get().isAutomationBufferStorage(mc.theWorld, pos)
                && UnifiedStorageBridge.canReturnFluid(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), fs);
    }

    private static WorldStation returnTank(Minecraft mc, BlockPos3 feet, FluidStack fs) {
        if (!RtsConfig.returnFluidToTanks) return null;
        WorldStation best = null;
        double distance = Double.MAX_VALUE;
        for (WorldStation tank : StationRegistry.get().getStationsOfType(StationType.STORAGE)) {
            BlockPos3 p = tank.pos;
            if (!canReturnTo(mc, p, fs)) continue;
            TileEntity tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
            FluidStack current = UnifiedStorageBridge.isGtDigitalTank(tile)
                    ? UnifiedStorageBridge.readGtDigitalTank(tile) : UnifiedStorageBridge.readStandaloneFluidTank(tile);
            double score = p.distSq(feet) + (current == null ? 1.0e12 : 0);
            if (score < distance) {
                best = tank;
                distance = score;
            }
        }
        return best;
    }

    private Set<String> recyclableFluidNames(Minecraft mc, Map<ItemKey, Integer> protectedMap) {
        // 恢复订单或重新调度时，背包可能已改变。普通回收和危险流体应急处理共用相同的限制。
        Map<String, FilledCells> held = filledCellCounts(mc);
        recyclableCells.entrySet().removeIf(e -> !e.getValue().equals(held.get(e.getKey())));
        Set<String> names = new HashSet<>(recyclableCells.keySet());
        names.removeAll(undisposableFluids);
        names.remove(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(plan.target));
        for (ItemKey key : protectedMap.keySet()) {
            names.remove(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key));
        }
        return names;
    }

    private FluidDisposeAction createUnneededFluidRecycleStep(Minecraft mc, BlockPos3 feet, boolean finishing) {
        Map<ItemKey, Integer> protectedMap = reservations.protectedIngredients();
        Set<String> candidates = recyclableFluidNames(mc, protectedMap);
        if (candidates.isEmpty()) return null;
        String disposable = null;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            FluidStack fs = FluidDisposeAction.filledUniversalCell(st);
            if (fs == null) continue;
            String name = fs.getFluid().getName().toLowerCase(Locale.ROOT);
            if (!candidates.remove(name)) continue;
            WorldStation tank = returnTank(mc, feet, fs);
            if (tank != null) return FluidDisposeAction.returnToTank(tank, name, recyclableCells.get(name).count())
                    .expectVolume(recyclableCells.get(name).amountMb());
            if (!finishing && verifiedByproducts.contains(name) && RtsConfig.canVoidByproduct(name)
                    && isUnneededDisposableByproduct(name, protectedMap)) disposable = name;
        }
        if (disposable == null) return null;
        WorldStation trash = findNearestFluidTrash(feet);
        return trash == null ? null : new FluidDisposeAction(trash, disposable, recyclableCells.get(disposable).count())
                .expectVolume(recyclableCells.get(disposable).amountMb());
    }

    private static boolean isUnneededDisposableByproduct(String fluidName, Map<ItemKey, Integer> protectedMap) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        if ("water".equalsIgnoreCase(fluidName) || "oil".equalsIgnoreCase(fluidName)) return false;
        ItemKey fk = ItemKey.fluid(fluidName, fluidName);
        return StorageCapacity.countMatching(protectedMap, fk) <= 0;
    }

    /**
     * 可无头测试的纯 Java 停滞工序友好诊断信息格式化器
     * （将底层的 {@code NO_FREE_STATION} / {@code MISS_IN} 调试标记转换为易读的本地化提示文本）。
     */
    public static String formatFriendlyStallMessage(String targetDisplayName,
                                                    String stationDisplayName,
                                                    List<String> missingInputs,
                                                    List<String> missingTools,
                                                    List<String> lockedTools,
                                                    boolean noFreeStation,
                                                    boolean underpowered) {
        List<String> parts = new ArrayList<>();
        String itemSep = RtsI18n.zhEn("、", ", ");
        if (missingInputs != null && !missingInputs.isEmpty()) {
            parts.add(RtsI18n.zhEn("缺少材料 ", "Missing materials: ") + String.join(itemSep, missingInputs));
        }
        if (missingTools != null && !missingTools.isEmpty()) {
            parts.add(RtsI18n.zhEn("缺少工具/模具 ", "Missing tools/molds: ") + String.join(itemSep, missingTools));
        }
        if (lockedTools != null && !lockedTools.isEmpty()) {
            parts.add(RtsI18n.zhEn("工具/模具占用中 ", "Tools/molds busy: ") + String.join(itemSep, lockedTools));
        }
        if (underpowered) {
            String st = (stationDisplayName != null && !stationDisplayName.isEmpty())
                    ? stationDisplayName : RtsI18n.zhEn("机器", "Machine");
            parts.add(RtsI18n.zhEn("蒸汽或电力供应不足（" + st + "）", "Insufficient steam or power (" + st + ")"));
        } else if (noFreeStation) {
            String st = (stationDisplayName != null && !stationDisplayName.isEmpty())
                    ? stationDisplayName : RtsI18n.zhEn("工作站", "Station");
            parts.add(RtsI18n.zhEn("无可用机器/工作站（" + st + "）", "No available machine/station (" + st + ")"));
        }
        if (parts.isEmpty()) {
            return RtsI18n.zhEn("调度受阻：前置工序尚未就绪或所需机器不可用",
                    "Dispatch stalled: upstream stage not ready or required machine unavailable");
        }
        String stageName = (targetDisplayName != null && !targetDisplayName.isEmpty())
                ? targetDisplayName : RtsI18n.zhEn("当前工序", "Current Stage");
        return RtsI18n.zhEn(
                "调度受阻（工序「" + stageName + "」）：" + String.join("；", parts),
                "Dispatch stalled (stage '" + stageName + "'): " + String.join("; ", parts));
    }

    // 机器扫描半径可能大于仓储半径。走到远处合成站后，先核对开工地点的库存，再判定缺料。
    private boolean tryReturnForSupplies(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (supplyOrigin == null || supplyOrigin.equals(feet) || lastSupplyReturnProgress == completedCount) return false;
        return startSupplyReturn(feet, supplyOrigin, reservations.availableStock(mc),
                reservations.stockAfterReturn(mc, supplyOrigin));
    }

    boolean startSupplyReturn(BlockPos3 feet, BlockPos3 origin, Map<ItemKey, Integer> local,
                              Map<ItemKey, Integer> atOrigin) {
        if (lastSupplyReturnProgress == completedCount || atOrigin.isEmpty()) return false;
        for (ProductionPlan.PlannedStage stage : plan.stages) {
            if (completedStages[stage.stageIndex] || !areDependenciesComplete(stage)
                    || hasInputsPhysicallyAvailable(local, stage)
                    || (stage.station != null && findFreeCompatibleStation(stage, feet) == null)) continue;
            if (!hasInputsPhysicallyAvailable(atOrigin, stage)) continue;

            // 到达后仍由普通调度器重新核实并实际取料。旧缓存或空箱不能导致玩家反复折返。
            lastSupplyReturnProgress = completedCount;
            GtnhRtsMod.LOG.info("[ParallelJob] Returning to supply area for stage #{} {} (distance={} blocks)",
                    stage.stageIndex + 1, stage.recipe.primaryOutput, Math.round(Math.sqrt(origin.distSq(feet))));
            startStep(new ReturnForSuppliesAction(origin), -1, false, false, origin);
            return true;
        }
        return false;
    }

    private void diagnoseAndFailIdleStall(Minecraft mc) {
        Map<ItemKey, Integer> totalAvail = reservations.availableStock(mc);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        String friendlyFirst = null;
        int logged = 0;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (!areDependenciesComplete(s)) continue;
            StringBuilder diag = new StringBuilder();
            diag.append(s).append(" -> ");

            Map<ItemKey, String> missingIn = new LinkedHashMap<>();
            List<String> missingTools = new ArrayList<>();
            List<String> lockedTools = new ArrayList<>();
            String smelteryConflictDetail = null;
            boolean noFree = false;
            boolean underpowered = false;

            // 专项诊断匠魂冶炼炉固体炉格满载与残留反应性冲突流体导致的投炉阻塞原因
            if (s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null && mc.theWorld != null) {
                BlockPos3 targetSm = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, s);
                BlockPos3 smPos = targetSm != null ? targetSm : s.station.pos;
                TileEntity smTe = mc.theWorld.getTileEntity(smPos.x, smPos.y, smPos.z);
                int cap = TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                int meltingNow = countCurrentlyMeltingItemsOn(smPos);
                if (meltingNow >= cap) {
                    diag.append("SMELTERY_SLOTS_FULL(").append(meltingNow).append("/").append(cap).append(") ");
                    smelteryConflictDetail = RtsI18n.zhEn(
                            "冶炼炉炉格已满（" + meltingNow + "/" + cap + "）",
                            "Smeltery solid slots full (" + meltingNow + "/" + cap + ")");
                }
                String sFluid = s.recipe.primaryOutput != null ? s.recipe.primaryOutput.getSmelteryFluidName() : null;
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Map<String, Integer> curSmFluids = TinkersRecipeBridge.smelteryAmounts(smTe);
                List<TinkersRecipeBridge.AlloyReactionRule> possible = TinkersRecipeBridge.applicableAlloys(
                        curSmFluids, sFluid, s.expectedOutputCount, sAllowed);
                String badAlloy = TinkersRecipeBridge.findReactingAlloyOutput(
                        possible, curSmFluids.keySet(), sFluid, sAllowed);
                if (badAlloy != null) {
                    String conflictFl = TinkersRecipeBridge.findConflictingResidualFluid(
                            possible, curSmFluids.keySet(), sFluid, sAllowed);
                    diag.append("SMELTERY_REACTIVE_FLUID[conflict=").append(conflictFl)
                            .append(", with=").append(sFluid).append(" -> ").append(badAlloy).append("] ");
                    smelteryConflictDetail = RtsI18n.zhEn(
                            "冶炼炉残留冲突流体 " + conflictFl + "（会与 " + sFluid + " 意外反应生成 " + badAlloy + "）",
                            "Smeltery holds reactive residual fluid " + conflictFl
                                    + " (would react with " + sFluid + " into " + badAlloy + ")");
                }
            }

            WorldStation free = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && free == null) {
                noFree = true;
                diag.append("NO_FREE_STATION(").append(s.station.displayName).append(") ");
            } else if (free != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                int candSteamLt = GtMachineInspector.estimateSteamDemandLt(free);
                int candTierEu = s.recipe.minTier > 0 ? (8 << (2 * Math.min(s.recipe.minTier, 6))) : 0;
                long candEuT = GtMachineInspector.estimateElectricDemandEuT(free, candTierEu);
                if (!GtMachineInspector.canDispatchWithinPowerBudget(
                        0, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        0L, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)
                        || free.isUnderpowered()) {
                    underpowered = true;
                    diag.append("UNDERPOWERED(").append(free.displayName).append(") ");
                }
            }
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                int have = StorageCapacity.countMatching(totalAvail, req.getKey());
                if (have < netReq) {
                    String unit = req.getKey().isFluid() ? "L" : "";
                    missingIn.put(req.getKey(), req.getKey().displayName + " (" + have + unit + "/" + netReq + unit + ")");
                    diag.append("MISS_IN[").append(req.getKey().displayName)
                            .append(" (").append(req.getKey().canonicalKey()).append("): have=")
                            .append(have).append("/need=").append(netReq).append("] ");
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (missingCopies(totalAvail,s,tool) > 0) {
                    missingTools.add(tool.displayName);
                    diag.append("MISS_TOOL[").append(tool.displayName)
                            .append(" (").append(tool.canonicalKey()).append(")] ");
                } else if (isAnyToolLocked(Collections.singletonList(tool))) {
                    lockedTools.add(tool.displayName);
                    diag.append("LOCKED_TOOL[").append(tool.displayName).append("] ");
                }
            }
            // 补料无法解除机器或工具占用、供电不足、冶炼炉冲突，保留这些工序的暂停保护。
            if (lockedTools.isEmpty() && !noFree && !underpowered && smelteryConflictDetail == null) {
                inputStall.recordStage(missingIn.keySet(), !missingTools.isEmpty(), exhaustedStoragesForKey);
            }
            GtnhRtsMod.LOG.error("[ParallelJob] IDLE STALL blocked stage: {}", diag);
            if (friendlyFirst == null) {
                String stName = s.station != null ? s.station.displayName : RtsI18n.machineName(s.recipe.machineId);
                // 若原料与工具均齐备而仅因冶炼炉炉格满载或残留反应性流体受阻，直接向玩家展示精确的冶炼炉冲突提示
                if (smelteryConflictDetail != null && missingIn.isEmpty() && missingTools.isEmpty()
                        && lockedTools.isEmpty() && !noFree && !underpowered) {
                    friendlyFirst = RtsI18n.zhEn(
                            "调度受阻（工序「" + s.recipe.primaryOutput.displayName + "」）：" + smelteryConflictDetail,
                            "Dispatch stalled (stage '" + s.recipe.primaryOutput.displayName + "'): " + smelteryConflictDetail);
                } else {
                    friendlyFirst = formatFriendlyStallMessage(
                            s.recipe.primaryOutput.displayName, stName,
                            new ArrayList<>(missingIn.values()), missingTools, lockedTools, noFree, underpowered);
                }
                String symptom = underpowered && missingIn.isEmpty() && missingTools.isEmpty() && !noFree
                        ? RtsI18n.zhEn("供能检查未通过，请核对蒸汽或电力供应", "Power check failed. Verify steam or electricity")
                        : friendlyFirst;
                stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                        TaskReport.stage(s, plan.stages.size(), free == null ? s.station : free), symptom, "");
            }
            if (++logged >= 8) break;
        }
        failureReason = friendlyFirst != null
                ? friendlyFirst
                : formatFriendlyStallMessage(null, null, null, null, null, false, false);
        highlightedTarget = null;
        state = State.FAILED;
    }

    /**
     * 工艺机器输入槽管道常备流体抵扣与完工保留策略（零 Minecraft 类依赖）：
     * <ul>
     *   <li>按具体空闲单方块机器坐标 {@code stationPos} 与原生流体注册名对未启动阶段顺序分配可用输入槽实量，严禁同一储槽跨多阶段重复记账；</li>
     *   <li>若同一机器前序阶段需求异种流体（冲突清槽），立即将该机器标记为已污染不再向后续阶段预支现有流体；</li>
     *   <li>完工回收阶段保留开局前本就存在的常备流体及外部管道持续补入的流体，仅回收本轮任务自行倒入且超出常备基线的有限盈余。</li>
     * </ul>
     */
    public static final class PipedInputFluidPolicy {
        private PipedInputFluidPolicy() {}

        /**
         * 为绑定在指定空闲单方块机器 {@code stationPos} 上的单个待启动阶段分配可抵扣的常备输入流体毫桶数，
         * 并实时扣减该机器剩余可分配储量；若遇到异种流体冲突则标记该机器禁止后续阶段透支。
         */
        public static Map<String, Integer> allocateStageCreditsForStation(
                Map<BlockPos3, Map<String, Integer>> availableByStationFluid,
                Set<BlockPos3> taintedConflictStations,
                BlockPos3 stationPos,
                Map<String, Integer> stageFluidNeeds) {
            if (availableByStationFluid == null || stationPos == null
                    || stageFluidNeeds == null || stageFluidNeeds.isEmpty()) {
                return Collections.emptyMap();
            }
            if (taintedConflictStations != null && taintedConflictStations.contains(stationPos)) {
                return Collections.emptyMap();
            }
            Map<String, Integer> tankMap = availableByStationFluid.get(stationPos);
            if (tankMap == null || tankMap.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, Integer> allocated = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> req : stageFluidNeeds.entrySet()) {
                String rawName = req.getKey();
                int needMb = req.getValue() != null ? req.getValue() : 0;
                if (rawName == null || rawName.trim().isEmpty() || needMb <= 0) continue;
                String norm = rawName.trim().toLowerCase(Locale.ROOT);
                boolean hasForeignFluid = false;
                for (Map.Entry<String, Integer> te : tankMap.entrySet()) {
                    if (te.getValue() != null && te.getValue() > 0 && !norm.equals(te.getKey())) {
                        hasForeignFluid = true;
                        break;
                    }
                }
                if (hasForeignFluid) {
                    if (taintedConflictStations != null) {
                        taintedConflictStations.add(stationPos);
                    }
                    return Collections.emptyMap();
                }
                int avail = Math.max(0, tankMap.getOrDefault(norm, 0));
                if (avail > 0) {
                    int credit = Math.min(needMb, avail);
                    tankMap.put(norm, avail - credit);
                    allocated.put(norm, credit);
                }
            }
            return allocated;
        }

        /**
         * 判断机器工序完工进入 {@code RETRIEVE_AND_CLEANUP} 时是否应保留输入流体槽内的当前流体而不抽空：
         * <ul>
         *   <li>{@code pouredByThisRunMb <= 0}：本轮从未向该槽倾倒过流体，属开局常备或外部管道自动注入资产，必须保留；</li>
         *   <li>{@code curTankMb <= initialStandingMb}：剩余液量未超过本轮开局前的常备基线，必须保留；</li>
         *   <li>{@code curTankMb > initialStandingMb + pouredByThisRunMb}：运行期间液量超出“初始基线+本轮倾倒量”，证明外部供液管线正持续注入，严禁逆向抽水对抗管线；</li>
         *   <li>其余情形（{@code initialStandingMb < curTankMb <= initialStandingMb + pouredByThisRunMb}）：确系本轮容器超额倒入的有限残液（如向空流体固化机倒入 1000L 熔融钢剩余 424L），返回 {@code false} 正常抽回空单元。</li>
         * </ul>
         */
        public static boolean shouldRetainInputTankFluidOnCleanup(int curTankMb,
                                                                  int initialStandingMb,
                                                                  int pouredByThisRunMb) {
            if (curTankMb <= 0) {
                return true;
            }
            if (pouredByThisRunMb <= 0) {
                return true;
            }
            int safeInitial = Math.max(0, initialStandingMb);
            if (curTankMb <= safeInitial) {
                return true;
            }
            return (long) curTankMb > (long) safeInitial + (long) pouredByThisRunMb;
        }
    }

    /**
     * 处理熔炉后台挂起、烧制结束或超时后的恢复，以及 F6 手动暂停。
     */
    public static final class FurnaceSuspendPolicy {
        public static final int MIN_SUSPEND_REMAINING_TICKS = 60;
        public static final int IDLE_WAIT_CONFIRM_TICKS = 5;
        /** 解除挂起后的保护宽限期（200 tick = 10 秒），在此期间禁止重复触发熔炉自动挂起。 */
        public static final int POST_RESUME_GRACE_TICKS = 200;
        /** 预估烧制剩余时间归零后允许继续维持挂起态的最大核验等待 tick（60 tick = 3 秒）。 */
        public static final int MAX_OVERTIME_VERIFY_TICKS = 60;

        private FurnaceSuspendPolicy() {}

        public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep,
                                                          boolean hasRunningFurnaceOrSmelter,
                                                          long maxRemainingTicks,
                                                          int idleWaitTicks) {
            return !hasActiveStep && hasRunningFurnaceOrSmelter
                    && maxRemainingTicks >= MIN_SUSPEND_REMAINING_TICKS
                    && idleWaitTicks >= IDLE_WAIT_CONFIRM_TICKS;
        }

        /**
         * 会话级自动挂起门控：当自动化看门狗锁定（{@code watchLockedAutomation}）或刚恢复尚处于宽限期时，
         * 一律禁止进入熔炉挂起，确保无人值守测试与刚唤醒后的收料流程连续推进。
         */
        public static boolean shouldAutoSuspendSession(boolean hasActiveStep,
                                                       boolean hasRunningFurnaceOrSmelter,
                                                       long maxRemainingTicks,
                                                       int idleWaitTicks,
                                                       boolean watchLockedAutomation,
                                                       int postResumeGraceTicks) {
            if (watchLockedAutomation || postResumeGraceTicks > 0) {
                return false;
            }
            return shouldAutoSuspendForFurnace(hasActiveStep, hasRunningFurnaceOrSmelter, maxRemainingTicks, idleWaitTicks);
        }

        public static boolean isCookingComplete(boolean hasAnyStillWorking) {
            return !hasAnyStillWorking;
        }

        /**
         * 判断处于熔炉自动挂起态（非用户 F6 手动暂停）的任务是否应当立即自动唤醒：
         * 所有机器均已停止工作，或预估烧制时间已归零且超时满 {@link #MAX_OVERTIME_VERIFY_TICKS} 时立即自动恢复以开窗核验产物。
         */
        public static boolean shouldAutoResumeSuspendedFurnace(boolean userPaused,
                                                               boolean furnaceSuspended,
                                                               boolean anyStillWorking,
                                                               long maxRemainingTicks,
                                                               int overtimeSuspendedTicks) {
            if (userPaused || !furnaceSuspended) {
                return false;
            }
            if (isCookingComplete(anyStillWorking)) {
                return true;
            }
            return maxRemainingTicks <= 0L && overtimeSuspendedTicks >= MAX_OVERTIME_VERIFY_TICKS;
        }
    }

    /** 计算一趟能从多个箱子带走多少材料，减少箱子和机器之间的往返。 */
    public static final class ShoppingSweepPolicy {
        public static final double SWEEP_CLUSTER_RADIUS = 14.0D;
        public static final int MAX_SWEEP_STOPS = 6;
        public static final int MAX_SOLID_PREFETCH_CAP = 256;
        public static final int MIN_FREE_SLOTS_FOR_SWEEP = MIN_FREE_SLOTS_AFTER_PREFETCH + 2;

        private ShoppingSweepPolicy() {}

        public static boolean canContinueSweep(int sweepStopsSoFar, int freeSlots, boolean carryingUnprotectedHotItem) {
            return !carryingUnprotectedHotItem
                    && sweepStopsSoFar < MAX_SWEEP_STOPS
                    && freeSlots > MIN_FREE_SLOTS_FOR_SWEEP;
        }

        public static boolean isWithinSweepRange(BlockPos3 playerFeet, BlockPos3 storagePos) {
            if (storagePos == null) return false;
            if (WorldStation.isZeroWalkVirtualStorage(storagePos)) return true;
            if (playerFeet == null) return false;
            return ChestIndexAction.Routing.travelScore(playerFeet, storagePos)
                    <= SWEEP_CLUSTER_RADIUS * SWEEP_CLUSTER_RADIUS + 1.0E-6D;
        }

        public static BlockPos3 selectNextSweepChest(
                List<StationRegistry.StorageSelector.FetchCandidate> candidates,
                BlockPos3 playerFeet,
                Set<BlockPos3> visitedChests,
                int sweepStopsSoFar,
                int freeSlots,
                boolean carryingUnprotectedHotItem) {
            if (!canContinueSweep(sweepStopsSoFar, freeSlots, carryingUnprotectedHotItem)) return null;
            if (candidates == null || candidates.isEmpty()) return null;

            List<StationRegistry.StorageSelector.FetchCandidate> withMandatory = new ArrayList<>();
            List<StationRegistry.StorageSelector.FetchCandidate> upcomingOnly = new ArrayList<>();
            for (StationRegistry.StorageSelector.FetchCandidate c : candidates) {
                if (c == null || c.pos == null || c.availableQty <= 0) continue;
                if (visitedChests != null && visitedChests.contains(c.pos)) continue;
                if (!isWithinSweepRange(playerFeet, c.pos)) continue;
                if (c.mandatoryMatches > 0) {
                    withMandatory.add(c);
                } else if (c.upcomingMatches > 0) {
                    upcomingOnly.add(c);
                }
            }
            if (!withMandatory.isEmpty()) {
                return StationRegistry.StorageSelector.selectBestFetch(withMandatory, playerFeet);
            }
            if (upcomingOnly.isEmpty()) return null;

            // 在仓储区仅含后续工序物料的箱子中，优先选择零走位虚拟存储，否则选最近箱子（<= 3m 内按 upcomingMatches 数量决胜）
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                if (WorldStation.isZeroWalkVirtualStorage(c.pos)) {
                    return c.pos;
                }
            }
            double minDist = Double.MAX_VALUE;
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d < minDist) minDist = d;
            }
            StationRegistry.StorageSelector.FetchCandidate best = null;
            double bestDist = Double.MAX_VALUE;
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > minDist + StationRegistry.StorageSelector.LOCAL_CLUSTER_TOLERANCE + 1.0E-6D) continue;
                boolean better = (best == null)
                        || (c.upcomingMatches > best.upcomingMatches)
                        || (c.upcomingMatches == best.upcomingMatches && d < bestDist - 1.0E-6D)
                        || (c.upcomingMatches == best.upcomingMatches && Math.abs(d - bestDist) <= 1.0E-6D
                                && c.availableQty > best.availableQty);
                if (better) {
                    best = c;
                    bestDist = d;
                }
            }
            return best != null ? best.pos : null;
        }

        /**
         * 计算需从当前容器提取的物品/流体总量：将固体物料预取上限从 {@code 64} 提升至
         * {@code Math.min(256, actualUpcomingDemand)}，同时严格限制在 {@code extraSlotBudget} 槽位预算以内。
         */
        public static int computePreFetchQuantity(int alreadyHave, int alreadyPlanned, int totalUpcomingDemand,
                                                  int availInChest, int maxStackSize, boolean isFluid,
                                                  int extraSlotBudget) {
            return computePreFetchQuantity(alreadyHave, alreadyPlanned, totalUpcomingDemand,
                    availInChest, maxStackSize, isFluid, isFluid ? 1000 : 1, extraSlotBudget);
        }

        /**
         * 支持真实流体容器单件容量 {@code perContainerAmount} 与真实堆叠上限 {@code maxStackSize} 的顺路预取预算计算，
         * 防止将不可堆叠的水陶桶/铁桶（{@code maxStackSize == 1}）误按 64 堆叠流体单元估算而撑爆玩家背包。
         */
        public static int computePreFetchQuantity(int alreadyHave, int alreadyPlanned, int totalUpcomingDemand,
                                                  int availInChest, int maxStackSize, boolean isFluid,
                                                  int perContainerAmount, int extraSlotBudget) {
            int safePlanned = Math.max(0, alreadyPlanned);
            int remainingDemand = Math.max(0, totalUpcomingDemand - Math.max(0, alreadyHave));
            int demandCap = isFluid
                    ? Math.min(16000, remainingDemand)
                    : Math.min(MAX_SOLID_PREFETCH_CAP, remainingDemand);
            int desired = Math.min(Math.max(0, availInChest), Math.max(safePlanned, demandCap));
            if (desired <= safePlanned) return safePlanned;

            // 按容器真实单件毫桶数与真实堆叠上限折算所需背包格数
            int unit = isFluid ? Math.max(1, perContainerAmount) : 1;
            int safeStack = Math.max(1, maxStackSize);
            int itemsBefore = safePlanned > 0 ? (safePlanned + unit - 1) / unit : 0;
            int slotsBefore = itemsBefore > 0 ? Math.max(1, (itemsBefore + safeStack - 1) / safeStack) : 0;
            int maxAllowedSlots = slotsBefore + Math.max(0, extraSlotBudget);
            if (maxAllowedSlots <= 0) return safePlanned;

            int itemsDesired = (desired + unit - 1) / unit;
            int slotsDesired = Math.max(1, (itemsDesired + safeStack - 1) / safeStack);
            if (slotsDesired <= maxAllowedSlots) {
                return desired;
            }
            int clamped = Math.min(desired, maxAllowedSlots * safeStack * unit);
            return Math.max(safePlanned, clamped);
        }
    }

    /**
     * 单趟存储提取容量封顶与多波次流式投料策略（零 Minecraft 类依赖，同时覆盖储物抽屉、普通箱子与 AE2 终端）：
     * <ul>
     *   <li>根据存储容器内真实盛装物品/流体容器的 {@code maxStackSize}（如 {@code clayBucketWater@0} / {@code water_bucket} 为 {@code 1}，
     *       {@code IC2:itemFluidCell} 为 {@code 64}）与单件容量 {@code perContainerAmount}，将单趟提取量严格封顶在
     *       {@code Math.max(0, effectiveFreeSlots - 2) * maxStackSize * perContainerAmount + mergeableExistingSpace * perContainerAmount}；</li>
     *   <li>当背包可用空槽已降至安全底线（{@code <= 2} 格）且玩家随身已集齐至少 1 批完整机器输入（{@code alreadyCarried >= singleBatchMin}）时，
     *       本轮剩余缺口封顶返回 {@code 0}，直接放行玩家前往单方块/多方块机器倾倒当前波次（{@code Wave 1 -> 倾倒腾空槽位 -> Wave 2}），
     *       无缝支持 {@code 16,000L..64,000L+} 不可堆叠流体桶的分波次流式补液！</li>
     * </ul>
     */
    public static final class FetchCapacityPolicy {
        /** 单趟取物后必须保留的最低空闲主背包槽位数（供机器退回空桶/副产物周转）。 */
        public static final int MIN_SPARE_INV_SLOTS_AFTER_FETCH = 2;
        /** 可分波次流式投料的机器/补料工序单波次输入槽位估算上限。 */
        public static final int MAX_SINGLE_WAVE_INPUT_SLOTS = 12;

        private FetchCapacityPolicy() {}

        /** 根据当前有效空闲槽位、可合并半组余量、真实容器堆叠上限与首波最低批量门槛，裁算本趟允许提取的最大物料/流体量。 */
        public static int computeMaxFetchAmountForTrip(int requestedAmount,
                                                       int effectiveFreeInvSlots,
                                                       int containerMaxStackSize,
                                                       int perContainerAmount,
                                                       int mergeableExistingSpaceInInv,
                                                       int alreadyCarriedAmount,
                                                       int singleBatchMinAmount) {
            if (requestedAmount <= 0) {
                return 0;
            }
            int safeStack = Math.max(1, containerMaxStackSize);
            int safeUnit = Math.max(1, perContainerAmount);
            int safeMerge = Math.max(0, mergeableExistingSpaceInInv);
            int safeMinBatch = Math.max(1, singleBatchMinAmount);
            int usableEmptySlots = Math.max(0, effectiveFreeInvSlots - MIN_SPARE_INV_SLOTS_AFTER_FETCH);
            long maxItems = (long) usableEmptySlots * (long) safeStack + (long) safeMerge;
            if (maxItems <= 0L) {
                // 若随身已够至少 1 批机器输入，本轮不再强挤最后 2 格安全余量，立即放行去机器倾倒首波
                if (alreadyCarriedAmount >= safeMinBatch) {
                    return 0;
                }
                if (effectiveFreeInvSlots <= 0) {
                    return 0;
                }
                // 尚未凑够首波最低 1 批且仍有空槽时，紧急借用至仅留 1 格兜底以打破启动饥饿
                int emergencySlots = Math.max(1, effectiveFreeInvSlots - 1);
                maxItems = (long) emergencySlots * (long) safeStack;
            }
            long maxAmount = Math.min((long) Integer.MAX_VALUE, maxItems * (long) safeUnit);
            return (int) Math.min((long) requestedAmount, maxAmount);
        }

        /** 对支持多波次流式装填的机器/收取补料工序，将单次前置腾槽需求封顶在 {@link #MAX_SINGLE_WAVE_INPUT_SLOTS} 格。 */
        public static int clampSingleWaveSlotEstimate(int rawEstimatedSlots, boolean streamableMachineOrCollect) {
            int safeRaw = Math.max(0, rawEstimatedSlots);
            if (!streamableMachineOrCollect) {
                return safeRaw;
            }
            return Math.min(MAX_SINGLE_WAVE_INPUT_SLOTS, safeRaw);
        }

        /** 判断当前随身携带的部分输入波次是否已满足机器流式先行启动条件（工具齐全且每种原料均已集齐至少 1 批）。 */
        public static boolean canStreamPartialWaveToMachine(boolean isMachineRecipe,
                                                            boolean allToolsCarried,
                                                            boolean atLeastOneBatchCarried,
                                                            boolean allRemainingDeficitsSlotCapped) {
            return isMachineRecipe && allToolsCarried && atLeastOneBatchCarried && allRemainingDeficitsSlotCapped;
        }
    }

    /**
     * 背包和箱子都没有空格时，先检查能否合并已有的物品堆。
     * 无法腾出空间且缺少启动材料时报告满仓，避免到达机器后才发现缺料。
     */
    public static final class StorageFullGuardPolicy {
        private StorageFullGuardPolicy() {}

        /** 终端一次只送到一个箱子。没有空槽时，半组余量至少要能放下本次整叠。 */
        public static int terminalDepositSlots(int free, int matchingCount, int limit, int requested) {
            if (requested <= 0) return 0;
            if (free != 0) return Math.max(1, free);
            return computePartialStackMergeRoom(matchingCount, limit) >= requested ? 1 : 0;
        }

        public static boolean tryNextDepositChest(boolean noFittingSlot, int attemptsWithoutTransfer) {
            return noFittingSlot || attemptsWithoutTransfer > 0;
        }

        public static int depositTarget(int freeSlots, int evictableSlots, int requiredFreeSlots) {
            return Math.min(freeSlots + evictableSlots, requiredFreeSlots + 2);
        }

        /** 计算满槽位箱子中某类可堆叠物品现有的未满组槽位还能额外合并容纳多少件同类物品。 */
        public static int computePartialStackMergeRoom(int chestTotalCount, int maxStackSize) {
            if (chestTotalCount <= 0 || maxStackSize <= 1) {
                return 0;
            }
            int partialRem = chestTotalCount % maxStackSize;
            return partialRem > 0 ? (maxStackSize - partialRem) : 0;
        }

        /** 判断是否处于“无箱可卸、无物可取、随身物料不足且空闲背包槽已触底”的背包+仓储双满死锁态。 */
        public static boolean shouldAbortForFullInventoryAndStorage(boolean depositActionAvailable,
                                                                    boolean fetchActionAvailable,
                                                                    boolean readyToLaunchWithCarriedInputs,
                                                                    int freeInvSlots) {
            if (depositActionAvailable || fetchActionAvailable || readyToLaunchWithCarriedInputs) {
                return false;
            }
            return freeInvSlots <= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
        }
    }

    /**
     * 可无头测试的纯 Java 收益（ROI）决策策略：对比原地等待（{@code Mode.FULL}）与往返跑路
     * + 二次开 GUI（{@code Mode.LOAD_ONLY}）的耗时，并处理邻近机器就绪时的立即抢占收取。
     */
    public static final class TravelAwareDispatchPolicy {
        public static final int INLINE_STAY_MAX_TICKS = 65;
        public static final int SOLO_INLINE_MAX_TICKS = 80;
        public static final double ADJACENT_COLLECT_RADIUS = 5.5D;
        public static final double SPRINT_BLOCKS_PER_TICK = 0.28D;
        public static final int GUI_REOPEN_OVERHEAD_TICKS = 16;

        private TravelAwareDispatchPolicy() {}

        public static int estimateRoundTripWalkTicks(double oneWayBlocks) {
            if (!Double.isFinite(oneWayBlocks)) return Integer.MAX_VALUE;
            double walkEachWay = Math.max(0.0D, oneWayBlocks - 2.5D);
            int walkTicks = (int) Math.ceil((2.0D * walkEachWay) / SPRINT_BLOCKS_PER_TICK);
            return walkTicks + GUI_REOPEN_OVERHEAD_TICKS;
        }

        public static boolean shouldRunAsync(boolean isMultiblock,
                                             boolean producesHotUnprotected,
                                             boolean isChancedOutput,
                                             boolean exceedsSingleLoadCapacity,
                                             int estimatedDurationTicks,
                                             boolean hasOtherWork,
                                             double nearestOtherWorkDistBlocks) {
            if (isMultiblock || producesHotUnprotected || isChancedOutput || exceedsSingleLoadCapacity) {
                return true;
            }
            if (!hasOtherWork) {
                return estimatedDurationTicks > SOLO_INLINE_MAX_TICKS;
            }
            if (estimatedDurationTicks > INLINE_STAY_MAX_TICKS) {
                return true;
            }
            return estimatedDurationTicks > estimateRoundTripWalkTicks(nearestOtherWorkDistBlocks);
        }

        public static final double CHAIN_COLLECT_RADIUS = 10.0D;

        public static boolean shouldPreemptWithAdjacentCollect(double collectDistBlocks, boolean machineStillWorking) {
            return !machineStillWorking && collectDistBlocks <= ADJACENT_COLLECT_RADIUS;
        }

        public static boolean shouldChainReadyCollectBeforePending(boolean isReadyToCollectNow,
                                                                   double collectDistBlocks,
                                                                   double pendingStageDistBlocks) {
            if (!isReadyToCollectNow || !Double.isFinite(collectDistBlocks)) {
                return false;
            }
            if (collectDistBlocks <= CHAIN_COLLECT_RADIUS) {
                return true;
            }
            return Double.isFinite(pendingStageDistBlocks)
                    && collectDistBlocks * 2.0D < pendingStageDistBlocks;
        }
    }

    /**
     * 可无头测试的纯 Java 匠魂冶炼炉并行熔炼防误合金守卫。
     * 禁止将容易发生合金反应的纯金属（如 铜+锡->青铜、钴+阿迪特->玛玉灵）同炉混烧，
     * 除非所有参与并行的熔化子工序全部专供同一道对应的 {@code TIC_SMELTERY_ALLOY} 合金工序。
     */
    public static final class SmelteryMeltGuardPolicy {
        private SmelteryMeltGuardPolicy() {}

        public static String resolveAllowedAlloyForMelt(ProductionPlan plan,
                                                        boolean[] completedStages,
                                                        ProductionPlan.PlannedStage meltStage) {
            if (plan == null || meltStage == null
                    || meltStage.recipe.kind != RecipeStep.Kind.TIC_SMELTERY_MELT) {
                return null;
            }
            String foundAlloy = null;
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == meltStage.stageIndex) continue;
                if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
                ProductionPlan.PlannedStage cand = plan.stages.get(i);
                if (!cand.dependsOn.contains(meltStage.stageIndex)) continue;
                if (cand.recipe.kind != RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    return null;
                }
                String alloyFluid = cand.recipe.primaryOutput != null
                        ? cand.recipe.primaryOutput.getSmelteryFluidName()
                        : null;
                if (alloyFluid == null || alloyFluid.isEmpty()) {
                    return null;
                }
                if (foundAlloy == null) {
                    foundAlloy = alloyFluid;
                } else if (!foundAlloy.equalsIgnoreCase(alloyFluid)) {
                    return null;
                }
            }
            return foundAlloy;
        }

        /**
         * 多匠魂冶炼炉下游亲和度解析：
         * 为 {@code TIC_SMELTERY_MELT} 或 {@code TIC_SMELTERY_ALLOY} 工序沿 DAG {@code dependsOn} 向下游追踪直接或经由炉内合金关联的
         * {@code TIC_CASTING_TABLE} / {@code TIC_CASTING_BASIN} 站点，返回其绑定的 {@code linkedSmelteryPos}。
         */
        public static BlockPos3 resolveDownstreamLinkedSmelteryPos(ProductionPlan plan,
                                                                   ProductionPlan.PlannedStage smelteryStage) {
            if (plan == null || smelteryStage == null) return null;
            RecipeStep.Kind k = smelteryStage.recipe.kind;
            if (k != RecipeStep.Kind.TIC_SMELTERY_MELT
                    && k != RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                return smelteryStage.station != null ? smelteryStage.station.pos : null;
            }
            Set<Integer> upstreamSet = new HashSet<>();
            upstreamSet.add(smelteryStage.stageIndex);
            for (int i = smelteryStage.stageIndex + 1; i < plan.stages.size(); i++) {
                ProductionPlan.PlannedStage cand = plan.stages.get(i);
                boolean depends = false;
                for (int dep : cand.dependsOn) {
                    if (upstreamSet.contains(dep)) {
                        depends = true;
                        break;
                    }
                }
                if (!depends) continue;
                RecipeStep.Kind ck = cand.recipe.kind;
                if (ck == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    upstreamSet.add(cand.stageIndex);
                } else if ((ck == RecipeStep.Kind.TIC_CASTING_TABLE
                        || ck == RecipeStep.Kind.TIC_CASTING_BASIN)
                        && cand.station != null && cand.station.getLinkedSmelteryPos() != null) {
                    return cand.station.getLinkedSmelteryPos();
                }
            }
            return smelteryStage.station != null ? smelteryStage.station.pos : null;
        }

        /**
         * 计算在不超过冶炼炉液体总容量 {@code maxLiquidMb} 的前提下，本波次最多允许装入多少件该固体原料。
         * 在 TConstruct {@code SmelteryLogic.heatItems()} 中，若 {@code result.amount > maxLiquid - currentLiquid}，
         * 槽内已加热到 100% 的原料会被永久挂入 {@code waitingSlots} 拒绝熔化。
         */
        public static int computeMaxFitItemsForSmelteryTank(int curTotalLiquidMb,
                                                            int alreadyQueuedWaveMb,
                                                            int perItemMb,
                                                            int maxLiquidMb,
                                                            int remainingItemsNeeded) {
            if (remainingItemsNeeded <= 0) return 0;
            if (maxLiquidMb <= 0 || perItemMb <= 0) return remainingItemsNeeded;
            int freeMb = maxLiquidMb - (Math.max(0, curTotalLiquidMb) + Math.max(0, alreadyQueuedWaveMb));
            if (freeMb < perItemMb) {
                return 0;
            }
            return Math.min(remainingItemsNeeded, freeMb / perItemMb);
        }

        /**
         * 当小型冶炼炉（如 1x1x1 容量 1440 mB）液体余量不足以继续熔化下一件原料（如第 2 份 1000 mB 玻璃粉）时，
         * 计算下游浇铸台/浇铸盆（{@code TIC_CASTING_TABLE} / {@code TIC_CASTING_BASIN}）当前可立即流式放出多少批成品以腾空炉缸。
         */
        public static int computeStreamingCastSliceBatches(int curTargetFluidMb,
                                                           int castFluidPerBatchMb,
                                                           int remainingCastBatches) {
            if (castFluidPerBatchMb <= 0 || remainingCastBatches <= 0 || curTargetFluidMb < castFluidPerBatchMb) {
                return 0;
            }
            return Math.min(remainingCastBatches, curTargetFluidMb / castFluidPerBatchMb);
        }

        /** 判断炉缸剩余容量是否不足以再熔化一件原料，且没有下游浇铸可以先腾出空间。 */
        public static boolean isTankCapacityDeadlocked(int curTotalLiquidMb,
                                                       int nextItemMb,
                                                       int maxLiquidMb,
                                                       int drainableCastBatches) {
            return maxLiquidMb > 0
                    && nextItemMb > 0
                    && (Math.max(0, curTotalLiquidMb) + nextItemMb > maxLiquidMb)
                    && drainableCastBatches <= 0;
        }

        public static boolean canCoBatchMeltStage(Collection<String> existingSmelteryAndBatchFluids,
                                                  List<String> existingBatchStageFluids,
                                                  List<String> existingBatchAllowedAlloys,
                                                  String candidateFluid,
                                                  String candidateAllowedAlloy) {
            return canCoBatchMeltStage(TinkersRecipeBridge.getActiveOrFallbackAlloyRules(),
                    existingSmelteryAndBatchFluids, existingBatchStageFluids, existingBatchAllowedAlloys,
                    candidateFluid, candidateAllowedAlloy);
        }

        private static boolean canCoBatchMeltStage(Collection<TinkersRecipeBridge.AlloyReactionRule> rules,
                                                   Collection<String> existingSmelteryAndBatchFluids,
                                                   List<String> existingBatchStageFluids,
                                                   List<String> existingBatchAllowedAlloys,
                                                   String candidateFluid, String candidateAllowedAlloy) {
            if (candidateFluid == null || candidateFluid.trim().isEmpty()) return false;
            if (!TinkersRecipeBridge.wouldFluidsReactInSmeltery(rules,
                    existingSmelteryAndBatchFluids, candidateFluid, null)) {
                return true;
            }
            if (candidateAllowedAlloy == null || candidateAllowedAlloy.trim().isEmpty()) {
                return false;
            }
            if (TinkersRecipeBridge.wouldFluidsReactInSmeltery(rules,
                    existingSmelteryAndBatchFluids, candidateFluid, candidateAllowedAlloy)) {
                return false;
            }
            if (existingBatchStageFluids != null && existingBatchAllowedAlloys != null) {
                int n = Math.min(existingBatchStageFluids.size(), existingBatchAllowedAlloys.size());
                for (int i = 0; i < n; i++) {
                    String batchFluid = existingBatchStageFluids.get(i);
                    if (batchFluid == null) continue;
                    List<String> withoutBatchFluid = new ArrayList<>();
                    if (existingSmelteryAndBatchFluids != null) {
                        for (String f : existingSmelteryAndBatchFluids) {
                            if (f != null && !f.equalsIgnoreCase(batchFluid)) {
                                withoutBatchFluid.add(f);
                            }
                        }
                    }
                    boolean participates = !TinkersRecipeBridge.wouldFluidsReactInSmeltery(rules,
                            withoutBatchFluid, candidateFluid, null);
                    if (participates) {
                        String batchAllowed = existingBatchAllowedAlloys.get(i);
                        if (batchAllowed == null || !batchAllowed.equalsIgnoreCase(candidateAllowedAlloy)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        /** 列出直接和间接依赖该工序的所有下游工序，避免上游熔化等待自己的合金或浇铸工序。 */
        public static Set<Integer> collectTransitiveDownstreamStages(ProductionPlan plan, int rootStageIdx) {
            if (plan == null || plan.stages == null || rootStageIdx < 0 || rootStageIdx >= plan.stages.size()) {
                return Collections.emptySet();
            }
            Set<Integer> downstream = new HashSet<>();
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (i == rootStageIdx || downstream.contains(i)) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    for (int dep : s.dependsOn) {
                        if (dep == rootStageIdx || downstream.contains(dep)) {
                            downstream.add(i);
                            changed = true;
                            break;
                        }
                    }
                }
            }
            return downstream;
        }

        /**
         * 判断当 {@code candidateMeltStageIdx}（产出 {@code candidateFluid}）面对炉内已有流体
         * {@code currentSmelteryFluids} 的意外反应风险时，是否存在**独立（非其自身下游）**的正在运行熔化波次或待浇铸消费工序
         * 即将自然消耗掉该冲突流体。若返回 {@code false}，说明冲突流体属于无人认领的历史残液，必须立即放行主工序触发排液口自动抽空。
         */
        public static boolean hasIndependentBlockingSmelteryWork(ProductionPlan plan,
                                                                 boolean[] completedStages,
                                                                 Collection<String> activeWaveFluidsOnSmeltery,
                                                                 Collection<String> currentSmelteryFluids,
                                                                 BlockPos3 smelteryPos,
                                                                 int candidateMeltStageIdx,
                                                                 String candidateFluid,
                                                                 String allowedAlloy) {
            return hasIndependentBlockingSmelteryWork(plan, completedStages, activeWaveFluidsOnSmeltery,
                    currentSmelteryFluids, smelteryPos, candidateMeltStageIdx, candidateFluid, allowedAlloy,
                    TinkersRecipeBridge.getActiveOrFallbackAlloyRules());
        }

        private static boolean hasIndependentBlockingSmelteryWork(ProductionPlan plan, boolean[] completedStages,
                Collection<String> activeWaveFluidsOnSmeltery, Collection<String> currentSmelteryFluids,
                BlockPos3 smelteryPos, int candidateMeltStageIdx, String candidateFluid, String allowedAlloy,
                Collection<TinkersRecipeBridge.AlloyReactionRule> rules) {
            if (plan == null || smelteryPos == null || candidateFluid == null || candidateFluid.isEmpty()) {
                return false;
            }
            if (activeWaveFluidsOnSmeltery != null && !activeWaveFluidsOnSmeltery.isEmpty()) {
                if (TinkersRecipeBridge.wouldFluidsReactInSmeltery(rules,
                        activeWaveFluidsOnSmeltery, candidateFluid, allowedAlloy)) {
                    return true;
                }
            }
            String conflictFluid = TinkersRecipeBridge.findConflictingResidualFluid(rules,
                    currentSmelteryFluids, candidateFluid, allowedAlloy);
            if (conflictFluid == null || conflictFluid.isEmpty()) {
                return false;
            }
            Set<Integer> downstream = collectTransitiveDownstreamStages(plan, candidateMeltStageIdx);
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == candidateMeltStageIdx || downstream.contains(i)) continue;
                if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                if (s.station == null) continue;
                RecipeStep.Kind k = s.recipe.kind;
                boolean sameSmeltery = (k == RecipeStep.Kind.TIC_SMELTERY_ALLOY
                        && smelteryPos.equals(s.station.pos))
                        || ((k == RecipeStep.Kind.TIC_CASTING_TABLE
                                || k == RecipeStep.Kind.TIC_CASTING_BASIN)
                                && smelteryPos.equals(s.station.getLinkedSmelteryPos()));
                if (!sameSmeltery) continue;
                for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                    ItemKey ik = req.getKey();
                    if (ik != null && ik.isSmelteryFluid() && req.getValue() != null && req.getValue() > 0) {
                        if (conflictFluid.equalsIgnoreCase(ik.getSmelteryFluidName())) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    public static boolean shouldPromoteIncompleteInlineMachineRun(ActiveMachineRun run) {
        return run != null && !run.canReleaseStation();
    }

    /**
     * 当所有主生产工序（包括最终目标物品合成）已 100% 完成，
     * 仅剩前置预防性通用流体单元（UFC）补充工序（{@code stageIdx <= fluidCellBootstrapStageIndex}）发生尾数停滞时，
     * 安全收尾结项而不将已造好的主目标任务误判为整体失败（避免阻断后续投影自动放置）。
     */
    public static final class BootstrapCompletionPolicy {
        private BootstrapCompletionPolicy() {}

        /** 校验失败工序是否仅属于前置预防性 UFC 补充阶段，且其后所有主目标生产阶段均已 100% 完成。 */
        public static boolean canCompleteJobDespiteAuxiliaryBootstrapFailure(int failedStageIdx,
                                                                             int fluidCellBootstrapStageIndex,
                                                                             boolean[] completedStages) {
            if (fluidCellBootstrapStageIndex < 0 || completedStages == null || completedStages.length == 0) {
                return false;
            }
            if (failedStageIdx < 0 || failedStageIdx > fluidCellBootstrapStageIndex) {
                return false;
            }
            if (fluidCellBootstrapStageIndex >= completedStages.length - 1) {
                return false;
            }
            for (int i = fluidCellBootstrapStageIndex + 1; i < completedStages.length; i++) {
                if (!completedStages[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    public static int computeMinFreeSlotsForCollect(int topUpInputSlotsNeeded, int catalystsLoadedCount) {
        int safeTopUp = Math.max(0, topUpInputSlotsNeeded);
        int safeCatalysts = Math.max(0, catalystsLoadedCount);
        return Math.max(4 + safeCatalysts, safeTopUp + safeCatalysts + 2);
    }

    public static int computeNeededCauldronWaterLevels(int batches) {
        return Math.max(1, (Math.max(1, batches) + 63) / 64);
    }

    public static int computeMinFreeSlotsForPendingStage(ProductionPlan.PlannedStage stage, int neededFetchSlots) {
        int safeFetch = Math.max(0, neededFetchSlots);
        int baseMin = Math.max(4, safeFetch + 2);
        if (stage == null || stage.recipe == null || stage.recipe.primaryOutput == null) {
            return baseMin;
        }
        if (stage.recipe.kind == RecipeStep.Kind.WATER_FILL
                && !stage.recipe.primaryOutput.isFluid()
                && !stage.recipe.primaryOutput.isSmelteryFluid()) {
            int outMaxStack = Math.max(1, ProductionPlanner.estimateMaxStackSize(stage.recipe.primaryOutput));
            int outCount = Math.max(1, stage.expectedOutputCount);
            int outputSlots = Math.max(1, (outCount + outMaxStack - 1) / outMaxStack);
            int extraExpansionSlots = (outMaxStack <= 1) ? Math.max(0, outCount - Math.max(1, safeFetch)) : 0;
            int waterFillMin = Math.min(28, Math.max(outputSlots + 1, safeFetch + extraExpansionSlots + 1));
            return Math.max(baseMin, waterFillMin);
        }
        return Math.max(baseMin, bucketSlotGrowth(stage) + FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH);
    }

    /** 计算收料距离时，生产线优先取与产物匹配的输出口，找不到时取第一个输出口。 */
    public static BlockPos3 resolveCollectTargetPos(ActiveMachineRun run) {
        if (run == null) return null;
        if (run.boundLine != null && !run.boundLine.outputPorts.isEmpty()) {
            if (run.stage != null && run.stage.recipe != null && run.stage.recipe.primaryOutput != null) {
                List<ProductionLine.PortBinding> matched =
                        run.boundLine.findOutputPortsFor(run.stage.recipe.primaryOutput);
                if (matched != null && !matched.isEmpty() && matched.get(0).pos != null) {
                    return matched.get(0).pos;
                }
            }
            return run.boundLine.outputPorts.get(0).pos;
        }
        if (run.parallel != null && !run.parallel.outputBuses.isEmpty() && !run.hasRemainingInputsToLoad()) {
            return run.parallel.outputBuses.get(0);
        }
        return run.assignedStation != null ? run.assignedStation.pos : null;
    }

    public static double computeCollectDistanceBlocks(ActiveMachineRun run, BlockPos3 fromPos) {
        BlockPos3 targetPos = resolveCollectTargetPos(run);
        if (targetPos == null) return Double.POSITIVE_INFINITY;
        if (WorldStation.isZeroWalkVirtualStorage(targetPos)) return 0.0D;
        if (fromPos == null || WorldStation.isZeroWalkVirtualStorage(fromPos)) return 0.0D;
        return Math.sqrt(targetPos.distSq(fromPos));
    }

    /**
     * 可无头测试的纯 Java 非机器工作站实时就近选择器
     * （适用于 {@code CRAFTING_STATION}、{@code CAULDRON}、{@code WATER_SOURCE}、{@code TIC_*}）。
     */
    public static final class StationSelectionPolicy {
        public static final double TIC_CRAFTING_STATION_PREF_MARGIN = 8.0D;

        private StationSelectionPolicy() {}

        public static WorldStation selectNearestNonMachineStation(List<WorldStation> candidates,
                                                                  ProductionPlan.PlannedStage stage,
                                                                  BlockPos3 feet,
                                                                  BlockPos3 openCraftingPos,
                                                                  Set<BlockPos3> occupiedPositions) {
            if (stage == null) return null;
            if (stage.recipe.isCraftingRecipe()) {
                // 1. 若屏幕上已经打开了工作站 GUI，立即就地复用（0 走位、0 重新开窗）。
                if (openCraftingPos != null
                        && (occupiedPositions == null || !occupiedPositions.contains(openCraftingPos))) {
                    if (candidates != null) {
                        for (WorldStation cand : candidates) {
                            if (cand != null && cand.type == StationType.CRAFTING_STATION
                                    && openCraftingPos.equals(cand.pos)
                                    && cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                            stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                                return cand;
                            }
                        }
                    }
                    if (stage.station != null && openCraftingPos.equals(stage.station.pos)) {
                        return stage.station;
                    }
                }
                // 2. 纯 2x2 背包手搓配方且当前未打开工作站 -> 保持为 null（0 走位随身合成）
                if (stage.station == null) {
                    return null;
                }
                // 3. 选取距玩家当前脚下最近的可用工作台，仅当匠魂工作站距最近普通工作台 <= 8m 时优先选匠魂工作站。
                WorldStation bestAny = null;
                double bestAnyDist = Double.MAX_VALUE;
                WorldStation bestTic = null;
                double bestTicDist = Double.MAX_VALUE;
                if (candidates != null) {
                    for (WorldStation cand : candidates) {
                        if (cand == null || cand.type != StationType.CRAFTING_STATION) continue;
                        if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                        if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                            continue;
                        }
                        double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                        if (d < bestAnyDist - 1.0E-6D
                                || (Math.abs(d - bestAnyDist) <= 1.0E-6D
                                        && cand.isTinkersCraftingStation()
                                        && (bestAny == null || !bestAny.isTinkersCraftingStation()))) {
                            bestAny = cand;
                            bestAnyDist = d;
                        }
                        if (cand.isTinkersCraftingStation() && d < bestTicDist - 1.0E-6D) {
                            bestTic = cand;
                            bestTicDist = d;
                        }
                    }
                }
                if (bestTic != null && bestAny != null
                        && bestTicDist <= bestAnyDist + TIC_CRAFTING_STATION_PREF_MARGIN + 1.0E-6D) {
                    return bestTic;
                }
                if (bestAny != null) {
                    return bestAny;
                }
                return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
            }

            if (stage.station == null) return null;
            RecipeStep.Kind kind = stage.recipe.kind;
            // 匠魂冶炼炉控制器的流体状态及自动化产线（ProductionLine）均与各自特定控制器/产线强绑定
            if (kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                    || kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY
                    || kind == RecipeStep.Kind.CHISEL
                    || stage.recipe.isProductionLineRecipe()) {
                return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
            }

            boolean isCasting = (kind == RecipeStep.Kind.TIC_CASTING_TABLE
                    || kind == RecipeStep.Kind.TIC_CASTING_BASIN);
            BlockPos3 reqSmeltery = isCasting ? stage.station.getLinkedSmelteryPos() : null;

            WorldStation best = null;
            double bestDist = Double.MAX_VALUE;
            if (candidates != null) {
                for (WorldStation cand : candidates) {
                    if (cand == null) continue;
                    if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                    if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                            stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                        continue;
                    }
                    if (isCasting && !Objects.equals(cand.getLinkedSmelteryPos(), reqSmeltery)) {
                        continue;
                    }
                    double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                    if (d < bestDist - 1.0E-6D) {
                        bestDist = d;
                        best = cand;
                    }
                }
            }
            if (best != null) return best;
            return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
        }

        /**
         * 校验候选并行机器站点 {@code candidate} 在机器类型、电压/炉温/超净间、编程电路、固体输入槽、副产物输出槽位下标
         * （{@code primaryOutputSlotIndex < getItemOutputSlots()}）及多方块输入/输出仓室上是否完全具备运行 {@code stage} 的物理资格（零 Minecraft 类依赖）。
         */
        public static boolean canPeerStationExecuteStage(WorldStation candidate, ProductionPlan.PlannedStage stage) {
            if (candidate == null || stage == null || stage.recipe == null) {
                return false;
            }
            RecipeStep recipe = stage.recipe;
            if (!candidate.supportsMachine(recipe.machineId, recipe.minTier, recipe.requiredHeat, recipe.requiresCleanroom)) {
                return false;
            }
            if (!candidate.supportsCircuit(recipe.requiredCircuit)) {
                return false;
            }
            return StageMetrics.machineSlots(stage).fits(candidate, recipe);
        }
    }

    /**
     * 正在合成空单元时，仍需收取制造单元的原料，否则上下游会互相等待。
     * 固体、前置工序和容器充足的流体可以先收取。所有机器长期空闲时允许解除等待。
     */
    public static final class CollectEligibilityPolicy {
        private CollectEligibilityPolicy() {}

        /** 判断涉液运行态机器当前是否具备前往访问（补料、收取固体或按现有空单元排液）的资格。 */
        public static boolean canVisitForCollect(boolean needsTopUp,
                                                 boolean isBootstrapStage,
                                                 boolean primaryOutputIsFluid,
                                                 int remainingPrimaryFluidMb,
                                                 int totalEmptyUfc,
                                                 int totalEmptyStdCells,
                                                 boolean isOutputThousandMultiple,
                                                 boolean ufcBootstrapPending,
                                                 boolean forceUnblockIdleDeadlock) {
            if (needsTopUp || isBootstrapStage || !primaryOutputIsFluid || forceUnblockIdleDeadlock) {
                return true;
            }
            int effectiveEmpty = Math.max(0, totalEmptyUfc)
                    + (isOutputThousandMultiple ? Math.max(0, totalEmptyStdCells) : 0);
            if (effectiveEmpty <= 0) {
                return false;
            }
            int cellsNeededToFinish = Math.max(1, (Math.max(1, remainingPrimaryFluidMb) + 999) / 1000);
            if (effectiveEmpty >= cellsNeededToFinish) {
                return true;
            }
            return !ufcBootstrapPending;
        }
    }

    /**
     * 满单元可能同时出现在物品库存和流体统计中。
     * 如果后续合成需要一个完整的水单元，就不能再把其中的水分给电解机。
     */
    public static final class FluidContainerReservationPolicy {
        private FluidContainerReservationPolicy() {}

        /** 最终目标只预留未完成工序预计产量以外的差额。 */
        public static int computeEffectiveTargetSolidReservation(int targetCount, int remainingPlannedTargetOutput) {
            return Math.max(0, Math.max(0, targetCount) - Math.max(0, remainingPlannedTargetOutput));
        }

        /**
         * 计算当前库存需要留给未完成工序的实物数量。
         * 计划内即将产出的单元可以抵扣后续需求，避免把箱子里现有的单元也全部锁住。
         */
        public static Map<ItemKey, Integer> computeNetExistingSolidReservations(
                Map<ItemKey, Integer> consumedSolidDemand,
                Map<ItemKey, Integer> futurePlannedSolidOutput,
                Map<ItemKey, Integer> toolSolidHold) {
            Map<ItemKey, Integer> net = new LinkedHashMap<>();
            Map<ItemKey, Integer> remFutureOut = futurePlannedSolidOutput != null
                    ? new LinkedHashMap<>(futurePlannedSolidOutput)
                    : Collections.emptyMap();
            if (consumedSolidDemand != null) {
                for (Map.Entry<ItemKey, Integer> e : consumedSolidDemand.entrySet()) {
                    ItemKey dk = e.getKey();
                    int demand = e.getValue() != null ? e.getValue() : 0;
                    if (dk == null || demand <= 0 || dk.isFluid() || dk.isSmelteryFluid()) {
                        continue;
                    }
                    int coveredByFuture = remFutureOut.isEmpty()
                            ? 0
                            : consumeMatchingReservation(remFutureOut, dk, demand);
                    int netNeed = Math.max(0, demand - coveredByFuture);
                    if (netNeed > 0) {
                        net.merge(dk, netNeed, Integer::sum);
                    }
                }
            }
            if (toolSolidHold != null) {
                for (Map.Entry<ItemKey, Integer> e : toolSolidHold.entrySet()) {
                    ItemKey tk = e.getKey();
                    int hold = e.getValue() != null ? e.getValue() : 0;
                    if (tk != null && hold > 0 && !tk.isFluid() && !tk.isSmelteryFluid()) {
                        net.merge(tk, hold, Math::max);
                    }
                }
            }
            return net;
        }

        /** 统计实体预留表 {@code reservedSolidItems} 中与候选容器键 {@code candidateSolidKey} 匹配的预留总件数。 */
        public static int countMatchingSolidReservation(Map<ItemKey, Integer> reservedSolidItems,
                                                        ItemKey candidateSolidKey) {
            if (reservedSolidItems == null || reservedSolidItems.isEmpty()
                    || candidateSolidKey == null || candidateSolidKey.isFluid() || candidateSolidKey.isSmelteryFluid()) {
                return 0;
            }
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : reservedSolidItems.entrySet()) {
                ItemKey rk = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (rk == null || cnt <= 0 || rk.isFluid() || rk.isSmelteryFluid()) continue;
                if (candidateSolidKey.matches(rk) || rk.matches(candidateSolidKey)) {
                    sum += cnt;
                }
            }
            return sum;
        }

        /**
         * 从剩余待抵扣的实体预留账本 {@code remainingReservations} 中核销最多 {@code stackCount} 件匹配容器，
         * 返回本次实际被实体预留锁定（禁止折算或倾倒为通用流体）的件数。
         */
        public static int consumeMatchingReservation(Map<ItemKey, Integer> remainingReservations,
                                                     ItemKey candidateSolidKey,
                                                     int stackCount) {
            if (remainingReservations == null || remainingReservations.isEmpty()
                    || candidateSolidKey == null || candidateSolidKey.isFluid() || candidateSolidKey.isSmelteryFluid()
                    || stackCount <= 0) {
                return 0;
            }
            int remToMatch = stackCount;
            int consumed = 0;
            for (Map.Entry<ItemKey, Integer> e : remainingReservations.entrySet()) {
                if (remToMatch <= 0) break;
                ItemKey rk = e.getKey();
                int availRes = e.getValue() != null ? e.getValue() : 0;
                if (rk == null || availRes <= 0 || rk.isFluid() || rk.isSmelteryFluid()) continue;
                if (candidateSolidKey.matches(rk) || rk.matches(candidateSolidKey)) {
                    int take = Math.min(availRes, remToMatch);
                    e.setValue(availRes - take);
                    remToMatch -= take;
                    consumed += take;
                }
            }
            return consumed;
        }

        /**
         * 计算单个槽位（堆叠数 {@code slotStackSize}）在扣除全局实体预留定额 {@code reservedSolidCount} 后，
         * 最多允许作为通用流体容器倾倒或提取的自由件数。
         */
        public static int computeMaxPourableFromSlot(int slotStackSize,
                                                     int totalMatchingInInventory,
                                                     int reservedSolidCount) {
            if (slotStackSize <= 0 || totalMatchingInInventory <= 0) return 0;
            int unreservedGlobal = Math.max(0, totalMatchingInInventory - Math.max(0, reservedSolidCount));
            return Math.max(0, Math.min(slotStackSize, unreservedGlobal));
        }

        /**
         * 根据槽位实际堆叠数与允许倾倒上限 {@code maxPourableInSlot} 计算安全点击方案 {@code [batchAllFlag, burstClicks]}：
         * 一旦该叠物品中混有受实体预留保护的份额（{@code maxPourableInSlot < slotStackSize}），强制禁用整叠 {@code batchAll}，
         * 并将连续点击次数严格封顶在自由余量以内，确保受保护的实体水单元/化学单元分毫不损。
         */
        public static int[] computePourClickPlan(int slotStackSize,
                                                 int maxPourableInSlot,
                                                 int perContainerMb,
                                                 int needMb) {
            int safeAllowed = Math.max(0, Math.min(Math.max(0, slotStackSize), Math.max(0, maxPourableInSlot)));
            if (safeAllowed <= 0 || needMb <= 0) {
                return new int[]{0, 0};
            }
            int unitMb = Math.max(1, perContainerMb);
            boolean canBatchAll = (safeAllowed == slotStackSize)
                    && (slotStackSize == 1 || (long) needMb >= (long) unitMb * (long) slotStackSize);
            int burstClicks = canBatchAll
                    ? 1
                    : Math.min(16, Math.min(safeAllowed, 1 + (needMb - 1) / unitMb));
            return new int[]{canBatchAll ? 1 : 0, burstClicks};
        }

        /**
         * 无头环境下根据常见流体容器 {@link ItemKey} 推断其内部流体名称（兼容 {@code #fluid=} 后缀、IC2 水/岩浆单元与原版/陶制水桶）。
         */
        public static String resolveHeadlessContainedFluidName(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return null;
            String fromTag = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
            if (fromTag != null && !fromTag.isEmpty()) return fromTag;
            String reg = key.registryId;
            if (reg == null) return null;
            if ("IC2:itemCellEmpty".equals(reg)) {
                if (key.meta == 1) return "water";
                if (key.meta == 2) return "lava";
            } else if ("minecraft:water_bucket".equals(reg) || "IguanaTweaksTConstruct:clayBucketWater".equals(reg)) {
                return "water";
            } else if ("minecraft:lava_bucket".equals(reg) || "IguanaTweaksTConstruct:clayBucketLava".equals(reg)) {
                return "lava";
            }
            return HotItemSafetyHelper.extractContainedFluidName(key);
        }

        /**
         * 双端兼容地解析离散流体容器或带 {@code #fluid=} 后缀容器的内部流体名称与单件容量（毫桶）。
         */
        public static ItemKeyAdapter.ContainedFluidInfo resolveContainedFluidInfoHeadlessSafe(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return null;
            ItemKeyAdapter.ContainedFluidInfo discrete = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(key);
            if (discrete != null && discrete.fluidName != null && !discrete.fluidName.isEmpty() && discrete.amountMb > 0) {
                return discrete;
            }
            String fn = resolveHeadlessContainedFluidName(key);
            if (fn != null && !fn.isEmpty()) {
                return new ItemKeyAdapter.ContainedFluidInfo(fn, 1000);
            }
            return null;
        }

        /**
         * 纯无头库存修正：保留所有实体物品数量不变，仅从虚拟 {@code fluid:<name>} 条目中扣除已被 {@code reservedSolidItems}
         * 锁定的实体满容器对应的真实流体毫桶数。
         */
        public static Map<ItemKey, Integer> adjustStockFluidForReservedContainers(
                Map<ItemKey, Integer> rawStock,
                Map<ItemKey, Integer> reservedSolidItems) {
            Map<ItemKey, Integer> out = new LinkedHashMap<>();
            if (rawStock == null || rawStock.isEmpty()) return out;
            out.putAll(rawStock);
            if (reservedSolidItems == null || reservedSolidItems.isEmpty()) return out;

            Map<ItemKey, Integer> remReserve = new LinkedHashMap<>(reservedSolidItems);
            for (Map.Entry<ItemKey, Integer> e : rawStock.entrySet()) {
                ItemKey k = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (k == null || cnt <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
                int locked = consumeMatchingReservation(remReserve, k, cnt);
                if (locked <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = resolveContainedFluidInfoHeadlessSafe(k);
                if (info == null || info.fluidName == null || info.fluidName.isEmpty()) continue;
                deductVirtualFluidMb(out, info.fluidName, (long) locked * (long) info.amountMb);
            }
            return out;
        }

        /**
         * 跨多箱/背包实体预留守恒分摊——扣除已在其他安全位置 {@code elsewhereSolidStock}
         * 存有并足以兜底的匹配实体物品数量后，计算当前目标位置（特定单个箱子或玩家随身背包）自身必须保留的最低净实体锁定额：
         * {@code localReserved = max(0, globalReserved - elsewhereMatchingStock)}。
         */
        public static Map<ItemKey, Integer> computeLocalSolidReservationsAfterElsewhereStock(
                Map<ItemKey, Integer> globalSolidReservations,
                Map<ItemKey, Integer> elsewhereSolidStock) {
            Map<ItemKey, Integer> rem = new LinkedHashMap<>();
            if (globalSolidReservations == null || globalSolidReservations.isEmpty()) {
                return rem;
            }
            for (Map.Entry<ItemKey, Integer> e : globalSolidReservations.entrySet()) {
                ItemKey k = e.getKey();
                int v = e.getValue() != null ? e.getValue() : 0;
                if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                    rem.put(k, v);
                }
            }
            if (rem.isEmpty() || elsewhereSolidStock == null || elsewhereSolidStock.isEmpty()) {
                return rem;
            }
            for (Map.Entry<ItemKey, Integer> e : elsewhereSolidStock.entrySet()) {
                ItemKey ek = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (ek == null || cnt <= 0 || ek.isFluid() || ek.isSmelteryFluid()) continue;
                consumeMatchingReservation(rem, ek, cnt);
            }
            rem.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
            return rem;
        }

        /** 汇总除 {@code excludedStoragePos} 以外的所有其他可读存储容器中的实体固体物品总量（{@code excludedStoragePos == null} 时汇总全部存储箱）。 */
        public static Map<ItemKey, Integer> collectAllOtherStoragesSolidStock(
                Map<BlockPos3, Map<ItemKey, Integer>> allStorageSnapshots,
                BlockPos3 excludedStoragePos) {
            Map<ItemKey, Integer> out = new LinkedHashMap<>();
            if (allStorageSnapshots == null || allStorageSnapshots.isEmpty()) {
                return out;
            }
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : allStorageSnapshots.entrySet()) {
                BlockPos3 pos = se.getKey();
                if (pos == null || (excludedStoragePos != null && pos.equals(excludedStoragePos))) {
                    continue;
                }
                Map<ItemKey, Integer> map = se.getValue();
                if (map == null || map.isEmpty()) continue;
                for (Map.Entry<ItemKey, Integer> ie : map.entrySet()) {
                    ItemKey k = ie.getKey();
                    int cnt = ie.getValue() != null ? ie.getValue() : 0;
                    if (k != null && cnt > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        out.merge(k, cnt, Integer::sum);
                    }
                }
            }
            return out;
        }

        /**
         * 计算从指定单个箱子 {@code targetChestPos} 提取通用流体时，该箱内部真正必须原地保留的实体固体定额（已扣除其他箱子的匹配实体存量）。
         */
        public static Map<ItemKey, Integer> computeLocalChestSolidReservations(
                Map<BlockPos3, Map<ItemKey, Integer>> allStorageSnapshots,
                BlockPos3 targetChestPos,
                Map<ItemKey, Integer> globalSolidReservations) {
            if (globalSolidReservations == null || globalSolidReservations.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<ItemKey, Integer> otherStoragesSolid = collectAllOtherStoragesSolidStock(
                    allStorageSnapshots, targetChestPos);
            return computeLocalSolidReservationsAfterElsewhereStock(globalSolidReservations, otherStoragesSolid);
        }

        /**
         * 为每个可读存储容器构建扣除本箱净实体预留流体并剔除已开箱确认零余量键（{@code exhaustedStoragesForKey}）后的真实可提取库存视图。
         */
        public static Map<BlockPos3, Map<ItemKey, Integer>> buildUnreservedPerStorageSnapshots(
                Map<BlockPos3, Map<ItemKey, Integer>> rawStorageSnapshots,
                Map<ItemKey, Integer> globalSolidReservations,
                Map<ItemKey, Set<BlockPos3>> exhaustedStoragesForKey) {
            Map<BlockPos3, Map<ItemKey, Integer>> result = new LinkedHashMap<>();
            if (rawStorageSnapshots == null || rawStorageSnapshots.isEmpty()) {
                return result;
            }
            boolean hasRes = globalSolidReservations != null && !globalSolidReservations.isEmpty();
            boolean hasExh = exhaustedStoragesForKey != null && !exhaustedStoragesForKey.isEmpty();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : rawStorageSnapshots.entrySet()) {
                BlockPos3 pos = se.getKey();
                Map<ItemKey, Integer> raw = se.getValue();
                if (pos == null || raw == null || raw.isEmpty()) continue;
                Map<ItemKey, Integer> adj;
                if (hasRes) {
                    Map<ItemKey, Integer> localRes = computeLocalChestSolidReservations(
                            rawStorageSnapshots, pos, globalSolidReservations);
                    adj = adjustStockFluidForReservedContainers(raw, localRes);
                } else {
                    adj = new LinkedHashMap<>(raw);
                }
                if (hasExh && !adj.isEmpty()) {
                    for (Map.Entry<ItemKey, Set<BlockPos3>> exEntry : exhaustedStoragesForKey.entrySet()) {
                        ItemKey exKey = exEntry.getKey();
                        Set<BlockPos3> exSet = exEntry.getValue();
                        if (exKey == null || exSet == null || !exSet.contains(pos)) continue;
                        adj.entrySet().removeIf(ie -> ie.getKey() != null
                                && (ie.getKey().matches(exKey) || exKey.matches(ie.getKey())));
                    }
                }
                if (!adj.isEmpty()) {
                    result.put(pos, adj);
                }
            }
            return result;
        }

        /**
         * 在已扣除实体预留流体与零进展耗尽标记的每箱库存视图 {@code unreservedStorageSnapshots} 上挑选最佳批量取物箱子。
         */
        public static BlockPos3 selectBestUnreservedStorageForBatch(
                Map<BlockPos3, Map<ItemKey, Integer>> unreservedStorageSnapshots,
                Map<ItemKey, Integer> mandatoryDeficits,
                Set<ItemKey> upcomingKeys,
                BlockPos3 origin,
                Set<BlockPos3> excludedChests) {
            if (unreservedStorageSnapshots == null || unreservedStorageSnapshots.isEmpty()
                    || mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
                return null;
            }
            List<StationRegistry.StorageSelector.FetchCandidate> scored = new ArrayList<>();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : unreservedStorageSnapshots.entrySet()) {
                BlockPos3 cPos = se.getKey();
                Map<ItemKey, Integer> cStock = se.getValue();
                if (cPos == null || cStock == null || cStock.isEmpty()) continue;
                if (excludedChests != null && excludedChests.contains(cPos)) continue;
                int matches = 0;
                boolean satisfiesAllMatched = true;
                int totalQty = 0;
                for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                    ItemKey rk = req.getKey();
                    int need = req.getValue() != null ? req.getValue() : 0;
                    if (rk == null || need <= 0) continue;
                    int avail = StorageCapacity.countMatching(cStock, rk);
                    if (avail > 0) {
                        matches++;
                        totalQty += Math.min(avail, Math.max(1, need));
                        if (avail < need) {
                            satisfiesAllMatched = false;
                        }
                    }
                }
                if (matches <= 0) continue;
                int upMatches = 0;
                if (upcomingKeys != null && !upcomingKeys.isEmpty()) {
                    for (ItemKey uk : upcomingKeys) {
                        if (uk != null && StorageCapacity.countMatching(cStock, uk) > 0) {
                            upMatches++;
                        }
                    }
                }
                scored.add(new StationRegistry.StorageSelector.FetchCandidate(
                        cPos, matches, upMatches, satisfiesAllMatched, totalQty));
            }
            return StationRegistry.StorageSelector.selectBestFetch(scored, origin);
        }

        /** 从库存映射表的虚拟流体键 {@code fluid:<fluidName>} 中安全扣减 {@code deductMb} 毫桶。 */
        public static void deductVirtualFluidMb(Map<ItemKey, Integer> stockMap, String fluidName, long deductMb) {
            if (stockMap == null || fluidName == null || fluidName.isEmpty() || deductMb <= 0L) return;
            long rem = deductMb;
            Iterator<Map.Entry<ItemKey, Integer>> it = stockMap.entrySet().iterator();
            while (it.hasNext() && rem > 0L) {
                Map.Entry<ItemKey, Integer> entry = it.next();
                ItemKey k = entry.getKey();
                int cur = entry.getValue() != null ? entry.getValue() : 0;
                if (k != null && k.isFluid() && cur > 0 && fluidName.equalsIgnoreCase(k.getFluidName())) {
                    int sub = (int) Math.min(cur, rem);
                    int next = cur - sub;
                    rem -= sub;
                    if (next <= 0) {
                        it.remove();
                    } else {
                        entry.setValue(next);
                    }
                }
            }
        }
    }

    /**
     * 为待排液的工序保留空容器，避免取出后立即被存回箱子。
     * 满桶不可堆叠，只有目标流体可装桶时才允许用少量桶替代流体单元。
     */
    public static final class EmptyDrainContainerPolicy {
        /** 缺少流体单元而回退使用满桶不可堆叠的铁桶/粘土桶排液时的单次安全数量上限。 */
        public static final int MAX_SAFE_BUCKET_DRAIN_FALLBACK = 2;

        private EmptyDrainContainerPolicy() {}

        /** 计算在保证背包留有周转余量且目标流体确实支持桶装的前提下，单趟允许兜底提取的空铁桶/粘土桶上限。 */
        public static int computeSafeBucketDrainCap(int remainingCellNeed,
                                                    int freeMainInvSlots,
                                                    boolean bucketCanAcceptStageFluid) {
            if (!bucketCanAcceptStageFluid || remainingCellNeed <= 0) {
                return 0;
            }
            int safeByFreeSlots = Math.max(0, freeMainInvSlots - 3);
            return Math.min(MAX_SAFE_BUCKET_DRAIN_FALLBACK, Math.min(remainingCellNeed, safeByFreeSlots));
        }

        /** 生成与当前及并行涉液工序提取策略严格对称的空排液容器保护键集合，防止刚取出的空单元/空桶被下一 tick 误当杂物卸回箱子。 */
        public static Set<ItemKey> computeProtectedDrainContainerKeys(boolean hasFluidWork,
                                                                      ItemKey ufcKey,
                                                                      boolean allowStandardCells,
                                                                      boolean allowBuckets) {
            if (!hasFluidWork) {
                return Collections.emptySet();
            }
            Set<ItemKey> keep = new LinkedHashSet<>(4);
            keep.add(ufcKey != null ? ufcKey : ItemKey.of("IC2:itemFluidCell", 0, "Universal Fluid Cell"));
            if (allowStandardCells) {
                keep.add(ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell"));
            }
            if (allowBuckets) {
                keep.add(ItemKey.of("minecraft:bucket", 0, "Bucket"));
                keep.add(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket"));
            }
            return keep;
        }
    }
}
