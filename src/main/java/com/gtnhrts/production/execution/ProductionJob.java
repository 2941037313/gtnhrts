package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.actions.CauldronWashAction;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.production.execution.actions.ChiselCraftAction;
import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.FluidDisposeAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StandingSupplyCheck;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MultiblockProcessAction;
import com.gtnhrts.production.execution.actions.NasaWorkbenchAction;
import com.gtnhrts.production.execution.actions.ProductionLineAction;
import com.gtnhrts.production.execution.actions.ReturnForSuppliesAction;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.PutItemAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.actions.TinkersCraftAction;
import com.gtnhrts.production.execution.actions.TinkersSmelteryAction;
import com.gtnhrts.production.execution.actions.SmelteryIngotReceipts;
import com.gtnhrts.production.execution.actions.WaterFillAction;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.SolidifierCycle;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.IJobScheduler;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.SupplyBatchPlanner;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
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

    private ProductionPlan plan;
    private final SolidifierSurplus solidifierSurplus = new SolidifierSurplus();
    private final ManualBusPickup manualPickup = new ManualBusPickup();
    private int lastSurplusCheck;
    private final boolean[] completedStages;
    private final JobTiming timing;
    private int completedCount;
    private int partialCraftIndex = -1;
    private int partialCraftItems;
    private boolean needsToolReplan;
    private JobReservations reservations;
    private final TransferLoopGuard transfers = new TransferLoopGuard();
    private Map<ItemKey, Integer> beforeTransfer;

    private static Map<ItemKey, Integer> bagContents(Minecraft mc) {
        var result = new LinkedHashMap<ItemKey, Integer>();
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack == null || stack.stackSize <= 0) continue;
            var key = ItemKeyAdapter.fromStack(stack);
            if (key != null) result.merge(key, stack.stackSize, StageSupplies::add);
        }
        return result;
    }

    private static long pendingLoad(ActiveMachineRun run) {
        long count = run.catalystsToLoad.size();
        for (int n : run.remainingItemsToLoad.values()) count += n;
        for (int n : run.remainingFluidsToLoad.values()) count += n;
        return count;
    }
    private final MachineDispatch dispatch;
    private Map<ItemKey,Integer> queuePriority = Map.of(), queueDemand = Map.of();
    private boolean queueHasOtherWork;
    private int otherMachineCount;
    private boolean yieldedDispatch;
    private Set<ItemKey> incoming = Set.of();
    private StageSupplies supplies;
    /** 同一订单跨重试累计已执行的配方。同一产物用过两条路线时，以空串标记歧义。 */
    private final Map<String, String> confirmedRecipes = new LinkedHashMap<>();
    private final Map<Integer, ActiveMachineRun> runningStages = new LinkedHashMap<>();
    /** 当前正在匠魂冶炼炉槽内并行熔化中的异步多物品熔炼任务列表。 */
    private final Map<Integer, ActiveSmelteryMelt> activeSmelteryMelts = new LinkedHashMap<>();
    private final SmelteryIngotReceipts meltIngots;
    /** 小型匠魂冶炼炉（如 1x1x1 容量 1440 mB）流式分批浇铸已提前完成的批次数（stageIndex -> batchesDone）。 */
    private final Map<Integer, Integer> streamingCastBatchesDone = new LinkedHashMap<>();
    private final Set<BlockPos3> fullDepositChests = new HashSet<>();
    private final Map<String, Long> storedOutputs = new LinkedHashMap<>();
    private final OrderStorageReturns orderReturns;
    private final OrderInputReturns inputReturns = new OrderInputReturns();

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
    private final Map<String, ProductionLine> wasteSources = new HashMap<>();
    private final Set<String> initialCellFluids = new HashSet<>();
    private Map<String, FilledCells> cellsBeforeOutput;
    private StorageFetchAction recoveryFetch;
    private String recoveryFluid;
    private WorldStation recoveryDestination;
    private final Set<String> failedCellReturns = new HashSet<>();
    private final HotItemOffload hotOffload = new HotItemOffload();
    private long lastDepositZeroTick = -1000L;
    private BlockPos3 lastZeroDepositChest;
    private int consecutiveZeroDepositsOnSameChest;
    private boolean loggedStuckDepositForCurrentStep;

    private IExecutionStep activeStep;
    private CursorReturn cursorReturn;
    private long lastCursorReturn;
    private int cursorInterruptions;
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
    private final IdleDispatchGate idleGate = new IdleDispatchGate();
    private QueueSchedule.Context lastQueueContext;
    private ProductionRecorder recorder;

    ProductionRecorder.Archive productionArchive() {
        return recorder == null ? null : recorder.archive();
    }

    void recordProduction(Minecraft mc, String entry, int requested, List<WorldStation> stations,
                          boolean recovery, boolean projection) {
        recorder = ProductionRecorder.open(entry);
        if (recorder != null) recorder.guard(() -> recorder.begin(mc, plan, stations, requested, recovery, projection));
    }
    private int idleZeroRunningTicks;
    private int waitingForPeerTicks;
    private BlockPos3 supplyOrigin;
    private int lastSupplyReturnProgress = -1;
    private int idleFinishedRunningTicks;
    private boolean pauseNewDispatches;
    private boolean drainingForResize;
    /** 用户已通过 F6 / KEY_STOP_ALL 显式暂停（保持运行中熔炉不中断，再次按 F6 即可恢复）。 */
    private boolean userPaused;
    private boolean pauseAfterMold;
    /** 纯等待熔炉/机器烧制期间自动挂起后台监控，将完整操作权交还给玩家直至加工就绪。 */
    private boolean furnaceSuspended;
    private boolean furnaceReadyNotified;
    private int furnaceWaitIdleTicks;
    /** 从暂停或熔炉挂起恢复后的宽限倒计时 tick（宽限期内禁止再次自动挂起，确保立刻完成开箱验货与收取）。 */
    private int postResumeGraceTicks;
    /** 处于熔炉自动挂起态且预估剩余烧制时间已归零后的累计超时 tick（达阈值后强制自动唤醒开窗核验）。 */
    private int furnaceOvertimeSuspendedTicks;
    private int consecutiveZeroFetchTicks;
    private final Map<Integer, Map<BlockPos3, String>> fetchSkips = new LinkedHashMap<>();

    private void rememberSkip(StorageFetchAction fetch) {
        if (fetch.getTotalFetchedCount() != 0 || fetch.getRequestingStage() < 0) return;
        var reasons = fetchSkips.computeIfAbsent(fetch.getRequestingStage(), ignored -> new LinkedHashMap<>());
        reasons.put(fetch.getChestPos(), fetch.skipReason());
        if (reasons.size() > 4) reasons.remove(reasons.keySet().iterator().next());
    }

    private String fetchSkipDetail(int stage) {
        return String.join(" · ", fetchSkips.getOrDefault(stage, Map.of()).values());
    }

    TaskReport busSupplyReport(ActiveMachineRun run) {
        String skipped = fetchSkipDetail(run.stage.stageIndex);
        String reason = RtsI18n.zhEn("输入总线等待补料", "Input bus needs supplies");
        return new TaskReport(TaskReport.State.HELD, JobReports.target(plan),
                TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation),
                TaskReport.join(reason, skipped),
                skipped.isEmpty() ? RtsI18n.zhEn("请补充可读库存后继续", "Restock an accessible storage and resume")
                        : RtsI18n.zhEn("解决取料问题或补充其他可读库存后继续",
                        "Resolve the withdrawal issue or restock another accessible storage and resume"),
                run.remainingItemsToLoad.toString());
    }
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
    private record CoverVisit(IExecutionStep action, int stage, boolean load, boolean collect, BlockPos3 target) {}
    private CoverVisit coverVisit;
    private boolean noSuspendedAction() {
        return stepToResume == null && startingFurnace == null && coverVisit == null;
    }

    private MachineProcessAction startingFurnace;
    private StorageFetchAction startingFuelFetch;
    private boolean reviewBeforeRetry;
    private int stickyFetchStageIdx = -1;
    private final Set<BlockPos3> currentSweepVisitedChests = new HashSet<>();
    /** 记录在背包空间充足条件下已开箱核实「无可提取余量」的 (请求物料键 -> 存储坐标集合)，杜绝同一箱子零进展无限死循环。 */
    private final Map<ItemKey, Set<BlockPos3>> exhaustedStoragesForKey = new LinkedHashMap<>();
    private int currentSweepStops;
    private BlockPos3 openCraftingStationPos;
    private CraftStationAction retainedGrid;
    /** 按游戏刻缓存各机器已分配的输入流体，防止多个工序同时抵扣同一桶液体。 */
    private long cachedStandingCreditsTick = -1L;
    private Map<Integer, Map<String, Integer>> cachedStandingFluidCredits = Collections.emptyMap();
    private State state = State.RUNNING;
    private String failureReason = "";
    private ItemKey chancedShortfallOutput;

    private TaskReport stopReport;
    private TaskReport powerWait;
    private ActiveMachineRun waitingForProtection;
    private record SupplyWait(long until, String message, WorldStation station) {}
    private final Map<Integer, SupplyWait> supplyWaits = new LinkedHashMap<>();
    private WorldStation checkedSupply;
    private int checkedStage = -1;
    private long checkedAt;

    private TaskReport retryReport;
    private long retryUntil, stepStartedAt;

    /** Show the requesting stage while fetching, and the actual assigned machine while processing. */
    public String currentStageDescription() {
        int index = activeStepStageIdx;
        if (activeStep instanceof StorageFetchAction fetch && fetch.getRequestingStage() >= 0)
            index = fetch.getRequestingStage();
        if (activeStep instanceof MachineProcessAction machine && machine.restoring())
            return machine.getStatusText();
        var run = runningStages.get(index);
        if (index < 0 && !runningStages.isEmpty()) {
            run = runningStages.values().iterator().next();
            index = run.stage.stageIndex;
        }
        WorldStation station = activeStep instanceof MachineProcessAction machine ? machine.getStation()
                : activeStep instanceof MultiblockProcessAction multi ? multi.getStation()
                : run == null ? null : run.assignedStation;
        if (index >= 0) return JobReports.stage(plan, index, station);
        for (int i = 0; i < completedStages.length; i++) {
            if (!completedStages[i] && areDependenciesComplete(plan.stages.get(i)))
                return RtsI18n.zhEn("待执行 ", "Next ") + JobReports.stage(plan, i, null);
        }
        return "";
    }

    private String currentOperation() {
        return JobReports.action(plan, activeStepStageIdx, activeStep, highlightedTarget, activeStepIsLoad, activeStepIsCollect);
    }

    private TaskReport stepProblem(String reason) {
        String status = activeStep == null ? "" : com.gtnhrts.FailureLog.describe(activeStep::getStatusText);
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
        if (!supplyWaits.isEmpty()) {
            var wait = supplyWaits.entrySet().iterator().next();
            return new TaskReport(TaskReport.State.WAITING, target, TaskReport.stage(plan.stages.get(wait.getKey()),
                    plan.stages.size(), wait.getValue().station()), wait.getValue().message(),
                    RtsI18n.zhEn("补足后自动重查，或调整产线", "Refill or edit the line"),
                    RtsI18n.zhEn("未投料", "Nothing loaded"));
        }
        if (waitingForProtection != null) {
            var run = waitingForProtection;
            return new TaskReport(TaskReport.State.WAITING, target,
                    TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation),
                    RtsI18n.zhEn("产物暂留机器，等待安全收取", "Output left in machine until safe to collect"),
                    HotItemSafetyHelper.isFluidOrCell(run.stage.recipe.primaryOutput)
                            ? RtsI18n.zhEn("换用安全容器或穿好对应防护后自动收取",
                                    "Bring a safe container or wear suitable protection to resume")
                            : RtsI18n.zhEn("备好防护或可用的存放处后自动收取", "Provide protection or storage to resume"),
                    run.shortLabel());
        }
        if (powerWait != null) return powerWait;
        if (first != null) return first;
        return new TaskReport(TaskReport.State.WORKING, target, "", getCurrentStepText(), "", "");
    }

    private String failedStepContext;
    private int failedAttempts;
    private String planSource = "";

    void setPlanSource(String source) {
        planSource = source;
        com.gtnhrts.FailureLog.event("开始合成 " + plan.target + " ×" + plan.targetCount + " " + source);
    }
    private String failedStepDetail;

    String diagnosticDetail() {
        StringBuilder text = new StringBuilder(planSource).append("\n调度 等待空闲机器=").append(waitingForPeerTicks)
                .append("t 空闲=").append(idleZeroRunningTicks).append("t 等待收货=").append(idleFinishedRunningTicks)
                .append("t 连续取料无进展=").append(consecutiveZeroFetchTicks).append(" 已访问=").append(currentSweepVisitedChests)
                .append(" 无可取材料=").append(exhaustedStoragesForKey).append(" 无法存入=").append(fullDepositChests).append('\n');
        if (dispatch.waitingForPeer) text.append(com.gtnhrts.FailureLog.describe(dispatch::waitDetails)).append('\n');
        if (failedStepDetail != null) text.append(failedStepDetail).append('\n');
        else if (activeStep != null) text.append(com.gtnhrts.FailureLog.describe(activeStep::diagnosticDetail)).append('\n');
        if (activeStep instanceof StorageDepositAction
                || (failedStepDetail != null && failedStepDetail.startsWith("存仓"))) {
            text.append(com.gtnhrts.FailureLog.describe(ProductionJob::summarizePlayerInventoryForLog)).append('\n');
        }
        for (var run : runningStages.values()) {
            text.append("在途 ").append(run.shortLabel()).append(" 待投物品=").append(PlanDiagnostics.quantities(run.remainingItemsToLoad))
                    .append(" 待投流体=").append(PlanDiagnostics.quantities(run.remainingFluidsToLoad))
                    .append(" 已注入(L)=").append(run.pouredByRunInputFluidMb)
                    .append(" 初始流体=").append(run.initialStandingInputFluidMb)
                    .append(" 初始输入仓=").append(run.initialHatchFluids).append(" 已注入输入仓=").append(run.pouredHatchFluids)
                    .append(" 初始输出=").append(run.baselineOutputSnapshot)
                    .append(run.usesExternalOutput() ? " 已投完整批次=" + run.batchesAvailableForHarvest() : "")
                    .append(" 等待空单元=").append(run.waitingForCellsVisits)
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
    private ProductionPlan.PlannedStage unavailableMachine;

    /** 规划后机器列表或材料数量可能已变。只在没有在途投料时核对原机，按当前余量重排一次。 */
    boolean refreshBlockedMachine(Minecraft mc, int retries) {
        var stage = unavailableMachine;
        if (stage == null || retries != 0 || !runningStages.isEmpty() || !activeSmelteryMelts.isEmpty()
                || activeStep != null || mc.theWorld == null || mc.thePlayer == null) return false;
        var station = stage.station;
        var pos = station.pos;
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (dispatch.routeFailed(stage, pos) || !MachineDispatch.isStationRuntimePermitted(station, feet))
            return false;
        if (mc.theWorld.blockExists(pos.x, pos.y, pos.z)) {
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (tile != null && !tile.isInvalid() && !GtMachineInspector.isPendingMachine(tile))
                StationRegistry.get().reinspectMachine(mc.theWorld, pos, feet);
        }
        com.gtnhrts.FailureLog.event("重新核对空闲机器和余量 " + station.displayName + " @" + pos);
        return true;
    }

    private IJobScheduler scheduler = createConfiguredScheduler();

    /** 根据当前 {@link com.gtnhrts.RtsConfig#schedulingStrategy} 设置实例化订单调度器。 */
    public static IJobScheduler createConfiguredScheduler() {
        String mode = RtsConfig.normalizeSchedulingStrategy(RtsConfig.schedulingStrategy);
        if (RtsConfig.SCHEDULER_CONSTRAINT.equals(mode)) {
            return new com.gtnhrts.production.scheduling.constraint.ConstraintSpacePlanner();
        }
        if (RtsConfig.SCHEDULER_ORTOOLS.equals(mode)) {
            return new OrToolsJobScheduler();
        }
        return new HeuristicJobScheduler();
    }

    public ProductionJob withScheduler(IJobScheduler customScheduler) {
        if (customScheduler != null) {
            this.scheduler = customScheduler;
        }
        return this;
    }

    public IJobScheduler getScheduler() {
        return scheduler;
    }

    public ProductionJob(ProductionPlan plan) {
        this(plan, Collections.emptyMap());
    }

    ProductionJob(ProductionPlan plan, Map<String, String> previouslyConfirmed) {
        this(plan, previouslyConfirmed, new OrderStorageReturns());
    }

    ProductionJob(ProductionPlan plan, Map<String, String> previouslyConfirmed, OrderStorageReturns returns) {
        orderReturns = returns;
        meltIngots = new SmelteryIngotReceipts(plan.stages);
        this.confirmedRecipes.putAll(previouslyConfirmed);
        this.completedStages = new boolean[plan.stages.size()];
        this.timing = new JobTiming(plan.stages.size());
        useExecutionPlan(plan);
        this.dispatch = new MachineDispatch(plan, completedStages, runningStages);
        if (!plan.success) {
            this.state = State.FAILED;
            this.failureReason = plan.availabilitySummary();
        } else if (plan.stages.isEmpty() && !orderReturns.hasReceipts()) {
            this.state = State.COMPLETED;
        }
    }

    /** 工序数量变化时，取料和预留也要使用新的用量。机器占用、冷却和站点依赖保持不变。 */
    private void useExecutionPlan(ProductionPlan current) {
        this.plan = current;
        if (recorder != null) recorder.guard(() -> recorder.revised(current));
        if (dispatch != null) dispatch.usePlan(current);
        this.reservations = new JobReservations(current, completedStages, runningStages);
        this.reservations.inputs = orderReturns.inputs;
        this.reservations.queueStock(queuePriority,queueDemand);
        this.supplies = new StageSupplies(reservations);
        cachedStandingCreditsTick = -1;
    }

    private void applySolidifierSurplus() {
        if (completedCount == lastSurplusCheck) return;
        ProductionPlan adjusted = solidifierSurplus.apply(plan,
                s -> !completedStages[s.stageIndex] && !runningStages.containsKey(s.stageIndex)
                        && areDependenciesComplete(s),
                this::markStageCompleted);
        if (adjusted != plan) useExecutionPlan(adjusted);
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

    /**
     * 当前生产任务未占用玩家走位/开窗操作时返回 true（例如已暂停/熔炉挂起，或所有活跃步骤为空、仅在后台等待机器或冶炼炉完工），
     * 允许夜间自动睡眠控制器趁空闲去睡觉。
     */
    public boolean isIdleForAutoSleep() {
        if (state != State.RUNNING) return true;
        if (isPausedOrSuspended()) return cursorReturn == null && activeStep == null;
        return activeStep == null
                && cursorReturn == null
                && noSuspendedAction()
                && offloadForFetchStage < 0
                && !pauseNewDispatches
                && (!runningStages.isEmpty() || !activeSmelteryMelts.isEmpty());
    }

    // 已投料的机器和冶炼炉必须继续原来的收料流程，不能再次派料。
    boolean lineTransfersSettled() {
        return !reviewBeforeRetry && cursorReturn == null && !pendingTransfer(activeStep)
                && noSuspendedAction() && interruptedLoad == null && activeSmelteryMelts.isEmpty()
                && runningStages.values().stream().noneMatch(run -> run.interruptedTransfer != null
                        || run.outputDrainReceipt != null || run.drainSupply.pending());
    }

    boolean canRefreshPausedPlan() {
        return userPaused && cursorReturn == null && !furnaceSuspended && activeSmelteryMelts.isEmpty()
                && (reviewBeforeRetry || interruptedLoad != null || canYieldBeforeDispatch());
    }

    boolean canYieldBeforeDispatch() {
        return state == State.RUNNING && runningStages.isEmpty() && activeSmelteryMelts.isEmpty()
                && activeStep == null && cursorReturn == null && noSuspendedAction() && offloadForFetchStage < 0 && !pauseNewDispatches;
    }

    /** 切换的是角色的下一次操作，已经投料的机器、收货计数和借件始终归原单。 */
    boolean freeForQueue() {
        return !orderReturns.inputs.active() && state == State.RUNNING && !userPaused && !pauseAfterMold && !pauseNewDispatches
                && activeStep == null && cursorReturn == null && noSuspendedAction() && offloadForFetchStage < 0
                && openCraftingStationPos == null && activeSmelteryMelts.isEmpty()
                && !needsToolReplan && !drainingForResize && !meteringCell();
    }

    boolean yieldedDispatch() { return yieldedDispatch || furnaceSuspended; }
    boolean awaitingProtection() { return waitingForProtection != null && activeStep == null; }
    Map<ItemKey,Integer> outstanding() { return reservations.outstanding(); }

    com.gtnhrts.production.execution.actions.MachineInputLoans heldInputs() { return orderReturns.inputs; }

    boolean started() { return jobTick > 0; }

    void pendingOutputs(Set<ItemKey> items) {
        for (var stage : plan.stages) if (!completedStages[stage.stageIndex]) {
            items.add(stage.recipe.primaryOutput);
            for (var extra : stage.actualExtraOutputs()) items.add(extra.item);
        }
    }

    void queueContext(QueueSchedule.Context context, boolean hasOtherWork) {
        if (!context.equals(lastQueueContext)) idleGate.clear();
        lastQueueContext = context;
        queuePriority = context.earlier();
        queueDemand = context.others();
        incoming = context.incoming();
        queueHasOtherWork = hasOtherWork;
        otherMachineCount = context.running();
        reservations.queueStock(queuePriority, queueDemand);
        dispatch.queueMachines(context.machines());
        cachedStandingCreditsTick = -1;
    }

    void observeMachines(Minecraft mc) {
        if (state != State.RUNNING || userPaused || jobTick == 0) return;
        jobTick++;
        sampleMachines(mc);
    }

    private void sampleMachines(Minecraft mc) {
        for (ActiveMachineRun run : runningStages.values()) {
            int activeBefore = run.observedActiveControllers();
            run.updateActivity(mc, jobTick);
            if (run.observedActiveControllers() > activeBefore) transfers.progress();
            if (recorder != null) recorder.guard(() -> recorder.activity(run, run.observedActiveControllers()));
            timing.observe(run.stage.stageIndex, jobTick, run.assignedStation, run.observedActiveControllers(),
                    run.controllerCount(), run.collectedOutput);
        }
    }

    /** Settle a visit and all fully loaded machines first. A partially supplied
     * ordinary machine must be harvested by recovery before another top-up. */
    boolean needsNewTotal(boolean edited) {
        // An already shortened workbench wave cannot be extended by changing the total back.
        return edited || drainingForResize;
    }

    boolean readyForNewTotal() {
        if (state != State.RUNNING || isPausedOrSuspended() || cursorReturn != null
                || !activeSmelteryMelts.isEmpty() || !noSuspendedAction() || offloadForFetchStage >= 0) return false;
        if (activeStep != null && !(activeStep instanceof MachineProcessAction machine && machine.canFinishLoading())
                && !(activeStep instanceof MultiblockProcessAction multi && multi.canFinishLoading())) return false;
        return runningStages.isEmpty() || runningStages.values().stream().allMatch(run -> run.boundLine == null
                && run.interruptedTransfer == null && run.outputDrainReceipt == null && run.hasRemainingInputsToLoad());
    }

    void tickOrder(Minecraft mc, boolean resized) {
        boolean previous = pauseNewDispatches;
        if (resized) {
            drainingForResize = true;
            if (activeStep instanceof CraftStationAction craft && activeStepStageIdx >= 0) craft.finishCurrentBatch();
            if (activeSmelteryMelts.isEmpty()) pauseNewDispatches = true;
        }
        try {
            tick(mc);
        } finally {
            if (resized) pauseNewDispatches = previous;
        }
    }

    public boolean isReturningCursor() { return cursorReturn != null; }

    public boolean isUserPaused() {
        return userPaused;
    }

    public boolean isFurnaceSuspended() {
        return furnaceSuspended;
    }

    public boolean isSteamSuspended() {
        return furnaceSuspended && runningStages.values().stream().anyMatch(ActiveMachineRun::isSteamProcess);
    }

    public boolean isFurnaceReadyForResume() {
        return furnaceSuspended && furnaceReadyNotified;
    }

    /** 更新熔炉后台挂起标志位（支持无头环境下安全验证状态与 HUD 显示）。 */
    public void setFurnaceSuspendedState(boolean suspended, boolean readyNotified) {
        this.furnaceSuspended = suspended;
        this.furnaceReadyNotified = suspended && readyNotified;
    }

    /** 未结算的物料操作不能通过切换目标或重新派单绕过。 */
    static boolean pendingTransfer(IExecutionStep step) {
        return step instanceof StorageFetchAction fetch && fetch.hasPendingTransfer()
                || step instanceof PutItemAction put && put.hasPendingReturn()
                || step instanceof StorageDepositAction deposit && deposit.hasPendingTransfer()
                || step instanceof MachineProcessAction machine && machine.hasPendingTransfer()
                || step instanceof MultiblockProcessAction multi && multi.hasPendingTransfer()
                || step instanceof ProductionLineAction line && line.hasPendingTransfer();
    }

    /** A voluntary pause while a large cell is being metered must not leave the machine free to run on. */
    boolean meteringCell() {
        return activeStep instanceof MachineProcessAction machine && machine.meteringCell();
    }

    boolean deferPauseForMold() {
        if (!meteringCell()) return false;
        pauseAfterMold = true;
        return true;
    }

    boolean canFinishDeferredPause() {
        return pauseAfterMold && state == State.RUNNING && !userPaused && !meteringCell();
    }

    public void pauseByUser(Minecraft mc) { pause(mc, false); }

    boolean recoverCursor(Minecraft mc) {
        if (state != State.RUNNING || isPausedOrSuspended() || activeStep == null || cursorReturn != null
                || mc.thePlayer.inventory.getItemStack() == null || HeadlessContainerHelper.shouldYieldContainerActions(mc))
            return false;
        // Do not let the same stuck action restart indefinitely.
        if (jobTick - lastCursorReturn > 40) cursorInterruptions = 0;
        if (cursorInterruptions >= 3) return false;
        cursorReturn = activeStep.recoverCursor(mc);
        if (cursorReturn == null) return false;
        lastCursorReturn = jobTick;
        cursorInterruptions++;
        return true;
    }

    void holdForReview(Minecraft mc, String reason) {
        // 取消动作会清掉工序下标和窗口，先保留本次点击所属的真实步骤。
        stopReport = JobReports.review(JobReports.target(plan), currentOperation(), activeStep, reason);
        pause(mc, true);
    }

    private void pause(Minecraft mc, boolean unresolved) {
        if (state != State.RUNNING) return;
        if (stopReport == null) stopReport = new TaskReport(TaskReport.State.PAUSED, JobReports.target(plan),
                activeStep == null ? "" : currentOperation(), RtsI18n.zhEn("玩家暂停了合成", "Paused by player"),
                RtsI18n.zhEn("按键继续或在控制台恢复", "Resume using the key or the console"), "");
        pauseAfterMold = false;
        userPaused = true;
        if (recorder != null) recorder.guard(() -> {
            recorder.lifecycle("PAUSED", stopReport.reason());
            recorder.checkpoint(mc, completedStages, runningStages, true);
        });
        offloadForFetchStage = -1;
        if (unresolved) cursorReturn = null;
        boolean retain = retainStepOnPause(unresolved);
        if (activeStep != null && !retain) {
            interruptedLoad = unregisteredLoad();
            if (mc != null && mc.thePlayer != null) orderReturns.finish(mc, activeStep, plan.target);
            activeStep.cancel(mc);
            if (activeStep instanceof MachineProcessAction single && activeStepStageIdx >= 0) {
                var run = single.getRun();
                if (run.interruptedTransfer != null || run.outputDrainReceipt != null || !run.hasUntouchedInputs()) {
                    // A short inline job was not registered yet. Keep its actual station and receipt.
                    runningStages.put(activeStepStageIdx, run);
                    interruptedLoad = null;
                } else if (unresolved) reviewBeforeRetry = true;
            }
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
        }
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        fetchSkips.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        if (!retain) closeOpenCraftingStationIfAny(mc);
        highlightedTarget = null;
        try {
            NavigationEngine.get().cancel();
        } catch (Throwable ignored) {}
    }

    private boolean retainStepOnPause(boolean unresolved) {
        // Keep the current step and its accounting frozen until an explicit resume.
        if (cursorReturn != null) return true;
        boolean retain = false;
        if (activeStep instanceof IExecutionStep.FluidCollector collector && collector.getRun().needsResupply()) {
            retain = !unresolved;
            if (unresolved) reviewBeforeRetry = true;
        } else if (activeStep instanceof CraftStationAction craft) {
            CraftStationAction next = unresolved ? null : craft.resumeAfterPause();
            // An outstanding grid transfer is tied to this window. Only a voluntary pause
            // may continue that same action; a rejected click must never be replayed.
            retain = !unresolved && next == null;
            if (unresolved) reviewBeforeRetry = true;
            else if (next != null && activeStepStageIdx >= 0)
                stepToResume = new SuspendedStep(next, activeStepStageIdx, craft.getStation());
        } else if (activeStep instanceof PutItemAction) {
            if (unresolved) reviewBeforeRetry = true;
            retain = !unresolved;
        } else if (activeStep instanceof MultiblockProcessAction || activeStep instanceof StorageFetchAction
                || activeStep instanceof StorageDepositAction || activeStep instanceof ProductionLineAction) {
            retain = !unresolved && pendingTransfer(activeStep);
            if (retain && activeStep instanceof StorageFetchAction fetch) fetch.pauseSplit();
            if (unresolved) reviewBeforeRetry = true;
        } else if (activeStep instanceof MachineProcessAction single && !unresolved && single.hasPendingTransfer()) {
            // 外接输出与旧产物清理也可能在等待入包，两者都不能凭新的背包快照重建。
            retain = true;
        }
        return retain;
    }

    /** 从 F6 用户手动暂停或熔炉烧制后台自动挂起状态恢复运行。 */
    public void resumeFromPause() {
        idleGate.clear();
        stopReport = retryReport = powerWait = null;
        retryUntil = 0;
        if (userPaused) dispatch.resetRoutes();
        interruptedLoad = null;
        userPaused = false;
        if (recorder != null) recorder.guard(() -> recorder.lifecycle("RUNNING", null));
        furnaceSuspended = false;
        furnaceReadyNotified = false;
        furnaceWaitIdleTicks = 0;
        furnaceOvertimeSuspendedTicks = 0;
        postResumeGraceTicks = FurnaceSuspendPolicy.POST_RESUME_GRACE_TICKS;
        fullDepositChests.clear();
        hotOffload.reset();
        lastDepositZeroTick = -1000L;
        consecutiveZeroFetchTicks = 0;
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        fetchSkips.clear();
        currentSweepStops = 0;
        // 将所有运行中机器的 lastVisitTick 回拨至少 80 tick，使刚解除熔炉挂起的机器立即满足访问冷却门槛并前往验货收取
        long nudgeVisitTick = Math.max(0L, jobTick - 80L);
        for (ActiveMachineRun r : runningStages.values()) {
            if (r != null && r.drainSupply.pending()) r.drainSupply.resume();
            if (r != null) r.resetSharedInputProgress();
            if (r != null && r.usesMachineIo()) r.machineIo().resume();
            if (r != null && r.lastVisitTick > nudgeVisitTick) {
                r.lastVisitTick = nudgeVisitTick;
            }
        }
    }

    public ProductionTimeline timeline() {
        return timing.snapshot(plan, jobTick);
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
        // “保存上次做法”应锁定上次用过的材料。断点恢复仍使用原工序记录。
        String actual = PinnedRecipeSpec.patternFromTree(plan.rootTree, rootPin);
        if (actual == null) return Collections.emptyMap();
        if (rootPin.equals(actual)) return getConfirmedRecipes();
        var saved = new java.util.LinkedHashMap<>(confirmedRecipes);
        saved.put(plan.target.canonicalKey(), actual);
        return Collections.unmodifiableMap(saved);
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
        run.collectedOutput += received;
        transfers.progress();
        timing.received(run.stage.stageIndex, run.collectedOutput);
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
        if (activeStep instanceof MachineProcessAction machine && !machine.restoring()
                && machine.mayHaveInputsInMachine()
                && !runningStages.containsValue(machine.getRun())) return machine.getRun();
        return null;
    }

    /** 已登记的在途工序及投料中断后仍须核账的机器。列表为快照，调用方不得修改工序。 */
    public List<ActiveMachineRun> recoveryRuns() {
        List<ActiveMachineRun> runs = getRunningRunsSnapshot();
        ActiveMachineRun extra = interruptedLoad != null ? interruptedLoad : unregisteredLoad();
        if (extra != null && !runs.contains(extra)) runs.add(extra);
        return runs;
    }

    public List<ActiveMachineRun> getRunningRunsSnapshot() {
        return new ArrayList<>(runningStages.values());
    }

    void recordCraftReceipt(int index, int confirmed) {
        if (index < 0 || index >= plan.stages.size() || confirmed <= 0 || completedStages[index]) return;
        timing.received(index, confirmed);
        var stage = plan.stages.get(index);
        if (!stage.recipe.isCraftingRecipe() || !plan.isProduct(stage.recipe.primaryOutput)) return;
        if (partialCraftIndex != index) partialCraftItems = 0;
        partialCraftIndex = index;
        partialCraftItems = Math.max(partialCraftItems, Math.min(stage.expectedOutputCount, confirmed));
    }

    ItemKey partialCraftProduct() {
        return partialCraftItems() == 0 ? null : plan.stages.get(partialCraftIndex).recipe.primaryOutput;
    }

    int partialCraftItems() {
        return partialCraftIndex >= 0 && !completedStages[partialCraftIndex] ? partialCraftItems : 0;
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

    ItemKey chancedShortfallOutput() { return chancedShortfallOutput; }

    public String getFailureReason() {
        return failureReason;
    }

    public BlockPos3 getHighlightedTarget() {
        if (activeStep == null && !supplyWaits.isEmpty()) return supplyWaits.values().iterator().next().station().pos;
        return highlightedTarget;
    }

    private static String safeStopKeyLabel() {
        try {
            String lbl = RtsKeyHandler.stopAllKeyLabel();
            if (lbl != null && !lbl.isEmpty()) return lbl;
        } catch (Throwable ignored) {}
        return "P";
    }

    String completionText(int orderTotal) {
        String done = RtsI18n.trf("gtnhrts.job.completed", "Completed: %dx %s", orderTotal, plan.orderName());
        if (storedOutputs.isEmpty()) return done;
        List<String> receipts = new ArrayList<>();
        storedOutputs.forEach((where, count) -> receipts.add(where + " ×" + count));
        return done + RtsI18n.zhEn(" · 已存入 ", " · Stored in ") + String.join(" / ", receipts);
    }

    public String getCurrentStepText() {
        if (state == State.COMPLETED) return completionText(plan.targetCount);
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
        if (cursorReturn != null) return RtsI18n.zhEn("正在收好光标物品并核对进度", "Returning held items and checking progress");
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
            if (isSteamSuspended()) return RtsI18n.zhEn(
                    "蒸汽加工挂起中（约 " + secs + " 秒）· 按 [" + keyLbl + "] 继续",
                    "Steam processing suspended (~" + secs + "s) · Press [" + keyLbl + "] to resume");
            return RtsI18n.zhEn(
                    "熔炉烧制挂起中（约 " + secs + " 秒）· 按 [" + keyLbl + "] 继续",
                    "Furnace smelting suspended (~" + secs + "s) · Press [" + keyLbl + "] to resume");
        }
        if (activeStep != null) {
            return activeStep.getStatusText();
        }
        if (!supplyWaits.isEmpty() && runningStages.isEmpty()) return supplyWaits.values().iterator().next().message();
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
                    boolean feeding = r.hasRemainingInputsToLoad();
                    sb.append(r.boundLine.name)
                            .append(feeding ? RtsI18n.zhEn(" 等待补料 ", " Waiting to feed ")
                                    : RtsI18n.zhEn(" 等待收取 ", " Waiting to collect "));
                    if (!feeding && r.baselineOutputSnapshot.size() == 1) {
                        sb.append(r.baselineOutputSnapshot.keySet().iterator().next()).append(' ');
                    }
                    sb.append(r.collectedOutput).append('/').append(r.stage.expectedOutputCount);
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
        yieldedDispatch = false;
        if (recorder == null) {
            tickJob(mc);
            return;
        }
        recorder.enter(mc, jobTick);
        try {
            tickJob(mc);
        } finally {
            recorder.leave();
            recorder.guard(() -> {
                if (activeStep == null) recorder.endAction("INTERRUPTED", null);
                if (state == State.RUNNING) {
                    recorder.lifecycle(userPaused ? "PAUSED" : furnaceSuspended ? "SUSPENDED" : "RUNNING", null);
                }
                recorder.checkpoint(mc, completedStages, runningStages, state != State.RUNNING);
            });
            if (state != State.RUNNING) recorder.finish(state.name(), failureReason);
        }
    }

    private void tickJob(Minecraft mc) {
        if (state != State.RUNNING) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        if (cursorReturn != null) {
            if (!userPaused && !HeadlessContainerHelper.shouldYieldContainerActions(mc) && cursorReturn.tick(mc))
                cursorReturn = null;
            return;
        }
        if (userPaused) {
            // 暂停期间不推进调度，只允许已拿到光标上的那一组按原计划拆分归还。
            if (activeStep instanceof StorageFetchAction fetch && !HeadlessContainerHelper.shouldYieldContainerActions(mc))
                fetch.finishPausedSplit(mc);
            return;
        }
        if (supplyOrigin == null) supplyOrigin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (jobTick == 0) {
            initialCellFluids.addAll(filledCellCounts(mc).keySet());
            orderReturns.start(mc);
        }
        jobTick++;
        if (recorder != null) recorder.clock(jobTick);

        // 持续实时观测每一台异步运行中机器与匠魂冶炼炉熔化任务的 TileEntity 激活状态
        sampleMachines(mc);
        // A short job can stay at the machine from loading through pickup. It never joins
        // runningStages. Read the same world signal without advancing the scheduler twice.
        ActiveMachineRun foreground = unregisteredLoad();
        if (foreground != null) {
            int active = foreground.isWorkingInWorld(mc) ? 1 : 0;
            timing.observe(foreground.stage.stageIndex, jobTick, foreground.assignedStation, active, 1, foreground.collectedOutput);
            if (recorder != null) recorder.guard(() -> recorder.activity(foreground, active));
        }
        // A different furnace's timeout must not cancel the visit while a live mold limits a large pour.
        if (!meteringCell() && !updateActiveSmelteryMelts(mc)) {
            if (activeStep != null) {
                activeStep.cancel(mc);
                activeStep = null;
            }
            return;
        }

        if (activeStep == null) {
            if (ProductionHotbar.restoreLoan(mc)) return;
            applySolidifierSurplus();
            if (allStagesFinished()) {
                closeOpenCraftingStationIfAny(mc);
                if (tryRecycleCells(mc,
                        InputOverrideHandler.getPlayerFeet(mc.thePlayer), true)) return;
                if (inputReturns.pending()) {
                    if (!HeadlessContainerHelper.readyForResupply(mc)) return;
                    var visit = inputReturns.next(mc, reservations.playerReservationsExcluding(-1));
                    if (visit != null) {
                        startStep(visit, -1, false, true, inputReturns.destination());
                        return;
                    }
                }
                if (orderReturns.mounted.pending()) {
                    if (!HeadlessContainerHelper.readyForResupply(mc)) return;
                    startStep(orderReturns.mounted.restore(), -1, false, true, orderReturns.mounted.destination());
                    return;
                }
                if (orderReturns.inputs.pending()) {
                    if (!HeadlessContainerHelper.readyForResupply(mc)) return;
                    startStep(orderReturns.inputs.restore(), -1, false, true, orderReturns.inputs.destination());
                    return;
                }
                PutItemAction returnStep = orderReturns.next(mc, plan, queueDemand);
                if (returnStep != null) {
                    startStep(returnStep, -1, false, false, orderReturns.destination());
                    return;
                }
                orderReturns.reportSkipped();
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
            // 处于用户暂停（F6）或等待炉子、蒸汽机自动挂起期间，仅保留轻量级后台状态监控。
            if (userPaused || furnaceSuspended) {
                monitorSuspendedMachines(mc);
                if (userPaused || furnaceSuspended) {
                    return;
                }
            }
            // 玩家正在床上入睡期间（通常仅几秒即跳过夜晚），暂缓派发新走位动作，醒来后立刻继续收料/派单。
            if (mc.thePlayer.isPlayerSleeping()) {
                return;
            }
            if (postResumeGraceTicks > 0) {
                // 递减恢复后防重挂起宽限期计数器
                postResumeGraceTicks--;
            }
            if (coverVisit != null) {
                if (!HeadlessContainerHelper.readyForResupply(mc)) return;
                if (ProductionInventory.freeSlots(mc) == 0 && depositForCover(mc)) return;
                var visit = coverVisit;
                coverVisit = null;
                startStep(visit.action(), visit.stage(), visit.load(), visit.collect(), visit.target());
                return;
            }
            if (startingFurnace != null) {
                if (!HeadlessContainerHelper.readyForResupply(mc)) return;
                var machine = startingFurnace;
                startingFurnace = null;
                startingFuelFetch = null;
                int index = machine.getRun().stage.stageIndex;
                startStep(machine.afterFuelFetch(reservations.playerReservationsExcluding(index)), index,
                        machine.getMode() == MachineProcessAction.Mode.LOAD_ONLY, false, machine.getStation().pos);
                return;
            }
            // Outstanding item transfers are checked on the original machine BEFORE
            // fetching, returning cells, reallocating anything or giving a peer the work.
            for (ActiveMachineRun pending : runningStages.values()) {
                if (pending.interruptedTransfer == null && pending.outputDrainReceipt == null) continue;
                int index = pending.stage.stageIndex;
                var action = new MachineProcessAction(pending, MachineProcessAction.Mode.COLLECT_OR_TOPUP,
                        false, reservations.playerReservationsExcluding(index));
                startStep(action, index, false, true, pending.assignedStation.pos);
                return;
            }
            // 先处理已观察到的排液缺口，不能让缺空瓶的工序因不可收货而永远排不到补给。
            for (ActiveMachineRun pending : runningStages.values()) {
                if (pending.drainSupply.pending()) {
                    continueDrainSupply(mc, pending);
                    return;
                }
                if (pending.sharedInputSupply != null) {
                    continueSharedInputSupply(mc, pending);
                    return;
                }
            }
            if (stepToResume != null) {
                SuspendedStep pending = stepToResume;
                if (pending.action() instanceof WaterFillAction
                        && com.gtnhrts.interaction.window.InventoryReturnSync.waiting(mc.thePlayer)) {
                    return;
                }
                int free = pending.action() instanceof CraftStationAction ? ProductionInventory.freeSlots(mc)
                        : ProductionInventory.freeBackpackSlots(mc.thePlayer.inventory.mainInventory);
                if (free == 0) {
                    offloadForFetchStage = pending.stageIndex();
                    continueOffloadForFetch(mc);
                    return;
                }
                if (pending.action() instanceof WaterFillAction water) {
                    int needEmpty = water.requiredEmptyBuckets();
                    ItemKey emptyKey = water.getInputKey();
                    if (needEmpty > 0 && emptyKey != null) {
                        Map<ItemKey, Integer> liveInv = reservations.playerStock(mc);
                        int haveEmpty = StorageCapacity.countMatching(liveInv, emptyKey);
                        if (haveEmpty < needEmpty) {
                            StorageFetchAction fetchEmpty = buildBatchFetchFromDeficits(
                                    mc, liveInv, Collections.singletonMap(emptyKey, needEmpty - haveEmpty),
                                    pending.stageIndex());
                            if (fetchEmpty != null) {
                                startStep(fetchEmpty, -1, false, false, fetchEmpty.getChestPos());
                                return;
                            }
                        }
                    }
                }
                if (pending.replacement() != null) {
                    ProductionPlan.PlannedStage tool = pending.replacement();
                    // 先消费掉补做请求。临时动作不计入计划进度，也不能再次挂起覆盖原工序。
                    stepToResume = new SuspendedStep(pending.action(), pending.stageIndex(), pending.station());
                    if (hasAllRequiredInputsInInventory(reservations.playerStock(mc), tool)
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
            var hotSlots = HotItemSafetyHelper.unprotectedHotSlots(mc);
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            boolean sleep = idleGate.armed(jobTick) && idleGate.sleep(jobTick, idleState(mc, feet),
                    !hotSlots.isEmpty() || mc.thePlayer.inventory.getItemStack() != null);
            if (!sleep) {
                idleGate.clear();
                powerWait = null;
                waitingForProtection = null;
                dispatch.beginDispatch(jobTick);
                if (recorder != null) recorder.beginDecision();
                dispatchNextAction(mc, feet, hotSlots);
                if (recorder != null) recorder.guard(() -> recorder.endDecision(
                        activeStep != null ? activeStep.getClass().getSimpleName()
                                : pauseNewDispatches ? "DISPATCH_PAUSED"
                                : powerWait != null ? "POWER" : dispatch.waitingForPeer ? "STATION_BUSY"
                                : !supplyWaits.isEmpty() ? "SUPPLY_COOLDOWN"
                                : !runningStages.isEmpty() || !activeSmelteryMelts.isEmpty() ? "IN_FLIGHT" : "NO_ELIGIBLE_STAGE",
                        activeStep != null));
            }
            yieldedDispatch = activeStep == null;
            // 连做结束后不能让空工作台占住窗口，否则调度器无法把角色交给后单。
            if (yieldedDispatch && openCraftingStationPos != null) closeOpenCraftingStationIfAny(mc);
            if (yieldedDispatch && runningStages.isEmpty() && nextPendingIndex(0) >= 0
                    && (otherMachineCount > 0 || (!queuePriority.isEmpty() || !incoming.isEmpty()) && waitingForPriority(mc))) {
                idleZeroRunningTicks = 0;
                waitingForPeerTicks = 0;
                return;
            }
            if (activeStep == null && !supplyWaits.isEmpty() && runningStages.isEmpty() && !pauseNewDispatches) {
                idleZeroRunningTicks = 0;
                return;
            }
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
                    if (idleZeroRunningTicks == 2 && completedCount > 0 && exhaustedBetweenStages(mc)) {
                        needsToolReplan = true;
                        return;
                    }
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
                    boolean canSuspend = !queueHasOtherWork && activeSmelteryMelts.isEmpty() && waitingForProtection == null;
                    long maxRemainingTicks = 0L;
                    for (ActiveMachineRun r : runningStages.values()) {
                        boolean working = r.observedActiveControllers() > 0 || r.isProductionLineRun();
                        anyStillWorking |= working;
                        boolean furnace = r.stage.recipe.kind == RecipeStep.Kind.SMELTING
                                || r.assignedStation != null && r.assignedStation.type == StationType.VANILLA_FURNACE;
                        // 同时还有需添料、倒液、看护产线等工作时，不能只等最慢一台。
                        if ((!furnace && !r.isSteamProcess()) || r.stage.recipe.primaryOutput.isFluid()
                                || r.usesMachineIo() || r.outputBlockedByInventory) canSuspend = false;
                        if (working) maxRemainingTicks = Math.max(maxRemainingTicks, r.estimateRemainingTicks(jobTick));
                    }
                    if (canSuspend && anyStillWorking) {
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
                            boolean steam = isSteamSuspended();
                            String title = steam ? RtsI18n.zhEn("蒸汽加工挂起", "Steam Processing Suspended")
                                    : RtsI18n.zhEn("熔炉挂起", "Furnace Suspended");
                            String msg = RtsI18n.zhEn(
                                    (steam ? "蒸汽加工中" : "熔炉烧制中") + "（约 " + secs + " 秒），已释放视角 · 完成后自动收取，按 [" + keyLbl + "] 可继续",
                                    (steam ? "Steam processing" : "Furnace smelting") + " (~" + secs + "s) · Camera released. Collecting automatically. Press [" + keyLbl + "] to resume");
                            MuoniumIslandBridge.publishNotice(title,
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
                    // 所有在途机器与冶炼炉均已停机但连续 200 tick 无法派发任何收料进展时，
                    // 立即识别空流体单元耗尽或零进展收料死锁并快速失败，交由 TaskManager 自动触发重规划补做空单元。
                    if (!anyStillWorking && activeSmelteryMelts.isEmpty() && waitingForProtection == null) {
                        idleFinishedRunningTicks++;
                        if (idleFinishedRunningTicks >= 200) {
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

        var observed = activeStep instanceof IExecutionStep.FluidCollector machineStep
                ? machineStep.getRun() : runningStages.get(activeStepStageIdx);
        long pendingBefore = observed == null ? 0 : pendingLoad(observed);
        int receivedBefore = observed == null ? 0 : observed.collectedOutput;
        boolean started = observed != null && observed.loadedOnce;
        int crafted = activeStep instanceof CraftStationAction station ? station.confirmedOutput() : 0;
        if (beforeTransfer == null && (activeStep instanceof StorageFetchAction || activeStep instanceof StorageDepositAction))
            beforeTransfer = bagContents(mc);
        IExecutionStep.Status st = activeStep.tick(mc);
        if (observed != null && (observed.collectedOutput > receivedBefore || pendingLoad(observed) < pendingBefore
                || !started && observed.loadedOnce)
                || activeStep instanceof CraftStationAction station && station.confirmedOutput() > crafted)
            transfers.progress();
        if (st == IExecutionStep.Status.RUNNING && activeStep.needsEmptySlotForCover()
                && coverVisit == null && ProductionInventory.freeSlots(mc) == 0 && !pendingTransfer(activeStep)
                && mc.thePlayer.inventory.getItemStack() == null && !HeadlessContainerHelper.isServerContainerOpen(mc)) {
            coverVisit = new CoverVisit(activeStep, activeStepStageIdx, activeStepIsLoad, activeStepIsCollect, highlightedTarget);
            if (!depositForCover(mc)) coverVisit = null; // 下刻由原动作给出腾格提示。
            return;
        }
        if (st != IExecutionStep.Status.RUNNING && activeStep instanceof StorageDepositAction deposit
                && deposit.confirmedOutputStored() > 0) {
            reportStoredOutput(deposit.getChestPos(), deposit.confirmedOutputStored());
        }
        if (activeStep instanceof CraftStationAction craft) recordCraftReceipt(activeStepStageIdx, craft.confirmedOutput());
        if (st == IExecutionStep.Status.DONE && activeStep instanceof CraftStationAction craft && craft.endedEarly()) {
            // Credit only the observed wave. Marking this stage complete would
            // invent the remainder of the old plan when taking the checkpoint.
            orderReturns.finish(mc, activeStep, plan.target);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = activeStepIsCollect = false;
            highlightedTarget = null;
            return;
        }
        if (st == IExecutionStep.Status.FAILED && pendingTransfer(activeStep)) {
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold(
                    "物料转移尚未核对，保留原订单 · " + activeStep.getFailureReason());
        }
        if (activeStep instanceof MachineProcessAction machine && machine.restoring()
                && st != IExecutionStep.Status.RUNNING) {
            if (pendingTransfer(machine) || mc.thePlayer.inventory.getItemStack() != null)
                throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("归还操作还在进行，请核对机器和背包");
            boolean installed = st == IExecutionStep.Status.DONE;
            if (!installed) machine.cancel(mc);
            if (machine.getMode() == MachineProcessAction.Mode.RESTORE_INPUT)
                orderReturns.inputs.finish(machine.inputRestored(), machine.getFailureReason());
            else orderReturns.mounted.finish(installed, machine.getFailureReason());
            activeStep = null;
            activeStepIsCollect = false;
            highlightedTarget = null;
            return;
        }
        if (inputReturns.handles(activeStep) && st != IExecutionStep.Status.RUNNING) {
            if (pendingTransfer(activeStep) || mc.thePlayer.inventory.getItemStack() != null)
                throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("收尾回收余液尚未核对");
            boolean success = st == IExecutionStep.Status.DONE;
            if (!success) activeStep.cancel(mc);
            orderReturns.finish(mc, activeStep, plan.target);
            inputReturns.settled(mc, success);
            activeStep = null;
            activeStepIsCollect = false;
            highlightedTarget = null;
            return;
        }
        if (activeStep instanceof PutItemAction put && st != IExecutionStep.Status.RUNNING) {
            boolean success = st == IExecutionStep.Status.DONE;
            if (!success) put.cancel(mc);
            orderReturns.settled(mc, put, success);
            activeStep = null;
            highlightedTarget = null;
            return;
        }
        if (st == IExecutionStep.Status.RUNNING && activeStep instanceof StorageDepositAction dep
                && !loggedStuckDepositForCurrentStep && dep.getDepositedCount() == 0
                && (jobTick - stepStartedAt) >= 200L) {
            loggedStuckDepositForCurrentStep = true;
            com.gtnhrts.FailureLog.record(mc, "存仓卡顿", diagnosticContext(),
                    "存仓超过10秒无存入(" + (jobTick - stepStartedAt) + "t): " + dep.diagnosticDetail());
        }
        if (st == IExecutionStep.Status.FAILED) {
            String cause = com.gtnhrts.FailureLog.describe(activeStep::getFailureReason);
            com.gtnhrts.FailureLog.event("步骤未成功 " + stepContext() + " " + cause);
            if (recorder != null) recorder.guard(() -> {
                recorder.inventory(mc);
                recorder.endAction("FAILED", cause);
            });
            // 部分失败会被调度器自行恢复。连续多次失败时先留现场，避免反复换站却始终没有最终错误。
            if (++failedAttempts >= 2) {
                TaskReport problem = stepProblem(cause);
                retryReport = new TaskReport(TaskReport.State.RETRYING, problem.task(), problem.step(), problem.reason(),
                        RtsI18n.zhEn("步骤连续失败 " + failedAttempts + " 次，正在尝试恢复",
                                failedAttempts + " failed attempts, trying to recover"), problem.detail());
                retryUntil = jobTick + 60;
            }
            if (failedAttempts == 3) {
                com.gtnhrts.FailureLog.record(mc, "合成连续重试", stepContext(), cause);
            }
        } else if (st == IExecutionStep.Status.DONE) {
            failedAttempts = 0;
            retryReport = null;
        }
        if (activeStep instanceof IExecutionStep.FluidCollector collector) {
            ActiveMachineRun run = collector.getRun();
            // A transfer can be confirmed after this tick's activity sample, just before a pause
            // or a hand-off. Record it immediately without counting the processing tick twice.
            timing.received(run.stage.stageIndex, run.collectedOutput);
            previousTargetGained += run.previousTargetGained;
            run.previousTargetGained = 0;
        } else if (activeStep instanceof ProductionLineAction) {
            ActiveMachineRun run = runningStages.get(activeStepStageIdx);
            if (run != null) timing.received(activeStepStageIdx, run.collectedOutput);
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
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof MachineProcessAction furnace
                && furnace.needsStartingFuelTicks() > 0 && !activeStepIsCollect && startingFurnace == null
                && mc.thePlayer.inventory.getItemStack() == null && tryFetchStartingFuel(mc, furnace)) return;
        ActiveMachineRun occupied = activeStep instanceof MachineProcessAction machine && machine.occupiedBeforeLoad()
                ? machine.getRun() : activeStep instanceof MultiblockProcessAction multi && multi.occupiedBeforeLoad()
                    ? multi.getRun() : null;
        if (st == IExecutionStep.Status.FAILED && occupied != null) {
            runningStages.remove(activeStepStageIdx, occupied);
            dispatch.deferOccupied(occupied.assignedStation, jobTick, activeStep.getFailureReason());
            stickyFetchStageIdx = activeStepStageIdx;
            cachedStandingCreditsTick = -1;
            checkedSupply = null;
            highlightedTarget = null;
            activeStep.cancel(mc);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = activeStepIsCollect = false;
            return;
        }
        if (st == IExecutionStep.Status.FAILED && tryReassignUnreachable(mc)) return;
        if (st == IExecutionStep.Status.DONE) {
            waitingForPeerTicks = 0;
            if (!(activeStep instanceof MachineProcessAction machine)
                    || machine.getRun().waitingForCellsVisits == 0) idleFinishedRunningTicks = 0;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CraftStationAction craft
                && (tryAnotherCraftingGrid(mc, craft) || tryResupplyCraftTool(mc, craft))) {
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
                && tinkers.needsStorageSpace() && noSuspendedAction()) {
            offloadAndResume(mc, tinkers.resumeAfterDeposit(), tinkers.getStation());
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CraftStationAction blocked
                && blocked.needsStorageSpace() && noSuspendedAction()) {
            openCraftingStationPos = null;
            offloadAndResume(mc, blocked.resumeAfterDeposit(), blocked.getStation());
            return;
        }
        if (coverVisit != null && activeStep instanceof StorageDepositAction deposit && st != IExecutionStep.Status.RUNNING) {
            if (ProductionInventory.freeSlots(mc) == 0) fullDepositChests.add(deposit.getChestPos());
            if (st == IExecutionStep.Status.FAILED) {
                deposit.cancel(mc);
                orderReturns.finish(mc, deposit, plan.target);
                activeStep = null;
                highlightedTarget = null;
            } else {
                onActiveStepDone(mc);
            }
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageDepositAction && offloadForFetchStage >= 0) {
            fullDepositChests.add(((StorageDepositAction) activeStep).getChestPos());
            activeStep.cancel(mc);
            activeStep = null;
            continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageFetchAction
                && ((StorageFetchAction) activeStep).stoppedByInventorySpace()) {
            StorageFetchAction blocked = (StorageFetchAction) activeStep;
            rememberSkip(blocked);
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
            failedStepDetail = com.gtnhrts.FailureLog.describe(activeStep::diagnosticDetail);
            String failedAction = activeStep.getClass().getSimpleName();
            int failedIdx = activeStepStageIdx;
            interruptedLoad = unregisteredLoad();
            orderReturns.finish(mc, activeStep, plan.target);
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
                        timing.finish(i, jobTick);
                        completedCount++;
                    }
                }
                if (!orderReturns.hasReceipts() && !inputReturns.pending()) state = State.COMPLETED;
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
            timing.observe(entry.getKey(), jobTick, melt.stage.station, 1, 1, 0);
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

    private boolean tryFetchStartingFuel(Minecraft mc, MachineProcessAction furnace) {
        var snapshot = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
        var protectedFuel = reservations.reservedSolidItems();
        queueDemand.forEach((key, count) -> protectedFuel.merge(key, count, StageSupplies::add));
        var reserve = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(
                protectedFuel, reservations.playerStock(mc));
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var trip = StartingFuel.choose(snapshot, reserve, feet, furnace.needsStartingFuelTicks(), key -> {
            var stack = ItemKeyAdapter.toStack(key);
            return MachineProcessAction.isSafeFurnaceFuelStack(stack)
                    ? net.minecraft.tileentity.TileEntityFurnace.getItemBurnTime(stack) : 0;
        });
        if (trip == null) return false;
        var local = FluidContainerReservationPolicy.computeLocalChestSolidReservations(snapshot, trip.chest(), reserve);
        startingFuelFetch = new StorageFetchAction(trip.chest(), Map.of(trip.key(), trip.count()), furnace.getStation().pos)
                .forStage(activeStepStageIdx).withReservedSolidItems(local);
        startingFurnace = furnace;
        furnace.cancel(mc);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        startStep(startingFuelFetch, -1, false, false, trip.chest());
        return true;
    }

    private boolean tryReassignUnreachable(Minecraft mc) {
        if (activeStepIsCollect) return false;
        ActiveMachineRun run;
        if (activeStep instanceof MultiblockProcessAction multi && multi.unreachableBeforeLoad()) {
            run = multi.getRun();
        } else if (activeStep instanceof MachineProcessAction machine && machine.canReassignBeforeLoad()) {
            run = machine.getRun();
        } else {
            return false;
        }

        // 只有接近失败或持续拒收的空机才能撤销预留。短工序的 FULL 模式还未登记到 runningStages。
        if (runningStages.containsKey(activeStepStageIdx) && !runningStages.remove(activeStepStageIdx, run)) return false;
        if (!dispatch.excludeUnreachable(run, InputOverrideHandler.getPlayerFeet(mc.thePlayer),
                StationRegistry.get().getStations(), com.gtnhrts.world.StorageAccessConfig.get())) {
            return false; // 没有备选机，保留原本的具体故障位置。
        }
        GtnhRtsMod.LOG.warn("[ParallelJob] Reassigning stage #{} before loading: {}",
                activeStepStageIdx + 1, activeStep.getFailureReason());
        activeStep.cancel(mc);
        activeStep = null;
        activeStepStageIdx = -1;
        activeStepIsLoad = activeStepIsCollect = false;
        highlightedTarget = null;
        cachedStandingCreditsTick = -1;
        return true;
    }

    private void onActiveStepDone(Minecraft mc) {
        com.gtnhrts.FailureLog.event("结束 " + stepContext() + " tick=" + jobTick);
        IExecutionStep finished = activeStep;
        int idx = activeStepStageIdx;
        boolean wasLoad = activeStepIsLoad;
        boolean wasCollect = activeStepIsCollect;
        if (finished instanceof StorageFetchAction fetched) {
            var owner = runningStages.get(fetched.getRequestingStage());
            if ((fetched == recoveryFetch || fetched == startingFuelFetch || owner != null && owner.needsResupply())
                    && (fetched.hasPendingTransfer() || mc.thePlayer.inventory.getItemStack() != null))
                throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("补给取物回执尚未确认");
        }
        orderReturns.finish(mc, finished, plan.target);
        updateRecyclableCells(mc, idx);
        if (finished instanceof IExecutionStep.FluidCollector collector && collector.getRun().needsResupply()
                && (pendingTransfer(finished) || mc.thePlayer.inventory.getItemStack() != null
                    || HeadlessContainerHelper.isServerContainerOpen(mc)))
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("离开机器补给前窗口或持物尚未核对");
        if (recorder != null) recorder.guard(() -> {
            recorder.inventory(mc);
            recorder.endAction("DONE", null);
        });

        BlockPos3 chest = finished instanceof StorageFetchAction fetch ? fetch.getChestPos()
                : finished instanceof StorageDepositAction deposit ? deposit.getChestPos() : null;
        if (chest != null && beforeTransfer != null) {
            String loop = transfers.record(chest, finished instanceof StorageFetchAction, beforeTransfer, bagContents(mc));
            beforeTransfer = null;
            if (loop != null) {
                failureReason = loop;
                failedStepDetail = com.gtnhrts.FailureLog.describe(finished::diagnosticDetail);
                failedStepContext = stepContext();
                stopReport = TaskReport.problem(TaskReport.State.FAILED, JobReports.target(plan), currentOperation(), loop, "");
                activeStep = null;
                activeStepStageIdx = -1;
                activeStepIsLoad = activeStepIsCollect = false;
                highlightedTarget = null;
                state = State.FAILED;
                return;
            }
        }

        activeStep = null;
        activeStepStageIdx = -1;
        activeStepIsLoad = false;
        activeStepIsCollect = false;

        if (finished instanceof StandingSupplyCheck check) {
            if (check.missing().isEmpty()) {
                checkedSupply = check.station;
                checkedStage = idx;
                checkedAt = jobTick;
                stickyFetchStageIdx = idx;
                supplyWaits.remove(idx);
            } else {
                supplyWaits.put(idx, new SupplyWait(jobTick + 100, check.missing(), check.station));
                stickyFetchStageIdx = -1;
            }
            return;
        }
        if (finished instanceof IExecutionStep.FluidCollector collector && collector.getRun().needsResupply()) {
            var blocked = collector.getRun();

            // 短工序的 FULL 模式原先不登记在途记录。此处保留同一运行实例和全部端口，不能换机重投。
            runningStages.put(idx, blocked);
            blocked.lastVisitTick = jobTick;
            return;
        }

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
            rememberSkip(fetchDone);
            com.gtnhrts.FailureLog.event("取物 " + fetchDone.getChestPos() + " 实取=" + fetchDone.getTotalFetchedCount()
                    + " " + com.gtnhrts.FailureLog.describe(fetchDone::diagnosticDetail));
            BlockPos3 fetchedPos = fetchDone.getChestPos();
            if (fetchDone.canTryOtherStorage()) {
                GtnhRtsMod.LOG.warn("[ParallelJob] Skipping storage {} for remaining items {}: {}",
                        fetchedPos, fetchDone.getStorageExhaustedKeys(), fetchDone.getFailureReason());
            }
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
                var reasons = fetchSkips.get(fetchDone.getRequestingStage());
                if (reasons != null) reasons.remove(fetchedPos);
                reservations.staged(fetchDone.getRequestingStage());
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
            var owner = runningStages.get(fetchDone.getRequestingStage());
            if (owner != null && owner.needsResupply()) {
                if (owner.drainSupply.pending()) owner.drainSupply.fetched(fetchDone);
                currentSweepVisitedChests.clear();
                currentSweepStops = 0;
                return;
            }
            StorageFetchAction chainedSweep = fetchDone == startingFuelFetch || stepToResume != null || fetchDone.stoppedByInventorySpace()
                    || usesUnifiedPlanner()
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
            com.gtnhrts.FailureLog.event(com.gtnhrts.FailureLog.describe(dep::diagnosticDetail));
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
                boolean tryAnotherChest = StorageFullGuardPolicy.tryNextDepositChest(dep.hadNoFittingSlot(), dep.getDepositAttempts());
                if (!tryAnotherChest && !dep.hotOffloadSlots().isEmpty()) {
                    // 物品在途中变动或容器没映射到该格。只记这批物品，不能把正常箱子记成已满。
                    hotOffload.noMatch(dep.hotOffloadSlots());
                    return;
                }
                if (dep.getChestPos() != null && dep.getChestPos().equals(lastZeroDepositChest)) {
                    consecutiveZeroDepositsOnSameChest++;
                } else {
                    lastZeroDepositChest = dep.getChestPos();
                    consecutiveZeroDepositsOnSameChest = 1;
                }
                if (consecutiveZeroDepositsOnSameChest >= 2) {
                    com.gtnhrts.FailureLog.record(mc, "存仓重复空转", diagnosticContext(),
                            "连续 " + consecutiveZeroDepositsOnSameChest + " 次对 @" + dep.getChestPos()
                                    + " 存仓存入 0 件: " + dep.diagnosticDetail());
                    if (dep.getChestPos() != null) fullDepositChests.add(dep.getChestPos());
                }
                if (offloadForFetchStage >= 0 || tryAnotherChest) {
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
        if (finished instanceof CraftStationAction craft) {
            retainedGrid = craft.canHandOff(mc) ? craft : null;
            openCraftingStationPos = retainedGrid == null ? null : retainedGrid.getStation().pos;
        }
        if (wasLoad) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                if (finished instanceof ProductionLineAction check
                        && (check.checksBeforeDirectLoad() || run.readyForDirectLoad())) {
                    startDirectMachineLoad(run, true, check.getNextTargetHint());
                    return;
                }
                run.finishVisit(jobTick);
                if (run.canReleaseStation()) {
                    markStageCompleted(idx);
                }
            }
        } else if (wasCollect) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.finishVisit(jobTick);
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
                    mpRun.finishVisit(jobTick);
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
            inputReturns.remember(mc, machine.getRun());
        }
        // 完工统一在下一次 tick 收尾，允许对本单余液做无损回存。
    }

    /** 只在未投料时更换不可用的终端，沿用原配方和批数。 */
    private boolean tryAnotherCraftingGrid(Minecraft mc, CraftStationAction craft) {
        if (!craft.canTryAnotherGrid() || activeStepStageIdx < 0) return false;
        var stage = plan.stages.get(activeStepStageIdx);
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        WorldStation fallback = null;
        if (stage.recipe.kind != RecipeStep.Kind.CRAFTING_2X2) {
            for (var candidate : StationRegistry.get().getStationsSortedByDistance(feet)) {
                if (!craft.mayTryGrid(candidate) || dispatch.isOccupied(candidate.pos)
                        || !candidate.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) continue;
                fallback = candidate;
                break;
            }
            if (fallback == null) return false;
        }
        var next = new ProductionPlan.PlannedStage(stage.stageIndex, stage.recipe, fallback, stage.batches,
                stage.expectedOutputCount, stage.consumedInputs, stage.requiredTools, stage.dependsOn);
        GtnhRtsMod.LOG.info("[CraftStation] {}. Using {}", craft.getFailureReason(),
                fallback == null ? "2x2" : fallback.displayName);
        openCraftingStationPos = null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        startStep(craft.retryAt(next),
                activeStepStageIdx, false, false, fallback == null ? null : fallback.pos);
        return true;
    }

    boolean needsToolReplan() { return needsToolReplan; }

    /** 当点击批次已全部获服务端确认后意外丢窗时，通知当前机器步骤标记已确认以衔接重开守恒对账。 */
    boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        return activeStep instanceof MachineProcessAction machine && machine.tryAcceptBeforeWindowLoss(mc);
    }

    // 工具也可能恰好在上一道工序的最后一次合成时损坏。
    private boolean exhaustedBetweenStages(Minecraft mc) {
        Map<ItemKey, Integer> available = null;
        for (var stage : plan.stages) {
            if (completedStages[stage.stageIndex] || !areDependenciesComplete(stage)) continue;
            for (var key : stage.requiredTools) {
                if (!GtCraftTools.reusableSlot(stage.recipe, key)) continue;
                if (available == null) available = reservations.availableStock(mc);
                if (StageSupplies.deficits(available, Collections.emptyMap(), stage).containsKey(key)) return true;
            }
        }
        return false;
    }

    boolean replanForMissingTool(int index, IngredientSpec missing) {
        if (index < 0 || missing == null) return false;
        var stage = plan.stages.get(index);
        for (var key : stage.requiredTools) {
            if (missing.accepts(key) && GtCraftTools.reusableSlot(stage.recipe, key)) {
                needsToolReplan = true;
                return true;
            }
        }
        return false;
    }

    private boolean tryResupplyCraftTool(Minecraft mc, CraftStationAction craft) {
        IngredientSpec missing = craft.missingToolForResupply();
        if (missing == null || activeStepStageIdx < 0) {
            return false;
        }
        // 优先在不中断其他并行运行机器的前提下就地补给：1）从仓储取备用工具；2）用非预留库存原地补做一把同材质工具。
        if (ProductionInventory.freeSlots(mc) > 0) {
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
            for (ItemKey tool : plan.stages.get(activeStepStageIdx).requiredTools) {
                if (!missing.accepts(tool) || isAnyToolLocked(Collections.singletonList(tool))) continue;
                ProductionPlan.PlannedStage replacement = reservations.replacementTool(tool, reservations.availableStock(mc));
                if (replacement == null || (replacement.station != null
                        && !MachineDispatch.isStationRuntimePermitted(replacement.station,
                                InputOverrideHandler.getPlayerFeet(mc.thePlayer)))) continue;
                var needed = StageSupplies.deficits(inventory, replacement.consumedInputs, replacement);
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
        }
        // 仅当既无库存备用工具也无法单步就地补做时，才回退至工具重规划。
        return replanForMissingTool(activeStepStageIdx, missing);
    }

    private void recordCompletedRecipe(String key, String pin) {
        confirmedRecipes.merge(key, pin, (previous, current) ->
                PinnedRecipeSpec.sameSuccessfulRecipe(previous, current) ? current : "");
    }

    // A controller may be the first finished branch, or entirely absent from a kit.
    boolean allStagesFinished() { return completedCount == completedStages.length; }

    void markStageCompleted(int idx) {
        com.gtnhrts.FailureLog.event("完成工序 #" + (idx + 1) + " tick=" + jobTick);
        runningStages.remove(idx);
        if (stickyFetchStageIdx == idx) {
            stickyFetchStageIdx = -1;
        }
        if (idx >= 0 && idx < completedStages.length && !completedStages[idx]) {
            fullDepositChests.clear(); // 新工序需要卸下的物品可能适合刚才放不进的箱子。
            completedStages[idx] = true;
            transfers.progress();
            if (recorder != null) recorder.guard(() -> recorder.completed(idx));
            timing.finish(idx, jobTick);
            completedCount++;
            if (idx > plan.fluidCellBootstrapStageIndex) {
                ProductionPlan.PlannedStage stage = plan.stages.get(idx);
                String pin = PinnedRecipeSpec.encodeSuccessfulChoice(stage.recipe);
                String output = stage.recipe.primaryOutput.canonicalKey();
                recordCompletedRecipe(output, pin);
                if (!output.equals(plan.target.canonicalKey()) && plan.rootTree != null
                        && plan.rootTree.recipe != null && PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, pin)) {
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
        int affordableBatches = run.chancedLocalRetries < 8
                ? queueChancedRetry(run, extraBatches, reservations.availableStock(mc)) : 0;
        if (affordableBatches > 0) {
            GtnhRtsMod.LOG.info("[ParallelJob] Chanced local retry #{}: queuing {} extra batches for {} ({}/{})",
                    run.chancedLocalRetries, affordableBatches, run.stage.recipe.primaryOutput.displayName,
                    run.collectedOutput, run.stage.expectedOutputCount);
            TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                    "[GTNH-RTS] 概率产出未凑齐 (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                            + run.stage.recipe.primaryOutput.displayName + ")，自动原地补投 "
                            + affordableBatches + " 批重试 (#" + run.chancedLocalRetries + ")",
                    "[GTNH-RTS] Chanced output fell short (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                            + run.stage.recipe.primaryOutput.displayName + "); auto-reloading "
                            + affordableBatches + " extra batch(es) (#" + run.chancedLocalRetries + ")"));
            return;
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

    static int queueChancedRetry(ActiveMachineRun run, int wanted, Map<ItemKey, Integer> available) {
        // 沿用投料的向上取整和匹配扣减规则，避免多个替代项重复占用同一份库存。
        int low = 0, high = wanted;
        while (low < high) {
            int trial = low == 0 && high == wanted ? wanted : low + (high - low + 1) / 2;
            var needs = ProductionPlan.scaleStageInputsForBatches(run.stage, trial);
            if (needs.isEmpty()) return 0;
            if (StageSupplies.deficits(available, needs, List.of(), 0).isEmpty()) low = trial;
            else high = trial - 1;
        }
        if (low == 0) return 0;
        var extraInputs = ProductionPlan.scaleStageInputsForBatches(run.stage, low);
        run.recordRetryBatches(low);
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
        return low;
    }

    private void triggerChancedDeficitReplan(ActiveMachineRun run) {
        chancedShortfallOutput = run.stage.recipe.primaryOutput;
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

    private ProductionPlan.PlannedStage findReadyInHandCraftForOpenStation(Minecraft mc, DispatchStock stock) {
        if (openCraftingStationPos == null || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
            return null;
        }
        if (dispatch.isOccupied(openCraftingStationPos)) {
            return null;
        }
        WorldStation openStation = StationRegistry.get().getStationAt(openCraftingStationPos);
        if (openStation != null && openStation.type == StationType.STORAGE) openStation = openStation.craftingView();
        Map<ItemKey, Integer> playerInv = stock.player(mc);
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
            if (hasInputsPhysicallyAvailable(playerInv, s)
                    && (queuePriority.isEmpty() || hasInputsPhysicallyAvailable(stock.available(mc), s))) {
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

    /** 留住原机器及已投的材料。只有实际入包的流体才会让后续投料放行。 */
    private void continueSharedInputSupply(Minecraft mc, ActiveMachineRun run) {
        if (!HeadlessContainerHelper.readyForResupply(mc)) return;
        var supply = run.sharedInputSupply;
        var key = supply.input();
        long carried = FluidGuiHelper.countUnreservedFluidMb(mc, key.getFluidName(),
                reservations.playerReservationsForStage(run.stage));
        int missing = supply.missing(carried);
        if (missing == 0) {
            run.sharedInputSupply = null;
            // 补取期间，本机的常备液可能已让先前投入的实物开始加工。按回访收货，不能当作新开工让出机器。
            int index = run.stage.stageIndex;
            var action = new MachineProcessAction(run, MachineProcessAction.Mode.COLLECT_OR_TOPUP,
                    false, reservations.playerReservationsExcluding(index));
            startStep(action, index, false, true, run.assignedStation.pos);
            return;
        }
        // 一次可跨多个仓储取料，但存量记录与实物长期不一致时不能反复开箱。
        if (consecutiveZeroFetchTicks < 2 && run.canFetchSharedInput(missing)) {
            int index = run.stage.stageIndex;
            Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
            deficits.put(key, missing);
            var fetch = buildBatchFetchFromDeficits(mc, reservations.playerStockForStage(mc, run.stage), deficits, index);
            if (fetch != null) {
                fetch.withNextTargetHint(run.assignedStation.pos);
                GtnhRtsMod.LOG.info("[SharedInput] Fetch {} L {} from {} for {}", missing,
                        key.getFluidName(), fetch.getChestPos(), run.assignedStation.pos);
                startStep(fetch, -1, false, false, fetch.getChestPos());
                return;
            }
        }
        String reason = RtsI18n.zhEn("后续工序还需补取 ", "Still need to fetch for later stages: ")
                + key.displayName + " " + missing + " L";
        stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation), reason,
                RtsI18n.zhEn("检查可取仓储和背包空间后继续", "Check storage access and bag space, then resume."));
        pauseByUser(mc);
        TaskManager.sendChat(EnumChatFormatting.YELLOW + reason);
    }

    private void continueDrainSupply(Minecraft mc, ActiveMachineRun run) {
        DrainResupply supply = run.drainSupply;
        int index = run.stage.stageIndex;
        if (!HeadlessContainerHelper.readyForResupply(mc)) return;
        if (supply.recheck() || (!supply.stalled()
                && supply.hasCompatible(mc, reservations.playerReservationsForStage(run.stage)))) {
            boolean beforeLoad = supply.previous();
            supply.returning();
            run.waitingForCellsVisits = 0;
            run.outputBlockedByInventory = false;
            if (beforeLoad) {
                startDirectMachineLoad(run, true, null);
            } else {
                var protectedItems = reservations.playerReservationsExcluding(index);
                IExecutionStep action = run.isMultiblock()
                        ? new MultiblockProcessAction(run, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, protectedItems)
                        : new MachineProcessAction(run, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, protectedItems);
                startStep(action, index, false, true, supply.port());
            }
            return;
        }
        if (!supply.stalled()) {
            if (ProductionInventory.freeSlots(mc) == 0) {
                offloadForFetchStage = index;
                continueOffloadForFetch(mc);
                return;
            }
            StorageFetchAction fetch = supply.fetch(mc, reservations.reservedSolidItems());
            if (fetch != null) {
                com.gtnhrts.FailureLog.event("补取空容器 @" + fetch.getChestPos() + " -> " + supply.port());
                startStep(fetch.forStage(index), -1, false, false, fetch.getChestPos());
                return;
            }
            // 本次仅尝试把可回收的、非订单用液送回储罐，不为腾空瓶追加销毁动作。
            if (supply.mayRecycle()) {
                var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (tryRecycleCells(mc, feet, true)) return;
                if (RtsConfig.recoverStoredCells
                        && ProductionInventory.freeSlots(mc) >= 2 && tryStoredPartialCell(mc, feet)) return;
            }
        }
        String reason = supply.message();
        stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation), reason,
                RtsI18n.zhEn("补足容器后继续，回原机核对余量", "Supply containers to resume at the original machine."));
        com.gtnhrts.FailureLog.record(mc, "等待排液容器", diagnosticContext(), reason);
        pauseByUser(mc);
        TaskManager.sendChat(EnumChatFormatting.YELLOW + reason);
    }

    private void executeReadyCollect(Minecraft mc, ActiveMachineRun readyToCollect) {
        ProductionPlan.PlannedStage s = readyToCollect.stage;
        int drainSpace = FluidContainers.collectSpace(mc, readyToCollect, reservations);
        if (readyToCollect.outputBlockedByInventory) {
            if (drainSpace != 0 && ProductionInventory.freeSlots(mc) == 0) {
                offloadForFetchStage = s.stageIndex;
                continueOffloadForFetch(mc);
                return;
            }
            readyToCollect.outputBlockedByInventory = false;
        }
        // 满包时可能已拿够订单数量，但模具或最后一炉仍留在这台机器。只回访收尾，不再取料。
        if (readyToCollect.isComplete() && (!readyToCollect.isProductionLineRun()
                || readyToCollect.hasFluidReturns() || !readyToCollect.catalystsLoaded.isEmpty())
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
                && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, s.recipe.primaryOutput)) {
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
        if (drainSpace < 0 && readyToCollect.waitingForCellsVisits > 0
                && tryRecycleCells(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) return;
        Map<ItemKey, Integer> cappedTopUpDeficits = StageSupplies.topUpRequirements(readyToCollect);
        int minFreeForCollect = computeMinFreeSlotsForCollect(
                estimateInputSlotsNeeded(mc, cappedTopUpDeficits, true),
                readyToCollect.catalystsLoaded.size());
        if (readyToCollect.waitingForCellsVisits > 0) {
            minFreeForCollect = Math.max(minFreeForCollect, 6);
        }
        // 若玩家随身已携带可立即装填的流式补料波次且无需再取物，跳过前置卸货直接前往机器倾倒补料
        Map<ItemKey, Integer> collectLiveInv = reservations.playerStockForStage(mc, readyToCollect.stage);
        boolean carryingReadyTopUpWave = readyToCollect.waitingForCellsVisits <= 0
                && hasTopUpPayload(collectLiveInv, readyToCollect);
        if (drainSpace >= 0) minFreeForCollect = drainSpace;
        boolean directDrain = DrainCargo.canCollect(ProductionInventory.freeSlots(mc), drainSpace);
        StorageFetchAction topUpFetch = drainSpace >= 0 ? null : createStorageFetchForCollect(mc, readyToCollect);
        if (carryingReadyTopUpWave && readyToCollect.isMultiblock() && !readyToCollect.isWorkingInWorld(mc)
                && hasSolidPayload(collectLiveInv, readyToCollect) && !readyToCollect.drainSupply.pending()) {
            // Load the carried wave first. Its slots become available to harvest the bus on the same visit.
            topUpFetch = null;
        }
        if (!directDrain && !carryingReadyTopUpWave && topUpFetch == null) {
            StorageDepositAction deposit = createStorageDepositIfNeeded(
                    mc, s, readyToCollect.getRemainingTopUpDeficits(), minFreeForCollect);
            if (deposit != null) {
                if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                    deposit.withNextTargetHint(collectPos);
                }
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            if (drainSpace < 0) topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
        }
        if (topUpFetch != null) {
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                topUpFetch.withNextTargetHint(collectPos);
            }
            startStep(topUpFetch, -1, false, false, topUpFetch.getChestPos());
            return;
        }
        if (readyToCollect.awaitingBusSupply && readyToCollect.hasDirectSolidsToLoad()
                && !hasSolidPayload(collectLiveInv, readyToCollect)) {
            if (capacityBlockedStage == s.stageIndex) {
                offloadForFetchStage = s.stageIndex;
                continueOffloadForFetch(mc);
            } else {
                stopReport = busSupplyReport(readyToCollect);
                com.gtnhrts.FailureLog.record(mc, "合成暂停", diagnosticContext(),
                        TaskReport.join(stopReport.reason(), stopReport.detail()));
                pauseByUser(mc);
            }
            return;
        }
        boolean hasOtherWork = queueHasOtherWork || hasOtherWorkAvailable(mc, readyToCollect.stage.stageIndex);
        BlockPos3 postCollectHint = resolvePostCollectTargetHint(mc, readyToCollect);
        if (readyToCollect.isProductionLineRun()) {
            boolean needsTopUp = !readyToCollect.remainingItemsToLoad.values().stream().allMatch(v -> v <= 0)
                    || !readyToCollect.remainingFluidsToLoad.values().stream().allMatch(v -> v <= 0);
            if (readyToCollect.readyForDirectLoad()) {
                startDirectMachineLoad(readyToCollect, hasOtherWork, postCollectHint);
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
            // 蒸汽机补完这一批就能关窗离开，无需在窗口内再守候 120 tick。
            boolean releaseAfterRefill = readyToCollect.isSteamProcess() && readyToCollect.hasRemainingInputsToLoad();
            MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.COLLECT_OR_TOPUP,
                    hasOtherWork || releaseAfterRefill, prot).withNextTargetHint(postCollectHint);
            startStep(mp, s.stageIndex, false, true, mp.getStation().pos);
        }
    }

    private IdleDispatchGate.State idleState(Minecraft mc, BlockPos3 feet) {
        var machines = new ArrayList<IdleDispatchGate.Machine>(runningStages.size());
        for (var run : runningStages.values()) machines.add(run.idleSignal(mc, jobTick));
        if (lastQueueContext != null) {
            for (var peer : lastQueueContext.machines()) {
                machines.add(new IdleDispatchGate.Machine(peer.stage.stageIndex, peer.observedActiveControllers(),
                        peer.collectedOutput, 0, false, false, peer.isComplete(), peer.outputBlockedByInventory));
            }
        }
        var melts = new ArrayList<IdleDispatchGate.Melt>(activeSmelteryMelts.size());
        for (var melt : activeSmelteryMelts.values())
            melts.add(new IdleDispatchGate.Melt(melt.stage.stageIndex, melt.waveMelting,
                    melt.itemsLoadedTotal, melt.lastObservedTotalLiquid));
        return new IdleDispatchGate.State(HotItemSafetyHelper.scannedInventoryRevision(),
                StationRegistry.get().getStorageRevision(), com.gtnhrts.world.StorageAccessConfig.get().getRevision(),
                feet, openCraftingStationPos, queueHasOtherWork, pauseNewDispatches, otherMachineCount,
                completedCount, idleFinishedRunningTicks >= 40, machines, melts);
    }

    private void dispatchNextAction(Minecraft mc, BlockPos3 feet, Map<Integer, ItemKey> hotSlots) {
        var stock = new DispatchStock();
        int freeSlots = ProductionInventory.freeSlots(mc);
        if (recorder != null) recorder.choice(-1, "RESOURCES", ProductionSnapshot.fields(
                "feet", ProductionSnapshot.pos(feet), "freeSlots", freeSlots,
                "running", List.copyOf(runningStages.keySet()), "concurrencyLimit", MAX_CONCURRENT_MACHINES));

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
        if (hotSlots.isEmpty()) {
            hotOffload.reset();
        } else {
            Map<ItemKey, Integer> hotCheckInv = stock.player(mc);
            boolean criticalHealth = mc.thePlayer.getHealth() <= 6.0F;
            Map<ItemKey, Integer> protectedForTrash = wasteSources.isEmpty()
                    ? Collections.emptyMap() : reservations.protectedIngredients();
            Set<String> disposableCells = wasteSources.isEmpty() ? Collections.emptySet() : recyclableFluidNames(mc, protectedForTrash);
            Set<ItemKey> heldForActiveStage = new HashSet<>();
            // 防护在途中失效或旧订单已经拿着烫手单元时，先卸到安全箱，不能带着它等其余材料。
            ItemKey urgentCarrier = hotSlots.values().stream().filter(HotItemSafetyHelper::isFluidOrCell)
                    .findFirst().orElse(null);
            ItemKey firstHot = urgentCarrier;
            for (ItemKey carriedHot : new LinkedHashSet<>(hotSlots.values())) {
                if (urgentCarrier != null) break;
                ActiveMachineRun hotTopUp = findRunningHotTopUpStage(carriedHot);
                ProductionPlan.PlannedStage hotConsumer = hotTopUp == null
                        ? findReadyHotConsumerStage(mc, feet, carriedHot) : null;
                boolean consumerIsMultiblock = hotConsumer != null
                        && hotConsumer.station != null
                        && hotConsumer.station.type == StationType.GT_MULTIBLOCK;
                boolean allConsumerInputsInInv = hotConsumer != null
                        && hasAllRequiredInputsInInventory(hotCheckInv, hotConsumer);
                boolean reservedByActive = isHotItemReservedByActiveFetchStage(carriedHot);
                // 应急处理同样只允许送往这台机器明确指定的设施。
                var name = HotItemSafetyHelper.extractContainedFluidName(carriedHot);
                String fluid = name == null ? "" : name.toLowerCase(Locale.ROOT);
                var disposal = disposableCells.contains(fluid) ? authorizedWaste(fluid, protectedForTrash) : null;
                HotItemSafetyHelper.AntiScaldDispatchPolicy.Action action =
                        HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                                hotTopUp != null,
                                hotConsumer != null,
                                consumerIsMultiblock,
                                allConsumerInputsInInv,
                                reservedByActive,
                                disposal != null,
                                criticalHealth);
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.TOP_UP_RUNNING_STAGE && hotTopUp != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately topping up hot {} into running {}",
                            carriedHot.displayName, hotTopUp.stage);
                    if (hotTopUp.usesExternalInput() && hotTopUp.pendingInput(false)) {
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
                    if (recorder != null) recorder.selected(hotConsumer.stageIndex, "HOT_CONSUMER");
                    launchPendingStage(mc, hotConsumer, feet);
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.RECYCLE_AT_FLUID_TRASH
                        && disposal != null) {
                    startStep(disposal, -1, false, false, disposal.getTargetPos());
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.HOLD_FOR_ACTIVE_STAGE_FETCH) {
                    heldForActiveStage.add(carriedHot);
                } else if (firstHot == null) {
                    firstHot = carriedHot;
                }
            }
            StorageDepositAction stash = hotOffload.plan(hotSlots, heldForActiveStage,
                    slot -> ProductionHotbar.isReserved(slot)
                            || UnifiedStorageBridge.isKeepUtilityItem(mc.thePlayer.inventory.mainInventory[slot]),
                    () -> findHotItemOffloadChest(mc));
            if (firstHot != null) {
                if (stash != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Offloading hot slots {} to safe chest@{}",
                            stash.hotOffloadSlots(), stash.getChestPos());
                    startStep(stash, -1, false, false, stash.getChestPos());
                    return;
                }
                if (urgentCarrier != null || mc.thePlayer.getHealth() < mc.thePlayer.getMaxHealth() * 0.5F) {
                    failureReason = RtsI18n.zhEn(
                            "防烫保护已暂停生产，无法自动转移 " + firstHot.displayName
                                    + "。请手动移入安全箱或穿上对应防护装备后继续。",
                            "Production stopped for thermal safety. Move " + firstHot.displayName
                                    + " to safe storage or equip suitable protection before resuming.");
                    GtnhRtsMod.LOG.warn("[AntiScald] {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
        }

        // Reuse a settled workbench unless a longer path is ready.
        ProductionPlan.PlannedStage openCraftStage = null;
        if (!pauseNewDispatches && openCraftingStationPos != null) {
            if (retainedGrid == null || !retainedGrid.canHandOff(mc)) {
                retainedGrid = null;
                openCraftingStationPos = null;
            } else {
                openCraftStage = findReadyInHandCraftForOpenStation(mc, stock);
            }
        }

        // 主调度闭环：构建只读快照 -> 纯调度器 IJobScheduler 决策 -> ActionAssembler 翻译并执行工单。
        SnapshotContext snapCtx = buildSchedulingSnapshot(mc, feet, freeSlots, openCraftStage, stock, hotSlots.isEmpty());
        SchedulingSnapshot snapshot = snapCtx.snapshot;
        DispatchIntent intent = scheduler.decide(snapshot);

        String rule = intent != null && intent.trace() != null ? intent.trace().selectedRule() : "";
        boolean isReleaseOutput = ActionAssembler.releasesOutput(intent, snapshot);
        // 只有后续工序需要流体且非释放输出优先时才考虑回笼空单元，不能为凑库存从仓库取出满容器。
        if (!isReleaseOutput && !pauseNewDispatches
                && needsCellRecycling(snapshot.emptyUniversalCells())
                && tryRecycleCells(mc, feet)) {
            return;
        }
        // 若粘性取物工序未能命中 CONTINUE_FETCH 且决策已越过该优先级，清除失效粘性标记
        if (stickyFetchStageIdx >= 0 && !"CONTINUE_FETCH".equals(rule)
                && !isReleaseOutput && !"CELL_BOOTSTRAP".equals(rule)
                && !"REFILL_PRIORITY".equals(rule) && !"CRITICAL_PATH".equals(rule)
                && !"REUSE_OPEN_GRID".equals(rule) && !"NEARBY_COLLECT".equals(rule)) {
            stickyFetchStageIdx = -1;
        }

        ActionAssembler.dispatch(intent, snapshot, recorder, new ActionAssembler.Callbacks() {
            @Override
            public void launchStage(int stageIndex) {
                if (stageIndex >= 0 && stageIndex < plan.stages.size()) {
                    launchPendingStage(mc, plan.stages.get(stageIndex), feet);
                }
            }

            @Override
            public void visitRunningMachine(int stageIndex, boolean releaseOutput) {
                ActiveMachineRun run = runningStages.get(stageIndex);
                if (run == null) return;
                if (releaseOutput) {
                    com.gtnhrts.FailureLog.event("核对机器产物 " + run.shortLabel() + " "
                            + run.controllerSummary() + " tick=" + jobTick);
                }
                executeReadyCollect(mc, run);
            }

            @Override
            public void topUpSmeltery(int stageIndex, BlockPos3 smelteryPos) {
                ActiveSmelteryMelt melt = activeSmelteryMelts.get(stageIndex);
                if (melt != null) {
                    launchParallelSmelteryMelts(mc, melt.stage,
                            smelteryPos != null ? smelteryPos : melt.smelteryPos);
                }
            }

            @Override
            public boolean executePlannedFetch(DispatchIntent.FetchSupplies fetchIntent) {
                if (snapCtx.rawChestSnap == null || !snapCtx.rawChestSnap.containsKey(fetchIntent.storagePos())
                        || fetchIntent.itemsToTake().isEmpty()) {
                    return false;
                }
                // Revalidate the solver's proposed quantities against this tick's real stacks, including
                // delayed OR-Tools results. The standard fetch path handles an empty or stale proposal.
                var available = snapshot.storageSnapshots().get(fetchIntent.storagePos());
                if (available == null || fetchIntent.prepareAhead() && !snapshot.allowPrepareAhead()) return false;
                int slots = ProductionInventory.freeSlots(mc) - (fetchIntent.prepareAhead()
                        ? SupplyBatchPlanner.MIN_SPARE_SLOTS_AFTER_PREPARE_AHEAD
                        : FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH);
                Map<ItemKey, Integer> safe = new LinkedHashMap<>();
                for (var entry : fetchIntent.itemsToTake().entrySet()) {
                    var key = entry.getKey();
                    var fit = snapshot.bagSpace().get(key);
                    if (fit == null || slots < 0 || StorageCapacity.countMatching(queuePriority, key) > 0) continue;
                    int take = fit.fit(Math.min(entry.getValue(), StorageCapacity.countMatching(available, key)), slots);
                    if (take <= 0) continue;
                    safe.put(key, take);
                    slots -= fit.slots(take);
                }
                if (safe.isEmpty()) return false;
                fetchIntent = new DispatchIntent.FetchSupplies(fetchIntent.storagePos(), safe, fetchIntent.primaryStageIndex(),
                        fetchIntent.prepareAhead(), fetchIntent.nextTargetHint(), fetchIntent.trace());
                Map<ItemKey, Integer> localChestReserve = FluidContainerReservationPolicy
                        .computeLocalChestSolidReservations(
                                snapCtx.rawChestSnap, fetchIntent.storagePos(), snapCtx.globalSolidReserve);
                StorageFetchAction fetchStep = ActionAssembler.assembleFetch(fetchIntent, localChestReserve);
                if (fetchStep == null) return false;
                GtnhRtsMod.LOG.info("[Scheduler] Planned {} fetch @{} (stage #{}): {}",
                        fetchIntent.prepareAhead() ? "prepare-ahead" : "multi-chest",
                        fetchIntent.storagePos(), fetchIntent.primaryStageIndex() + 1, fetchIntent.itemsToTake());
                startStep(fetchStep, fetchIntent.primaryStageIndex(), false, false, fetchIntent.storagePos());
                return true;
            }

            @Override
            public void executeDeposit(StorageDepositAction deposit) {
                if (snapCtx.previewDeposit != null && deposit != null
                        && Objects.equals(snapCtx.previewDeposit.getChestPos(), deposit.getChestPos())) {
                    startStep(snapCtx.previewDeposit, -1, false, false, snapCtx.previewDeposit.getChestPos());
                    return;
                }
                // A stale solver decision must never bypass the live deposit protections.
                yieldedDispatch = true;
            }

            @Override
            public void recycleCells() {
                tryRecycleCells(mc, feet);
            }

            @Override
            public void onWaitIdle(DispatchIntent.WaitIdle wait) {
                // Unsampled peer occupancy, power and live protection must still be retried each tick.
                if (hotSlots.isEmpty() && waitingForProtection == null && powerWait == null
                        && !dispatch.waitingForPeer && wait.wakeUpJobTick() > jobTick + 1) {
                    long wake = dispatch.nextRetry(wait.wakeUpJobTick());
                    for (var supply : supplyWaits.values()) wake = Math.min(wake, supply.until());
                    idleGate.waitUntil(jobTick, wake, idleState(mc, feet));
                }
                if (wait.standbyPos() != null) {
                    highlightedTarget = wait.standbyPos();
                } else if (!activeSmelteryMelts.isEmpty()) {
                    highlightedTarget = activeSmelteryMelts.values().iterator().next().smelteryPos;
                } else {
                    highlightedTarget = null;
                }
            }

            @Override
            public void abortBlocked(String reason) {
                failureReason = reason != null && !reason.isEmpty() ? reason : "调度器判定当前订单阻塞无法继续";
                state = State.FAILED;
            }
        });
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
                int outstanding = meltIngots.outstanding(s, req.getKey(), perBatch * remainingBatches);
                if (outstanding > 0) combinedNeed.merge(req.getKey(), outstanding, Integer::sum);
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
        var deficits = StageSupplies.deficits(playerInv, combinedNeed, List.of(), 0);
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
                        .withIngotReceipts(meltIngots)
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

            boolean retrieveCastEnd = (alreadyPoured + sliceBatches) >= boundCs.batches;
            GtnhRtsMod.LOG.info("[SmelteryCast] Streaming {} batch(es) of {} ({}/{}) to free Smeltery@{} tank capacity",
                    sliceBatches, boundCs.recipe.primaryOutput.displayName,
                    alreadyPoured + sliceBatches, boundCs.batches, smelteryPos);
            TinkersSmelteryAction castAct =
                    TinkersSmelteryAction.createStreamingCastSlice(
                                    boundCs, sliceBatches, retrieveCastEnd)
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
        return new ProductionPlan.PlannedStage(
                stage.stageIndex, stage.recipe, newStation, stage.batches,
                stage.expectedOutputCount, stage.consumedInputs, stage.requiredTools, stage.dependsOn);
    }

    private static boolean exceedsSingleblockLoadCapacity(ProductionPlan.PlannedStage stage, WorldStation assigned) {
        if (stage == null) return false;
        // The Slice'N'Splice accepts just one item per ingredient slot, including repeated keys.
        if (stage.batches > 1 && com.gtnhrts.world.EnderIoMachine.SLICE.id.equals(stage.recipe.machineId)) return true;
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
        if (getRunningMachineCount() + otherMachineCount + 1 < MAX_CONCURRENT_MACHINES) {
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

    private boolean depositForCover(Minecraft mc) {
        int index = coverVisit.action() instanceof StorageFetchAction fetch ? fetch.getRequestingStage() : coverVisit.stage();
        var stage = index >= 0 && index < plan.stages.size() ? plan.stages.get(index) : null;
        var deposit = selectStorageDeposit(mc, stage, reservations.protectedIngredients(), 1, false).action();
        if (deposit == null) return false;
        startStep(deposit.forCoverSpace().withNextTargetHint(coverVisit.target()), -1, false, false, deposit.getChestPos());
        return true;
    }

    private void offloadAndResume(Minecraft mc, IExecutionStep next, WorldStation station) {
        stepToResume = new SuspendedStep(next, activeStepStageIdx, station);
        offloadForFetchStage = activeStepStageIdx;
        activeStep = null;
        activeStepStageIdx = -1;
        highlightedTarget = null;
        continueOffloadForFetch(mc);
    }

    private void reportStoredOutput(BlockPos3 pos, int count) {
        WorldStation station = StationRegistry.get().getStationAt(pos);
        String name = station == null || station.displayName == null || station.displayName.isBlank()
                ? RtsI18n.zhEn("仓储", "Storage") : station.displayName;
        String destination = StationRegistry.AE2_WIRELESS_POS.equals(pos)
                ? RtsI18n.zhEn("AE2 无线终端", "AE2 wireless terminal") : name + " " + pos;
        storedOutputs.merge(destination, (long) count, Long::sum);
        String product = plan.target.displayName + " ×" + count;
        TaskManager.sendChat(RtsI18n.zhEn("背包腾位，" + product + " 已存入" + destination,
                "Made room by storing " + product + " in " + destination));
    }

    private void continueOffloadForFetch(Minecraft mc) {
        if (offloadForFetchStage >= 0 && offloadForFetchStage < plan.stages.size()) {
            ProductionPlan.PlannedStage stage = plan.stages.get(offloadForFetchStage);
            ActiveMachineRun run = runningStages.get(offloadForFetchStage);
            Map<ItemKey, Integer> keep = run == null ? stage.consumedInputs : run.getRemainingTopUpDeficits();
            int available = ProductionInventory.freeSlots(mc, isWaterFill(stage));
            int minimum = run != null && run.drainSupply.pending() ? available + 1 : Math.max(4, available + 1);
            var choice = prepareStorageDeposit(mc, stage, keep, minimum);
            StorageDepositAction deposit = choice.action();
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            pauseForFetchSpace(mc, choice.reason());
            return;
        }
        pauseForFetchSpace(mc, RtsI18n.zhEn("未找到需要腾位的工序", "No matching stage to offload for"));
    }

    private void pauseForFetchSpace(Minecraft mc, String cause) {
        String reason = TaskReport.join(RtsI18n.zhEn("背包空间不足，无法继续取料",
                "Not enough inventory space to fetch inputs"), cause);
        stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                TaskReport.join(RtsI18n.zhEn("取料", "Fetching"), JobReports.stage(plan, offloadForFetchStage, null)),
                reason, RtsI18n.zhEn("背包空位 ", "Free slots ") + ProductionInventory.freeSlots(mc));
        com.gtnhrts.FailureLog.record(mc, "合成暂停", diagnosticContext(), TaskReport.join(reason, stopReport.detail()));
        pauseByUser(mc);
        TaskManager.sendChat(EnumChatFormatting.YELLOW + reason + RtsI18n.zhEn(
                "。已保留进度，请腾出空间后继续。", ". Progress saved. Free inventory space and resume."));
    }

    private void launchPendingStage(Minecraft mc, ProductionPlan.PlannedStage readyToStart, BlockPos3 feet) {
        if (readyToStart.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                && readyToStart.station != null) {
            // 将熔化工序精准路由至其下游浇铸站点所绑定的同一座冶炼炉
            BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, readyToStart);
            launchParallelSmelteryMelts(mc, readyToStart, targetSmeltery != null ? targetSmeltery : readyToStart.station.pos);
            return;
        }
        // 机器可能已被调度到另一种兼容站点。取料前确定实际站点，燃料、维护工具与端口都以它为准。
        WorldStation liveStation = findFreeCompatibleStation(readyToStart, feet);
        if (readyToStart.recipe.isMachineRecipe() && liveStation == null) {
            // 原机器被占用且找不到兼容的空闲机器时，等下一轮再试。
            if (readyToStart.station != null && (dispatch.isOccupied(readyToStart.station.pos)
                    || dispatch.waitingForPeer && readyToStart.recipe.isMachineRecipe())) {
                return;
            }
            // 玩家可能在规划完成后调整了机器黑名单或白名单。
            if (readyToStart.station != null && !MachineDispatch.isStationRuntimePermitted(readyToStart.station, feet)) {
                failureReason = RtsI18n.zhEn(
                        "目标设备已被拉黑或受保护，没有可用替代机器 · ",
                        "No available replacement for blacklisted or protected device · ")
                        + readyToStart.station.displayName + " @" + readyToStart.station.pos;
                state = State.FAILED;
                return;
            }
            if (readyToStart.station != null && dispatch.routeFailed(readyToStart, readyToStart.station.pos)) {
                failureReason = "工作站无法到达，且没有可用替代机器 @" + readyToStart.station.pos;
                state = State.FAILED;
                return;
            }
            failureReason = "开工前已无兼容的空闲机器，请重新核对设备和端口";
            state = State.FAILED;
            return;
        }
        if (readyToStart.station != null && liveStation == null) {
            if (stickyFetchStageIdx == readyToStart.stageIndex) stickyFetchStageIdx = -1;
            return;
        }
        readyToStart = rebindStageStation(readyToStart, liveStation);

        int neededFetchSlots = estimateInputSlotsNeeded(
                mc, readyToStart.consumedInputs, readyToStart.recipe.isMachineRecipe());
        int minFree = computeMinFreeSlotsForPendingStage(readyToStart, neededFetchSlots);
        // 若玩家随身已集齐首波可流式启动的机器输入且本轮无需再取物，跳过多余卸货直接前往机器装填
        Map<ItemKey, Integer> pendingLiveInv = reservations.playerStockForStage(mc, readyToStart);
        int pendingFreeSlots = ProductionInventory.freeSlots(mc);
        boolean carryingReadyInitialWave = canStreamCarriedWaveNow(mc, pendingLiveInv, readyToStart, null);
        StorageFetchAction fetch = createStorageFetchIfNeeded(mc, readyToStart);
        boolean readyToCraft = fetch == null && readyToStart.recipe.isCraftingRecipe()
                && readyToStart.recipe.extraOutputs.isEmpty() && ProductionPlanner.bucketSlotsPerBatch(readyToStart.recipe) == 0
                && hasAllRequiredInputsInInventory(pendingLiveInv, readyToStart)
                && hasSpaceForCraftOutput(mc, readyToStart, pendingFreeSlots);
        if ((!readyToCraft && !carryingReadyInitialWave && fetch == null) || bucketSlotGrowth(readyToStart) > 0) {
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
        Map<ItemKey, Integer> postFetchLiveInv = reservations.playerStockForStage(mc, readyToStart);
        int postFetchFreeSlots = ProductionInventory.freeSlots(mc);
        boolean readyWithCarriedInputs = readyToStart.recipe.isMachineRecipe()
                ? canStreamCarriedWaveNow(mc, postFetchLiveInv, readyToStart, null)
                : hasAllRequiredInputsInInventory(postFetchLiveInv, readyToStart);
        int bucketGrowth = bucketSlotGrowth(readyToStart);
        int requiredBucketFreeSlots = requiredFreeSlotsForBucketGrowth(readyToStart);
        if (bucketGrowth > 0 && (postFetchFreeSlots < requiredBucketFreeSlots
                || !surplusBucketSlots(mc, readyToStart, readyToStart.consumedInputs).isEmpty())) {
            if (jobTick - lastDepositZeroTick < 100L) return;
            com.gtnhrts.FailureLog.record(mc, "合成暂停", diagnosticContext(),
                    "桶没有足够的摆放空间 need=" + bucketGrowth + " freeAfterFetch=" + postFetchFreeSlots);
            stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                    TaskReport.stage(readyToStart, plan.stages.size(), readyToStart.station),
                    RtsI18n.zhEn("背包空间不足或有多余的桶", "Insufficient inventory space or extra buckets"),
                    RtsI18n.zhEn("桶增加占位 ", "Additional bucket slots ") + bucketGrowth
                            + RtsI18n.zhEn(" · 当前空位 ", " · Free ") + postFetchFreeSlots);
            pauseByUser(mc);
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
                String detail = fetchSkipDetail(readyToStart.stageIndex);
                if (detail.isEmpty()) detail = RtsI18n.zhEn("没有可读取的匹配库存", "No readable matching stock");
                failureReason = RtsI18n.zhEn("无法从附近存储容器提取工序所需原料", "Could not fetch required inputs")
                        + " · " + detail + " · " + readyToStart;
                stopReport = TaskReport.problem(TaskReport.State.HELD, JobReports.target(plan),
                        TaskReport.stage(readyToStart, plan.stages.size(), readyToStart.station),
                        RtsI18n.zhEn("未能从可读仓储取齐原料", "Could not fetch all inputs from readable storage"), detail);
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
            bindPorts(mc, run, feet);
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
            // 只在上一道工序清空合成格并确认完成后交接，不能在 startStep 前预登记新窗口。
            if (reuseOpen) craft.continueWindow(mc, retainedGrid);
            else closeOpenCraftingStationIfAny(mc);
            startStep(craft, readyToStart.stageIndex, false, false,
                    craft.getStation() != null ? craft.getStation().pos : null);
            return;
        }

        WorldStation assigned = liveStation;
        if (assigned != null && (!readyToStart.recipe.supplied().isEmpty() || assigned.setup.circuit() >= 0)) {
            if (checkedStage != readyToStart.stageIndex || checkedSupply == null || !checkedSupply.pos.equals(assigned.pos)
                    || !checkedSupply.setup.equals(assigned.setup) || jobTick - checkedAt > 20) {
                startStep(new StandingSupplyCheck(assigned, readyToStart.recipe), readyToStart.stageIndex, false, false, assigned.pos);
                return;
            }
            checkedSupply = null;
            checkedStage = -1;
        }
        BlockPos3 postMachineHint = peekNextReadyPendingStationPos(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        if (postMachineHint == null) {
            postMachineHint = postStageHint;
        }
        // 模式 1（单机显式 I/O 代理产线）：若分配的机器绑定了显式代理产线，
        // 始终通过其 INPUT_PORT / OUTPUT_PORT 配合客户端 VirtualMachineShadow 进行路由。
        ProductionLine singleProxy = assigned != null && assigned.type != StationType.ENDER_IO
                ? ProductionLineStore.get().findSingleMachineProxy(assigned.pos)
                : null;
        if (singleProxy != null) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            run.boundLine = singleProxy;
            bindPorts(mc, run, feet);
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching SINGLE_MACHINE_PROXY '{}' on {}@{}: {}",
                    singleProxy.name, assigned.displayName, assigned.pos, readyToStart);
            if (run.usesExternalInput()) {
                ProductionLineAction pla =
                        new ProductionLineAction(
                                run, singleProxy, ProductionLineAction.Mode.LOAD_ONLY)
                                .withNextTargetHint(postMachineHint);
                startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            } else {
                // 单边外置出料口：进料直连机器，收货走绑定出料箱。
                reserveSiblingFluids(run);
                startDirectMachineLoad(run, true, postMachineHint);
            }
            return;
        }
        // 焦炉内可能已有焦油。能否装满桶要看现场液位，不能仅凭订单尾数拒绝开工。
        boolean isMultiblock = assigned != null && assigned.type == StationType.GT_MULTIBLOCK;
        boolean producesHotUnprotected = !HotItemSafetyHelper.isPlayerProtectedAgainst(
                mc.thePlayer, readyToStart.recipe.primaryOutput);
        int estTicksOnAssigned = assigned != null
                ? WorldStation.estimateDurationTicksOn(assigned, readyToStart.recipe, readyToStart.batches)
                : readyToStart.estimatedDurationTicks();
        boolean isChanced = readyToStart.recipe.outputChance < 10000;
        // 若因不可堆叠流体桶槽位封顶导致当前随身仅携带部分波次原料，强制视同超出单次装填容量（走 LOAD_ONLY 立即返程续取下一波）
        boolean partialStreamingWave = !hasAllRequiredInputsInInventory(
                postFetchLiveInv, readyToStart);
        boolean exceedsSingleLoad = exceedsSingleblockLoadCapacity(readyToStart, assigned) || partialStreamingWave;
        double nearestAltDist = findNearestParallelizableWorkDist(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        boolean hasAltWork = Double.isFinite(nearestAltDist);
        boolean runAsync = queueHasOtherWork || hasAltWork || TravelAwareDispatchPolicy.shouldRunAsync(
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
            bindPorts(mc, run, feet);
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
            bindPorts(mc, run, feet);
            Map<ItemKey, Integer> prot = reservations.playerReservationsExcluding(readyToStart.stageIndex);
            MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.FULL, false, prot)
                    .withNextTargetHint(postStageHint);
            startStep(mp, readyToStart.stageIndex, false, false, mp.getStation().pos);
        }
    }

    private void bindPorts(Minecraft mc, ActiveMachineRun run, BlockPos3 feet) {
        var stations = run.isMultiblock() ? StationRegistry.get().getAllDiscoveredSortedByDistance(feet)
                : Collections.<WorldStation>emptyList();
        dispatch.bindPorts(run, mc.theWorld, stations);
    }

    private void reserveSiblingFluids(ActiveMachineRun run) {
        run.sharedFluidDemand.clear();
        run.sharedFluidDemandMb.clear();
        if (run.remainingFluidsToLoad.isEmpty()) return;
        for (var key : run.remainingFluidsToLoad.keySet()) {
            int other = queueDemand.getOrDefault(key,0);
            if (other <= 0) continue;
            String name = key.getFluidName().toLowerCase(Locale.ROOT);
            run.sharedFluidDemand.add(name);
            run.sharedFluidDemandMb.put(name,other);
        }
        for (var stage : plan.stages) {
            if (stage.stageIndex == run.stage.stageIndex || completedStages[stage.stageIndex]) continue;
            var active = runningStages.get(stage.stageIndex);
            var remaining = active == null ? stage.consumedInputs : active.remainingFluidsToLoad;
            for (var key : run.remainingFluidsToLoad.keySet()) {
                int otherNeed = remaining.getOrDefault(key, 0);
                if (otherNeed > 0) {
                    String fn = key.getFluidName().toLowerCase(Locale.ROOT);
                    run.sharedFluidDemand.add(fn);
                    run.sharedFluidDemandMb.merge(fn, otherNeed,
                        (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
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
        boolean protectedItem = HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, hotKey);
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
            if (!protectedItem && !hasAllNonHotInputsInInventory(playerInv, s)) {
                continue;
            }
            if (best == null || HotItemSafetyHelper.isVacuumFreezerStage(s)) {
                best = s;
                if (HotItemSafetyHelper.isVacuumFreezerStage(s)) break;
            }
        }
        return best;
    }

    enum Scope { TOTAL, PLAYER, FETCH, FIRST_BATCH }

    /** 每个校验点使用同一批实物和耐久，只在取料、首批开机时限制本趟携带量。 */
    Map<ItemKey, Integer> requirements(ProductionPlan.PlannedStage stage, Scope scope) {
        Map<ItemKey, Integer> required = new LinkedHashMap<>();
        for (var entry : stage.consumedInputs.entrySet()) {
            ItemKey key = entry.getKey();
            Integer raw = entry.getValue();
            if (key == null || raw == null || raw <= 0 || scope != Scope.TOTAL && key.isSmelteryFluid()) continue;
            int need = computeNetRequiredAmountAfterStandingTank(stage, key, raw);
            if (scope == Scope.FETCH) need = FluidContainers.waterCarryRequirement(stage, key, need, null);
            if (scope == Scope.FIRST_BATCH) {
                int batch = 1 + (raw - 1) / Math.max(1, stage.batches);
                // 常备槽优先抵扣首批，不能先扣整单再要求携带完整首批。
                need = Math.max(0, batch - (raw - need));
            }
            if (need > 0) required.put(key, need);
        }
        return required;
    }

    private boolean hasAllRequiredInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        return s == null || StageSupplies.deficits(playerInv, requirements(s, Scope.PLAYER), s).isEmpty();
    }

    /** 跨箱取料时避免将当前工序的热锭反复卸回箱子。 */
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

    private boolean hasAllNonHotInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        return StageSupplies.deficits(playerInv, requirements(s, Scope.PLAYER), s).keySet()
                .stream().allMatch(HotItemSafetyHelper::isHotKey);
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
            var needed = requirements(consumer, Scope.PLAYER);
            var missingNonHot = StageSupplies.deficits(playerInv, needed, consumer);
            var missingOverall = StageSupplies.deficits(totalAvail, needed, consumer);
            missingNonHot.entrySet().removeIf(entry -> HotItemSafetyHelper.isHotKey(entry.getKey())
                    || entry.getValue() <= missingOverall.getOrDefault(entry.getKey(), 0));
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

    /** 取出高温产物前也要检查去向，此时物品还不在背包里。 */
    private BlockPos3 findHotItemOffloadChest(Minecraft mc) {
        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 bestChest = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            if (!com.gtnhrts.world.StorageAccessConfig.get().isStorageWritable(s.pos, null)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!StationRegistry.get().acceptsTerminalDeposit(s.pos, feet)) continue;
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
        return bestChest;
    }

    private void monitorSuspendedMachines(Minecraft mc) {
        if (userPaused || !furnaceSuspended) return;
        if (runningStages.isEmpty()) {
            resumeFromPause();
            return;
        }
        // 每 10 tick 读取已同步的机器状态，不打开容器，不锁定玩家输入。
        if ((jobTick % 10L) != 0L) return;
        boolean anyStillWorking = false;
        boolean visitDue = false;
        DispatchStock stock = null;
        long maxRemTicks = 0L;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r == null) continue;
            boolean working = r.isWorkingInWorld(mc) || r.isProductionLineRun();
            anyStillWorking |= working || r.steamStopPending(jobTick);
            if (working && r.solidRefillDue(jobTick) && !pauseNewDispatches && !cellBootstrapPending()) {
                if (stock == null) stock = new DispatchStock();
                visitDue |= hasTopUpPayload(stock.available(mc), r);
            }
            if (!r.chancedShortfall && (r.furnaceWaveDue(jobTick)
                    || (r.isSteamProcess() || !working && r.sawActive) && r.isReadyForVisit(mc, jobTick))) visitDue = true;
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
        // A stopped furnace can be ready to refill while a sibling is still burning.
        if (visitDue || FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                userPaused, furnaceSuspended, anyStillWorking, maxRemTicks, furnaceOvertimeSuspendedTicks)) {
            boolean steam = isSteamSuspended();
            resumeFromPause();
            // 自动收货后补投的下一批可以重新挂起。玩家手动恢复仍保留完整的控制宽限期。
            if (steam && visitDue) postResumeGraceTicks = 0;
            String msg = RtsI18n.zhEn("已自动继续，正在核对并收取产物", "Resuming to check and collect output");
            try {
                if (mc != null && mc.thePlayer != null) {
                    mc.thePlayer.playSound("random.orb", 0.55F, 1.25F);
                }
            } catch (Throwable ignored) {}
            MuoniumIslandBridge.publishNotice(
                    steam ? RtsI18n.zhEn("蒸汽加工继续", "Steam Processing Resumed")
                            : RtsI18n.zhEn("烧制继续", "Smelting Resumed"),
                    msg,
                    "ok");
            Builder3DHud.postGlobalToast(msg);
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
            GtnhRtsMod.LOG.info("[ParallelJob] Auto-resumed suspended machine run(s) (anyStillWorking={}, maxRemTicks={}, overtimeTicks={})",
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
        if (stage.station == null || !stage.recipe.isMachineRecipe()
                || !FluidContainers.stageConsumesFluid(stage)) return null;
        return dispatch.planGroup(stage, findFreeCompatibleStation(stage, feet), feet);
    }

    private void startDirectMachineLoad(ActiveMachineRun run, boolean hasOtherWork, BlockPos3 hint) {
        int index = run.stage.stageIndex;
        if (run.needsOutputCheckBeforeDirectLoad()) {
            ProductionLineAction check = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.CHECK_OUTPUTS)
                    .withNextTargetHint(hint);
            startStep(check, index, true, false, check.getCurrentHighlightPos());
            return;
        }
        Map<ItemKey, Integer> protectedItems = reservations.playerReservationsExcluding(index);
        if (run.isMultiblock()) {
            MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY, protectedItems);
            startStep(mb, index, true, false, mb.getCurrentHighlightPos());
        } else {
            MachineProcessAction machine = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY,
                    hasOtherWork, protectedItems).withNextTargetHint(hint);
            startStep(machine, index, true, false, machine.getStation().pos);
        }
    }

    private void startStep(IExecutionStep step, int stageIdx, boolean isLoad, boolean isCollect, BlockPos3 highlight) {
        idleGate.clear();
        if (step instanceof TinkersSmelteryAction cast && stageIdx >= 0 && cast.getCastFluidName() != null)
            cast.reserveOtherWork(dispatch.reservedRunPorts(), reservations.playerReservationsExcluding(stageIdx));
        if (step instanceof ProductionLineAction line && stageIdx >= 0)
            line.withReservations(reservations.playerReservationsExcluding(stageIdx));
        if (step instanceof StorageFetchAction fetch) {
            BlockPos3 cpos = fetch.getChestPos();
            if (fetch.hasFluidRequest()) {
                int stage = fetch.getRequestingStage();
                fetch.withPlayerReservations(reservations.playerReservationsForStage(
                        stage >= 0 && stage < plan.stages.size() ? plan.stages.get(stage) : null));
            }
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
            if (!reusing) closeOpenCraftingStationIfAny(Minecraft.getMinecraft());
            else {
                retainedGrid = null;
                openCraftingStationPos = null;
            }
        }
        cellsBeforeOutput = stageIdx >= 0 && step instanceof IExecutionStep.FluidCollector
                && (plan.stages.get(stageIdx).recipe.producesFluid()
                        || FluidContainers.stageConsumesFluid(plan.stages.get(stageIdx)))
                ? filledCellCounts(Minecraft.getMinecraft()) : null;
        stepStartedAt = jobTick;
        loggedStuckDepositForCurrentStep = false;
        if (step instanceof MachineProcessAction machine)
            machine.withInputLoans(orderReturns.inputs, () -> dispatch.spare(machine.getRun()), reservations::protectedIngredients);
        orderReturns.begin(step, plan, stageIdx);
        if (step instanceof StorageFetchAction fetch) meltIngots.watch(fetch);
        beforeTransfer = null;
        if (step instanceof StorageDepositAction deposit) {
            deposit.trackOrderOutput(plan.target);
            deposit.protectDrainSlots(client -> reservations.drainSlots(client, null));
            deposit.protectBorrowedTools(orderReturns::protects);
            deposit.protectLoadingInputs(reservations.loadingInputs(stickyFetchStageIdx, offloadForFetchStage));
        }
        this.activeStep = step;
        cursorInterruptions = 0;
        if (step instanceof IExecutionStep.FluidCollector collector) {
            ActiveMachineRun run = collector.getRun();
            reserveSiblingFluids(run);
            run.orderTarget = plan.target;
            run.checkingOldOutputs = !isCollect && !run.loadedOnce && run.boundLine == null;
        }
        this.activeStepStageIdx = stageIdx;
        timing.begin(step instanceof StorageFetchAction fetch ? fetch.getRequestingStage() : stageIdx, jobTick);
        this.activeStepIsLoad = isLoad;
        this.activeStepIsCollect = isCollect;
        this.highlightedTarget = highlight;
        String extra = step instanceof StorageDepositAction dep
                ? " 模式=" + dep.depositModeLabel()
                        + (dep.getDepositContext().isEmpty() ? "" : " " + dep.getDepositContext())
                : "";
        com.gtnhrts.FailureLog.event("开始 " + stepContext() + extra + " tick=" + jobTick);
        if (recorder != null) recorder.guard(() -> recorder.startAction(step.getClass().getSimpleName(),
                step instanceof StorageFetchAction fetch ? fetch.getRequestingStage() : stageIdx,
                highlight, isLoad, isCollect, Minecraft.getMinecraft()));
    }

    private void closeOpenCraftingStationIfAny(Minecraft mc) {
        var previous = retainedGrid;
        retainedGrid = null;
        openCraftingStationPos = null;
        if (previous != null && previous.canHandOff(mc)) HeadlessContainerHelper.closeServerContainerSafely(mc);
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
        Map<ItemKey, Integer> consumed = new LinkedHashMap<>(current.consumedInputs);
        consumed.keySet().removeIf(key -> key == null || key.isSmelteryFluid());
        ProductionQueue.deductBaseResources(projected, consumed);
        ProductionQueue.reserveToolUses(projected, List.of(current));

        // 概率产物等待实际收货，不能据此保持占用工作台。
        if (current.recipe.outputChance < 10000) return projected;
        if (current.recipe.primaryOutput != null
                && !current.recipe.primaryOutput.isFluid()
                && !current.recipe.primaryOutput.isSmelteryFluid()
                && current.expectedOutputCount > 0) {
            int produced = current.recipe.isCraftingRecipe()
                    ? (int) Math.min(Integer.MAX_VALUE, (long) current.recipe.primaryOutputCount * current.batches)
                    : current.expectedOutputCount;
            projected.merge(current.recipe.primaryOutput, produced, StageSupplies::add);
        }
        for (RecipeStep.ItemAmount ex : current.actualExtraOutputs()) {
            if (ex != null && ex.item != null && ex.count > 0
                    && !ex.item.isFluid() && !ex.item.isSmelteryFluid()) {
                projected.merge(ex.item, ex.count, StageSupplies::add);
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
            if (StageSupplies.deficits(projectedInv, next.consumedInputs, next).isEmpty()) return true;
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

    /** Shared only within this dispatch decision. Executing a transfer always rechecks live stock. */
    private final class DispatchStock {
        private Map<ItemKey, Integer> available, player;

        Map<ItemKey, Integer> player(Minecraft mc) {
            if (player == null) player = reservations.playerStock(mc);
            return player;
        }

        Map<ItemKey, Integer> available(Minecraft mc) {
            if (available == null) available = reservations.availableStock(mc);
            return available;
        }
    }

    record ReadyVisit(ActiveMachineRun run, long refillTicks, boolean release) {
        boolean refillBefore(PendingWork pending, long tick) {
            if (refillTicks <= 0) return false;
            if (pending == null) return true;
            // An operating machine can wait for another ready machine to be switched on.
            if (run.observedActiveControllers() > 0 && !run.refillWaveDue(tick)
                    && pending.machinePriority != null && pending.machinePriority.canLoadNow()) return false;
            return refillTicks >= pending.criticalTicks();
        }
    }

    private record RunningSnapshotResult(
            List<SchedulingSnapshot.RunningMachineView> views,
            boolean hasReleaseOutput,
            boolean hasAnyReadyVisit,
            long minTicksUntilMachineDue
    ) {}

    /** 采集所有运行中机器的只读调度视图（供 {@link IJobScheduler} 决策，零副作用）。 */
    private RunningSnapshotResult collectRunningMachineViews(Minecraft mc, BlockPos3 feet, DispatchStock stock) {
        boolean ufcPending = cellBootstrapPending();
        Map<ItemKey, Integer> reserved = null;
        Map<ItemKey, FluidContainers.DrainSupply> drainCounts = new HashMap<>();
        boolean forceUnblockIdle = idleFinishedRunningTicks >= 40;
        List<SchedulingSnapshot.RunningMachineView> views = new ArrayList<>(runningStages.size());
        boolean hasReleaseOutput = false;
        boolean hasAnyReadyVisit = false;
        long minTicksUntilMachineDue = Long.MAX_VALUE;

        for (ActiveMachineRun run : runningStages.values()) {
            long ticksToDue = run.ticksToOutputCheck(jobTick);
            long effectiveWait = ticksToDue >= 0 ? ticksToDue : run.estimateRemainingTicks(jobTick);
            if (effectiveWait < minTicksUntilMachineDue) {
                minTicksUntilMachineDue = effectiveWait;
            }
            long nextDueTick = jobTick + Math.max(0L, effectiveWait);
            long estFinishTick = jobTick + run.estimateRemainingTicks(jobTick);
            BlockPos3 collectPos = resolveCollectTargetPos(run);
            boolean needsTopUp = run.hasRemainingInputsToLoad();

            if (run.chancedShortfall) {
                views.add(new SchedulingSnapshot.RunningMachineView(
                        run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                        true, run.isComplete(), false, false, false, run.willSaturateOutputSlot(),
                        false, false, run.observedActiveControllers(),
                        nextDueTick, estFinishTick, 0L, false, needsTopUp, run.collectedOutput, Double.MAX_VALUE));
                continue;
            }
            if (!run.isReadyForVisit(mc, jobTick)
                    && (ufcPending || pauseNewDispatches || !run.solidRefillDue(jobTick) || run.steamStopPending(jobTick)
                        || !hasTopUpPayload(stock.available(mc), run))) {
                if (recorder != null) recorder.choice(run.stage.stageIndex, "VISIT_NOT_DUE", null);
                views.add(new SchedulingSnapshot.RunningMachineView(
                        run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                        true, run.isComplete(), false, false, false, run.willSaturateOutputSlot(),
                        false, false, run.observedActiveControllers(),
                        nextDueTick, estFinishTick, 0L, false, needsTopUp, run.collectedOutput, Double.MAX_VALUE));
                continue;
            }
            ItemKey product = run.stage.recipe.primaryOutput;
            run.safeFluidOnly = false;
            // 送往下一台机器也要携带单元。只有实物安全才收液，不能把空闲下游或空箱当成防护。
            if (!run.isComplete() && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, product)
                    && (HotItemSafetyHelper.isFluidOrCell(product) || !hasImmediateHotDestination(mc, feet, product))) {
                if (!canCollectInSafeContainer(mc, run)) {
                    if (waitingForProtection == null) waitingForProtection = run;
                    views.add(new SchedulingSnapshot.RunningMachineView(
                            run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                            true, run.isComplete(), false, false, false, run.willSaturateOutputSlot(),
                            false, false, run.observedActiveControllers(),
                            nextDueTick, estFinishTick, 0L, false, needsTopUp, run.collectedOutput, Double.MAX_VALUE));
                    continue;
                }
                run.safeFluidOnly = true;
            }
            boolean retryingProbe = StagePriority.retryingProbe(run, jobTick);
            boolean readyToCollectNow = run.isReadyToCollectNow(mc, jobTick);
            if (run.prioritizeOutputVisit(jobTick) && !retryingProbe
                    && (!ufcPending || !run.stage.recipe.primaryOutput.isFluid())
                    && (run.isComplete() || readyToCollectNow
                            || run.observedActiveControllers() < run.controllerCount())) {
                if (recorder != null) recorder.choice(run.stage.stageIndex, "RELEASE_OUTPUT", null);
                hasReleaseOutput = true;
                hasAnyReadyVisit = true;
                views.add(new SchedulingSnapshot.RunningMachineView(
                        run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                        !run.isProductionLineRun() && run.isWorkingInWorld(mc),
                        run.isComplete(), true, readyToCollectNow, true, run.willSaturateOutputSlot(),
                        false, run.refillWaveDue(jobTick), run.observedActiveControllers(),
                        nextDueTick, estFinishTick, 0L, false, needsTopUp, run.collectedOutput, -2000.0D));
                return new RunningSnapshotResult(views, true, true, 0L);
            }

            boolean producesFluid = run.stage.recipe.producesFluid();
            boolean isBoot = isBootstrapStage(run.stage);
            boolean primaryIsFluid = run.stage.recipe.primaryOutput != null && run.stage.recipe.primaryOutput.isFluid();
            int remPrimaryFluidMb = primaryIsFluid ? Math.max(1, run.stage.expectedOutputCount - run.collectedOutput) : 0;
            int usableCells = 0;
            if (producesFluid && primaryIsFluid && !run.isComplete() && !isBoot && !run.isProductionLineRun()) {
                if (reserved == null) reserved = reservations.reservedSolidItems();
                ItemKey output = run.stage.recipe.primaryOutput;
                var cached = drainCounts.get(output);
                if (cached == null) {
                    cached = FluidContainers.usableDrainContainers(mc, output, reserved);
                    drainCounts.put(output, cached);
                }
                usableCells = cached.total();
                boolean blockedByCells = (usableCells == 0 && run.waitingForCellsVisits > 0
                        && !run.outputBlockedByInventory && !forceUnblockIdle)
                        || !com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy.canVisitWithCarriers(
                                needsTopUp, remPrimaryFluidMb, cached.small(), cached.large(), ufcPending, forceUnblockIdle);
                if (blockedByCells) {
                    views.add(new SchedulingSnapshot.RunningMachineView(
                            run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                            true, run.isComplete(), false, false, false, run.willSaturateOutputSlot(),
                            retryingProbe, run.furnaceWaveDue(jobTick), run.observedActiveControllers(),
                            nextDueTick, estFinishTick, 0L, false, needsTopUp, run.collectedOutput, Double.MAX_VALUE));
                    continue;
                }
            }

            boolean working = run.isWorkingInWorld(mc);
            boolean stillWorking = !run.isProductionLineRun() && working;
            boolean finished = run.isProductionLineRun() || !working;
            double dist = computeCollectDistanceBlocks(run, feet);
            if (!Double.isFinite(dist)) dist = 0.0;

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
            long refill = ufcPending ? 0 : StagePriority.refillTicks(plan, run, working, jobTick);
            if (refill > 0 && !hasTopUpPayload(stock.available(mc), run)) {
                refill = 0;
            }
            boolean furnaceWaveDue = run.furnaceWaveDue(jobTick);
            boolean stoppedRefill = refill > 0 && (!working || furnaceWaveDue);
            if (recorder != null) recorder.choice(run.stage.stageIndex, "VISIT",
                    ProductionSnapshot.fields("refillTicks", refill, "stoppedRefill", stoppedRefill,
                            "working", working, "score", score));
            hasAnyReadyVisit = true;
            views.add(new SchedulingSnapshot.RunningMachineView(
                    run.stage.stageIndex, run.stage, run.assignedStation, collectPos,
                    stillWorking, run.isComplete(), true, readyToCollectNow, false, run.willSaturateOutputSlot(),
                    retryingProbe, run.refillWaveDue(jobTick), run.observedActiveControllers(),
                    nextDueTick, estFinishTick, refill, stoppedRefill, needsTopUp, run.collectedOutput, score));
        }
        return new RunningSnapshotResult(views, hasReleaseOutput, hasAnyReadyVisit, minTicksUntilMachineDue);
    }

    private boolean canCollectInSafeContainer(Minecraft mc, ActiveMachineRun run) {
        ItemKey output = run.stage.recipe.primaryOutput;
        if (!output.isFluid() || run.assignedStation == null) return false;
        var fluid = ItemKeyAdapter.toFluidStack(output, run.stage.expectedOutputCount - run.collectedOutput);
        if (fluid == null) return false;
        var slots = ContainerSlotAdapter.inspect(mc.thePlayer.inventoryContainer, null, null);
        return FluidGuiHelper.findCarryableContainer(slots, fluid, reservations.playerReservationsExcluding(run.stage.stageIndex),
                null, stack -> HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack)) != null;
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
        return findHotItemOffloadChest(mc) != null;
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

    /** Rank the full dependency frontier and its independent machines in one pass. */
    static final class PendingWork {
        ProductionPlan.PlannedStage first;
        ProductionPlan.PlannedStage machine;
        private StagePriority priority;
        private StagePriority machinePriority;

        void consider(ProductionPlan.PlannedStage stage, StagePriority candidate) {
            if (candidate.before(priority)) {
                first = stage;
                priority = candidate;
            }
            if (stage.runsIndependently() && candidate.before(machinePriority)) {
                machine = stage;
                machinePriority = candidate;
            }
        }

        long criticalTicks() {
            return priority == null || priority.bucketOrder() > 0 ? 0 : priority.branchTicks();
        }
    }

    /** 采集所有前置依赖已完成的就绪工序视图（供 {@link IJobScheduler} 统一排序决策）。 */
    private List<SchedulingSnapshot.PendingStageView> collectReadyPendingViews(
            Minecraft mc, BlockPos3 feet, ProductionPlan.PlannedStage openCraftStage, DispatchStock stock) {
        List<SchedulingSnapshot.PendingStageView> views = new ArrayList<>();
        int first = nextPendingIndex(0);
        if (first < 0) {
            if (recorder != null) recorder.choice(-1, "NO_READY_DEPENDENCIES", null);
            return views;
        }
        Map<ItemKey, Integer> playerInv = stock.player(mc);
        Map<ItemKey, Integer> totalAvail = stock.available(mc);
        int totalEmptyUfc = FluidContainers.countTotalEmptyUniversalCells(mc);
        boolean useBucketsFirst = hasBucketWaveInHand(playerInv);
        int reserve = cellTarget();
        boolean lowOnEmptyCells = totalEmptyUfc < reserve;
        boolean veryLowOnEmptyCells = totalEmptyUfc < (reserve + 1) / 2;

        // 分配新机器时要扣除运行中机器的蒸汽和 EU 消耗。
        GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        if ((!runningStages.isEmpty() || otherMachineCount > 0) && mc.theWorld != null) {
            powerBudget = GtMachineInspector.inspectPowerBudget(
                    mc.theWorld, feet, com.gtnhrts.world.StorageAccessConfig.get().workChunks());
        }
        int runningSteamLt = 0;
        long runningEuT = 0L;
        for (ActiveMachineRun run : dispatch.allRuns()) {
            if (run.assignedStation == null || run.stage == null) continue;
            var demand = MachinePorts.demand(run.assignedStation, run.parallel, run.stage.batches, run.stage.recipe.minTier);
            runningSteamLt += demand.steam();
            runningEuT += demand.electric();
        }

        boolean includedOpenCraft = false;
        for (int i = first; i >= 0; i = nextPendingIndex(i + 1)) {
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            boolean isOpenCraft = openCraftStage != null && openCraftStage.stageIndex == i;
            WorldStation freeStation = (s.station != null || (openCraftingStationPos != null && s.recipe.isCraftingRecipe()))
                    ? findFreeCompatibleStation(s, feet)
                    : null;
            if (s.station != null && freeStation == null) {
                if (recorder != null) recorder.choice(i, "NO_STATION", null);
                if (isOpenCraft) {
                    views.add(new SchedulingSnapshot.PendingStageView(
                            i, s, true, true, null, 1, true, false, true, false, "",
                            Map.of(), s.recipe.durationTicks, 0L, 0L, 0, bucketSlotGrowth(s),
                            false, -1, -1800.0D, true));
                    includedOpenCraft = true;
                }
                continue;
            }
            if (freeStation != null && s.recipe.isMachineRecipe()) s = rebindStageStation(s, freeStation);
            int parallel = 1;
            String blockReason = "";
            if (freeStation != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                var group = freeStation.type == StationType.GT_MULTIBLOCK && (!runningStages.isEmpty() || otherMachineCount > 0)
                        && ProductionLineStore.get().findSingleMachineProxy(freeStation.pos) == null
                        ? dispatch.planGroup(s, freeStation, feet) : null;
                if (group != null) parallel = group.members.size();
                var demand = MachinePorts.demand(freeStation, group, s.batches, s.recipe.minTier);
                int candSteamLt = demand.steam();
                long candEuT = demand.electric();
                if (!GtMachineInspector.canDispatchWithinPowerBudget(
                        runningSteamLt, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        runningEuT, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)) {
                    if (recorder != null) recorder.choice(i, "POWER_BUDGET",
                            ProductionSnapshot.fields("steam", candSteamLt, "eu", candEuT,
                                    "runningSteam", runningSteamLt, "runningEu", runningEuT,
                                    "activeSteam", powerBudget.activeSteamGenLt, "ratedSteam", powerBudget.ratedSteamGenLt,
                                    "ratedEu", powerBudget.ratedEuGenPerTick, "storedEu", powerBudget.totalStoredEu));
                    if (powerWait == null) {
                        long steam = powerBudget.activeSteamGenLt > 0 ? powerBudget.activeSteamGenLt : powerBudget.ratedSteamGenLt;
                        long eu = powerBudget.ratedEuGenPerTick;
                        boolean steamLimited = candSteamLt > 0 && runningSteamLt > 0 && runningSteamLt + candSteamLt > steam;
                        powerWait = JobReports.budget(plan, s, freeStation,
                                steamLimited ? runningSteamLt + candSteamLt : runningEuT + candEuT,
                                steamLimited ? steam : eu + (powerBudget.totalStoredEu >= 32768L ? eu / 2 : 0),
                                steamLimited ? "L/t" : "EU/t");
                    }
                    blockReason = "POWER_BUDGET";
                } else if (candSteamLt > 0 && runningSteamLt > 0 && freeStation.type == StationType.GT_SINGLEBLOCK) {
                    int liveBuf = GtMachineInspector.readLiveSteamBufferLt(mc.theWorld, freeStation.pos);
                    if (liveBuf >= 0 && liveBuf < 12000) {
                        if (recorder != null) recorder.choice(i, "STEAM_BUFFER", liveBuf);
                        if (powerWait == null) powerWait = new TaskReport(TaskReport.State.WAITING, JobReports.target(plan),
                                TaskReport.stage(s, plan.stages.size(), freeStation),
                                RtsI18n.zhEn("蒸汽缓存 ", "Steam buffer ") + liveBuf + " / 12000 L",
                                RtsI18n.zhEn("等待蒸汽补充，检查锅炉、管道和阀门", "Check boiler, pipes and valves"),
                                RtsI18n.zhEn("并行投料暂缓", "Parallel load deferred"));
                        blockReason = "STEAM_BUFFER";
                    }
                }
            }
            if (!blockReason.isEmpty()) {
                // 仅在粘性连续取物工序被功率暂缓时仍保留只读视图供 CONTINUE_FETCH 决策，其余直接跳过
                if (i == stickyFetchStageIdx && !isAnyToolLocked(s.requiredTools)
                        && hasInputsPhysicallyAvailable(totalAvail, s)) {
                    views.add(new SchedulingSnapshot.PendingStageView(
                            i, s, true, true, freeStation, parallel, false, false, true, true, blockReason,
                            Map.of(), s.recipe.durationTicks, 0L, 0L, 0, bucketSlotGrowth(s),
                            false, plan.dependencyLayer(i), 0.0D, false));
                }
                continue;
            }
            if (s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null) {
                BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, s);
                BlockPos3 smPos = targetSmeltery != null ? targetSmeltery : s.station.pos;
                TileEntity smTe = mc.theWorld.getTileEntity(smPos.x, smPos.y, smPos.z);
                int cap = TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                if (countCurrentlyMeltingItemsOn(smPos) >= cap) {
                    if (recorder != null) recorder.choice(i, "SMELTERY_FULL", null);
                    continue;
                }
                String sFluid = s.recipe.primaryOutput.getSmelteryFluidName();
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Map<String, Integer> curSmelteryFluids = TinkersRecipeBridge.smelteryAmounts(smTe);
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
                    if (recorder != null) recorder.choice(i, "ALLOY_CONFLICT", null);
                    continue;
                }
            }
            if (isAnyToolLocked(s.requiredTools)) {
                if (recorder != null) recorder.choice(i, "TOOL_LOCKED", null);
                continue;
            }
            if (!hasInputsPhysicallyAvailable(totalAvail, s, recorder)) continue;

            boolean isBoot = isBootstrapStage(s);
            boolean isMb = freeStation != null && freeStation.type == StationType.GT_MULTIBLOCK;
            boolean isSmelteryMelt = s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT;
            boolean alreadyInHand = hasInputsPhysicallyAvailable(playerInv, s);
            boolean isSticky = (stickyFetchStageIdx >= 0 && i == stickyFetchStageIdx);
            boolean usesOpenCraft = openCraftingStationPos != null && freeStation != null
                    && openCraftingStationPos.equals(freeStation.pos) && alreadyInHand;
            boolean consumesFluid = FluidContainers.stageConsumesFluid(s);
            boolean pureFluidProducer = s.recipe.producesFluid() && !consumesFluid;
            long estTicks = ProductionTimeline.duration(s, freeStation != null ? freeStation : s.station, parallel);
            long cpTicks = plan.criticalPathTicks(s.stageIndex, estTicks);
            double dist = (freeStation != null && !usesOpenCraft) ? Math.sqrt(freeStation.pos.distSq(feet)) : 0.0;

            double criticalPathBonus = cpTicks * 0.25 + estTicks * 0.35;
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
            int growth = bucketSlotGrowth(s);
            int bucketPriority = 0;
            if (useBucketsFirst) {
                if (growth < 0 && alreadyInHand) bucketPriority = -1;
                else if (growth > 0) bucketPriority = 1;
            }
            boolean urgentSupply = isBoot || lowOnEmptyCells && consumesFluid;
            int layer = urgentSupply || isSticky || usesOpenCraft ? -1 : plan.dependencyLayer(i);
            boolean canStream = s.runsIndependently() && cpTicks >= StagePriority.LONG_OPERATION
                    && canStreamCarriedWaveNow(mc, playerInv, s, null);
            boolean canStart = alreadyInHand || canStream;
            var priority = StagePriority.pending(plan, s, estTicks, canStart, bucketPriority, urgentSupply, layer, score);
            if (recorder != null) recorder.choice(i, "CANDIDATE", ProductionSnapshot.fields(
                    "station", freeStation == null ? null : ProductionSnapshot.pos(freeStation.pos),
                    "priority", ProductionSnapshot.fields("bucketOrder", priority.bucketOrder(), "essential", priority.essential(),
                            "canLoadNow", priority.canLoadNow(), "branchTicks", priority.branchTicks(),
                            "machineTicks", priority.machineTicks(), "layer", priority.layer(), "cost", priority.cost()),
                    "estimatedTicks", estTicks, "parallel", parallel));
            views.add(new SchedulingSnapshot.PendingStageView(
                    i, s, true, true, freeStation, parallel, alreadyInHand, canStream, true, false, "",
                    Map.of(), estTicks, priority.branchTicks(), priority.machineTicks(),
                    priority.bucketOrder(), growth, priority.essential(), priority.layer(),
                    priority.cost(), isOpenCraft));
            if (isOpenCraft) includedOpenCraft = true;
        }
        if (openCraftStage != null && !includedOpenCraft) {
            views.add(new SchedulingSnapshot.PendingStageView(
                    openCraftStage.stageIndex, openCraftStage, true, true, openCraftStage.station, 1,
                    true, false, true, false, "", Map.of(), openCraftStage.recipe.durationTicks,
                    0L, 0L, 0, bucketSlotGrowth(openCraftStage), false, -1, -1800.0D, true));
        }
        return views;
    }

    private WorldStation findFreeCompatibleStation(ProductionPlan.PlannedStage stage, BlockPos3 feet) {
        var wait = supplyWaits.get(stage.stageIndex);
        if (wait != null) {
            if (wait.until > jobTick) {
                if (recorder != null) recorder.choice(stage.stageIndex, "SUPPLY_COOLDOWN", wait.until);
                return null;
            }
            supplyWaits.remove(stage.stageIndex);
        }
        return dispatch.findFree(stage, feet, openCraftingStationPos);
    }

    private boolean hasOtherWorkAvailable(Minecraft mc, int excludeStageIdx) {
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.stage.stageIndex != excludeStageIdx && r.isReadyForVisit(mc, jobTick)) {
                return true;
            }
        }
        if (getRunningMachineCount() + otherMachineCount < MAX_CONCURRENT_MACHINES) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            for (SchedulingSnapshot.PendingStageView v : collectReadyPendingViews(mc, feet, null, new DispatchStock())) {
                if (v.stageIndex() != excludeStageIdx && !v.blockedByPowerOrTool()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean areDependenciesComplete(ProductionPlan.PlannedStage s) {
        return dependenciesComplete(s, completedStages);
    }

    private int nextPendingIndex(int start) {
        for (int i = start; i < plan.stages.size(); ++i) {
            if (isPending(plan.stages.get(i), completedStages, runningStages.keySet(), activeSmelteryMelts.keySet())) return i;
        }
        return -1;
    }

    static boolean isPending(ProductionPlan.PlannedStage s, boolean[] completedStages, Set<Integer> running,
                             Set<Integer> melting) {
        return !completedStages[s.stageIndex] && !running.contains(s.stageIndex) && !melting.contains(s.stageIndex)
                && dependenciesComplete(s, completedStages);
    }

    private static boolean dependenciesComplete(ProductionPlan.PlannedStage s, boolean[] completedStages) {
        for (int dep : s.dependsOn) {
            if (dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                return false;
            }
        }
        return true;
    }

    private boolean isAnyToolLocked(List<ItemKey> tools) {
        for (ItemKey t : tools) {
            for (ActiveMachineRun r : dispatch.allRuns()) {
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

    /** 按本工序的实际可用量，扣除已统一的实收锭或机器输入槽中的常备流体。 */
    private int computeNetRequiredAmountAfterStandingTank(ProductionPlan.PlannedStage stage, ItemKey key, int rawNeed) {
        if (rawNeed > 0 && stage != null && stage.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT)
            return meltIngots.outstanding(stage, key, rawNeed);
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

    private boolean waitingForPriority(Minecraft mc) {
        var raw = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        orderReturns.inputs.subtract(raw);
        var free = reservations.afterEarlierOrders(raw);
        for (int i = nextPendingIndex(0); i >= 0; i = nextPendingIndex(i+1)) {
            var stage = plan.stages.get(i);
            if (hasInputsPhysicallyAvailable(raw,stage) && !hasInputsPhysicallyAvailable(free,stage)) return true;
            for (var e : stage.consumedInputs.entrySet()) {
                if (incoming.contains(e.getKey()) && StorageCapacity.countMatching(free, e.getKey()) < e.getValue())
                    return true;
            }
        }
        return false;
    }

    private boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s) {
        return hasInputsPhysicallyAvailable(totalAvail, s, null);
    }

    private boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s,
                                               ProductionRecorder decision) {
        // 匠魂冶炼炉内的合金会在两种熔融金属进入炉缸的瞬间自动混合生成；
        // 一旦目标合金流体已存在于冶炼炉中，立即放行合金校验工序。
        if (s.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY
                && StorageCapacity.countMatching(totalAvail, s.recipe.primaryOutput) >= s.expectedOutputCount) {
            return true;
        }
        var missing = StageSupplies.deficits(totalAvail, requirements(s, Scope.TOTAL), s);
        if (decision != null && !missing.isEmpty()) decision.guard(() ->
                decision.choice(s.stageIndex, "MISSING_INPUTS", ProductionSnapshot.amounts(missing)));
        return missing.isEmpty();
    }

    void closeRecording(Minecraft mc, String outcome) {
        if (recorder == null) return;
        recorder.guard(() -> recorder.checkpoint(mc, completedStages, runningStages, true));
        recorder.finish(outcome, null);
    }

    public void cancel(Minecraft mc) {
        closeRecording(mc, "CANCELED");
        cursorReturn = null;
        if (coverVisit != null) {
            coverVisit.action().cancel(mc);
            coverVisit = null;
        }
        startingFurnace = null;
        startingFuelFetch = null;
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
        }
        closeOpenCraftingStationIfAny(mc);
        runningStages.clear();
        activeSmelteryMelts.clear();
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        fetchSkips.clear();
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
        for (RecipeStep.ItemAmount extra : stage.actualExtraOutputs()) {
            if (extra.item.isWaterOrConcreteBucket()) outputs += extra.count;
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

    private StorageDepositAction createStorageDepositIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                              Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        return prepareStorageDeposit(mc, stage, keepInputs, minFreeSlots).action();
    }

    private record DepositChoice(StorageDepositAction action, String reason) {
        static DepositChoice selected(StorageDepositAction action) { return new DepositChoice(action, ""); }
        static DepositChoice skipped(String reason) { return new DepositChoice(null, reason); }
    }

    private DepositChoice prepareStorageDeposit(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        boolean filling = isWaterFill(stage);
        var choice = selectStorageDeposit(mc, stage, keepInputs, minFreeSlots, filling);
        if (choice.action() != null && stage != null) {
            choice.action().protectDrainSlots(client -> reservations.drainSlots(client, stage));
            if (filling) choice.action().forWaterFill();
        }
        return choice;
    }

    private boolean isWaterFill(ProductionPlan.PlannedStage stage) {
        return stage != null && (stage.recipe.kind == RecipeStep.Kind.WATER_FILL
                || (stepToResume != null && stepToResume.action() instanceof CauldronWashAction));
    }

    private DepositChoice selectStorageDeposit(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                Map<ItemKey, Integer> keepInputs, int minFreeSlots,
                                                boolean filling) {
        int freeSlots = ProductionInventory.freeSlots(mc, filling);
        if (coverVisit == null && offloadForFetchStage < 0 && jobTick - lastDepositZeroTick < 100L)
            return DepositChoice.skipped("");
        Map<Integer, ItemKey> surplusBuckets = coverVisit == null ? surplusBucketSlots(mc, stage, keepInputs) : Map.of();
        if (freeSlots >= minFreeSlots && surplusBuckets.isEmpty()) return DepositChoice.skipped("");
        var drainSlots = reservations.drainSlots(mc, stage);
        if (!surplusBuckets.isEmpty() && !drainSlots.isEmpty()) {
            surplusBuckets = new LinkedHashMap<>(surplusBuckets);
            surplusBuckets.keySet().removeAll(drainSlots);
            if (freeSlots >= minFreeSlots && surplusBuckets.isEmpty()) return DepositChoice.skipped("");
        }

        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return DepositChoice.skipped(RtsI18n.zhEn(
                "范围内没有可写入仓储", "No writable storage in range"));
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();

        // 允许存放已收货的成品，保留借用物品、当前工序的材料和工具，以及并行机器需要的空容器。
        var loading = reservations.loadingInputs(stickyFetchStageIdx, offloadForFetchStage);
        Set<ItemKey> immediateKeep = new HashSet<>(loading);
        orderReturns.protectLoans(immediateKeep);
        if (keepInputs != null) immediateKeep.addAll(keepInputs.keySet());
        if (stage != null) immediateKeep.addAll(stage.requiredTools);
        immediateKeep.addAll(reservations.protectedDrainContainers(stage, false));
        if (filling && stage.recipe.kind == RecipeStep.Kind.CAULDRON_WASH) {
            // 炼药锅按背包成品的增量计数，续洗前不要存走洗好的矿或补水用的空桶。
            immediateKeep.add(stage.recipe.primaryOutput);
            immediateKeep.add(ItemKey.of("minecraft:bucket"));
            immediateKeep.add(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired"));
        }
        // 给后续步骤预留空间时优先卸掉余料。只有背包确实装满才允许卸成品。
        boolean storingFinishedOutput = coverVisit == null && !filling && freeSlots == 0;
        if (!storingFinishedOutput) for (var product : plan.products.keySet()) {
            if (HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, product)) immediateKeep.add(product);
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

        if (coverVisit != null) {
            allUpcomingKeep.addAll(plan.products.keySet());
            immediateKeep.addAll(allUpcomingKeep);
        }
        StorageDepositAction barrel = null;
        double barrelDistance = Double.MAX_VALUE;
        var access = com.gtnhrts.world.StorageAccessConfig.get();
        List<StationRegistry.StorageSelector.DepositCandidate> depositCandidates = new ArrayList<>();
        List<StationRegistry.StorageSelector.DepositCandidate> partialMergeCandidates = new ArrayList<>();
        int writable = 0, full = 0, attempted = 0;
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (!access.isStorageWritable(s.pos, null)) continue;
            writable++;
            if (fullDepositChests.contains(s.pos)) {
                attempted++;
                continue;
            }
            // 临时存入的水和中间产物还要取回来。
            if (filling && !access.isStorageReadable(s.pos, null)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!StationRegistry.get().acceptsTerminalDeposit(s.pos, feet)) continue;
            } else {
                // 常规背包满溢卸货时，跳过受限容器 / 单物品抽屉 / 样板专用容器 / AE2 ME 驱动器以及漏斗/熔炉/机器自动化缓存箱。
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (UnifiedStorageBridge.isJabbaBarrel(te)) {
                    int rank = access.compareDepositPriority(s.pos, barrel == null ? null : barrel.getChestPos());
                    if (coverVisit == null && !filling && freeSlots < minFreeSlots && access.isStorageReadable(s.pos, null)
                            && (rank < 0 || rank == 0 && s.pos.distSq(feet) < barrelDistance)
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
            if (knownFree == 0) {
                // 即便箱子空槽为 0（如 54/54 满箱），只要箱内已有同类未满组堆叠能完整吞并玩家背包杂物格，即纳入半组合并候选箱
                int mergeSlots = StorageCapacity.countMergeablePlayerSlotsIntoFullChest(mc, snap.get(s.pos), immediateKeep);
                if (mergeSlots > 0) {
                    partialMergeCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, mergeSlots, affinity));
                } else full++;
                continue;
            }
            int estFree = knownFree > 0 ? knownFree : Math.max(1, 27 - (snap.containsKey(s.pos) ? snap.get(s.pos).size() : 0));
            depositCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, estFree, affinity));
        }
        int neededToFree = coverVisit != null ? 1 : Math.max(surplusBuckets.size(), Math.max(4, minFreeSlots - freeSlots + 2));
        BlockPos3 bestChest = StationRegistry.StorageSelector.selectBestDeposit(depositCandidates, feet, neededToFree);
        if (bestChest != null && !surplusBuckets.isEmpty()) {
            return DepositChoice.selected(new StorageDepositAction(bestChest, Collections.emptySet(), 36)
                    .onlySurplusBucketSlots(surplusBuckets)
                    .withDiagnosticContext("触发=多余水桶(" + surplusBuckets.size() + "格) 空槽=" + freeSlots + "/" + minFreeSlots));
        }
        if (freeSlots >= minFreeSlots) return DepositChoice.skipped("");
        boolean hadOpenSlots = bestChest != null;
        bestChest = StationRegistry.StorageSelector.considerMergeOnly(bestChest, partialMergeCandidates, feet, access);
        if (barrel != null) {
            int rank = access.compareDepositPriority(barrel.getChestPos(), bestChest);
            if (rank < 0 || rank == 0 && (!hadOpenSlots || barrelDistance <= bestChest.distSq(feet))) {
                return DepositChoice.selected(barrel.withDiagnosticContext("触发=JABBA桶腾槽 空槽=" + freeSlots + "/" + minFreeSlots));
            }
        }
        if (bestChest == null) {
            if (writable == 0) return DepositChoice.skipped(RtsI18n.zhEn(
                    "范围内没有可写入仓储", "No writable storage in range"));
            if (full == writable) return DepositChoice.skipped(RtsI18n.zhEn(
                    "可写仓储均已满，无法合并整组物品", "All writable storage is full and no entire stack can merge"));
            return DepositChoice.skipped(RtsI18n.zhEnf(
                    "没有能接收物品的仓储（已满 %s，尝试未存入 %s，受限或不兼容 %s）",
                    "No suitable storage (full %s, unsuccessful %s, restricted or incompatible %s)",
                    full, attempted, writable - full - attempted));
        }

        int junkSlots = 0;
        // 同步追踪仅保留首组空通用流体单元及去重后单件工具时的可立即驱逐槽位数
        int immediateEvictableSlots = 0;
        List<String> junkPreview = new ArrayList<>();
        List<String> immediatePreview = new ArrayList<>();
        boolean keptOneEmptyPartialCell = false;
        Set<String> seenSingleTools = new HashSet<>();
        ItemStack[] inventory = mc.thePlayer.inventory.mainInventory;
        for (int slot = filling ? 9 : 0; slot < ProductionInventory.limit(inventory); slot++) {
            if (drainSlots.contains(slot)) continue;
            if (TaskManager.isReservedProductionHotbarSlot(slot)) continue;
            ItemStack st = inventory[slot];
            if (st == null || st.stackSize <= 0) continue;
            if (UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            if (orderReturns.protects(st)) continue;
            boolean emptyPartialCell = !(st.getItem() instanceof ItemBlock)
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st);
            boolean isFluidCont = emptyPartialCell || ItemKeyAdapter.getContainedFluid(st) != null;
            if (coverVisit != null && !StorageDepositAction.coverJunk(slot, false, false,
                    isFluidCont || ItemKeyAdapter.isEmptyFluidContainer(st),
                    st.isItemStackDamageable(), MachineProcessAction.isSafeFurnaceFuelStack(st))) continue;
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
        if (coverVisit != null && junkSlots > 0)
            return DepositChoice.selected(new StorageDepositAction(bestChest, allUpcomingKeep, 1));
        if (coverVisit != null) return DepositChoice.skipped("");
        if (immediateEvictableSlots <= 0) {
            if (stage != null && stage.recipe.isCraftingRecipe() && keepInputs == stage.consumedInputs) {
                Set<ItemKey> protectedItems = new HashSet<>(stage.requiredTools);
                protectedItems.addAll(loading);
                orderReturns.protectLoans(protectedItems);
                protectedItems.addAll(reservations.protectedDrainContainers(stage, false));
                if (!storingFinishedOutput) protectedItems.addAll(plan.products.keySet());
                for (int slot = 9; slot < ProductionInventory.limit(inventory); slot++) {
                    if (drainSlots.contains(slot)) continue;
                    ItemStack inventorySlotForCheck = inventory[slot];
                    if (StorageDepositAction.isSurplusSolidSlot(inventory, slot, keepInputs)
                            && protectedItems.stream().noneMatch(key -> ItemKeyAdapter.stackMatches(inventorySlotForCheck, key))) {
                        return DepositChoice.selected(new StorageDepositAction(bestChest, protectedItems, minFreeSlots)
                                .onlySurplusSolidInputs(keepInputs)
                                .withDiagnosticContext("触发=多余固体原料 空槽=" + freeSlots + "/" + minFreeSlots
                                        + " 首个=" + inventorySlotForCheck.getDisplayName() + "×" + inventorySlotForCheck.stackSize));
                    }
                }
            }
            return DepositChoice.skipped(RtsI18n.zhEn("背包中只有本单保留物品或受保护物品，无杂物可卸",
                    "All items are reserved for this order or protected, nothing can be offloaded"));
        }

        BlockPos3 postDepositHint = stage != null ? resolvePostFetchTargetHint(stage.stageIndex, bestChest) : null;
        if (freeSlots + junkSlots >= minFreeSlots) {
            int targetFree = StorageFullGuardPolicy.depositTarget(freeSlots, junkSlots, minFreeSlots);
            return DepositChoice.selected(new StorageDepositAction(bestChest, allUpcomingKeep, targetFree, postDepositHint)
                    .withDiagnosticContext("触发=杂物腾槽 空槽=" + freeSlots + "/" + targetFree
                            + " 工序需要=" + minFreeSlots + " 杂物=" + junkSlots
                            + " 候选=" + junkPreview));
        }
        int targetFree = StorageFullGuardPolicy.depositTarget(freeSlots, immediateEvictableSlots, minFreeSlots);
        return DepositChoice.selected(new StorageDepositAction(bestChest, immediateKeep, targetFree, postDepositHint)
                .withDiagnosticContext("触发=当步腾槽 空槽=" + freeSlots + "/" + targetFree
                        + " 工序需要=" + minFreeSlots + " 可驱逐=" + immediateEvictableSlots
                        + " 候选=" + immediatePreview));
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

    private StorageFetchAction createStorageFetchForCollect(Minecraft mc, ActiveMachineRun run) {
        Map<ItemKey, Integer> inv = reservations.playerStockForStage(mc, run.stage);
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
        Map<ItemKey, Integer> inv = reservations.playerStockForStage(mc, stage);
        var required = requirements(stage, Scope.FETCH);
        var deficits = StageSupplies.deficits(inv, required, stage);
        FluidContainers.addStartContainers(mc, stage, required.keySet().stream().anyMatch(ItemKey::isFluid), deficits, reservations);
        supplies.addStationSupplies(mc, stage, deficits);
        if (stage.recipe.isCraftingRecipe() && !stage.requiredTools.isEmpty()
                && ProductionInventory.freeSlots(mc) > FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH) {
            for (ItemKey key : stage.requiredTools) {
                if (StageSupplies.preferBorrowed(stage, key, StorageCapacity.countMatching(inv, key),
                        orderReturns.personalCount(key))) deficits.putIfAbsent(key, 1);
            }
        }
        if (recorder != null) recorder.guard(() -> recorder.supplies(stage.stageIndex, deficits));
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
        mandatoryDeficits = HotItemSafetyHelper.filterDeferredHotDeficits(mandatoryDeficits, mc.thePlayer);
        boolean fetchingHotFinalStep = mandatoryDeficits.keySet().stream()
                .anyMatch(key -> !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, key));

        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
        Map<ItemKey, Integer> globalSolidReserve = FluidContainerReservationPolicy
                .computeLocalSolidReservationsAfterElsewhereStock(reservations.reservedSolidItems(), inv);
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = FluidContainerReservationPolicy
                .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        // 1. 相对于玩家实时脚下位置，在已剔除本箱净实体预留流体与零进展耗尽箱子的真实可取快照上选择最近存储容器，
        //    并在平局决胜时综合考量后续工序输入、必需工具与通用流体单元（UFC）覆盖数。
        ProductionPlan.PlannedStage primaryStage = primaryStageIdx >= 0 && primaryStageIdx < plan.stages.size()
                ? plan.stages.get(primaryStageIdx) : null;
        StageSupplies.preferUsableTools(chestSnap, mandatoryDeficits, primaryStage);
        if (primaryStage != null && primaryStage.recipe.isCraftingRecipe()) {
            // 不为借用工具再去翻玩家的随身背包。缺少必需工具时仍允许各个来源。
            for (var key : primaryStage.requiredTools) {
                if (!mandatoryDeficits.containsKey(key) || !StageSupplies.preferBorrowed(primaryStage, key,
                        StorageCapacity.countMatching(inv, key), orderReturns.personalCount(key))) continue;
                chestSnap.forEach((pos, items) -> {
                    if (WorldStation.isVirtualBackpackPos(pos)) items.keySet().removeIf(k -> k.matches(key));
                });
            }
        }
        Set<ItemKey> allUpcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        BlockPos3 chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                chestSnap, mandatoryDeficits, allUpcomingKeys, feet, currentSweepVisitedChests);
        if (chosenChest == null && !currentSweepVisitedChests.isEmpty()) {
            chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                    chestSnap, mandatoryDeficits, allUpcomingKeys, feet, Collections.emptySet());
        }
        if (chosenChest == null) return null;

        var inPlaceFills = new LinkedHashMap<ItemKey, Integer>();
        if (mandatoryDeficits.keySet().stream().anyMatch(k -> k != null && k.isFluid())) {
            var empty = FluidContainers.prefetchForNativeFluid(mc, chestSnap, rawChestSnap, globalSolidReserve,
                    reservations.playerReservationsForStage(primaryStage), feet, chosenChest, mandatoryDeficits, inPlaceFills,
                    () -> groupForFetch(primaryStageIdx, feet));
            if (empty != null && ProductionInventory.freeSlots(mc) > FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH)
                return empty.forStage(primaryStageIdx);
        }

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
                    tankFluidNeedMb = Math.min(de.getValue(), tankFluid.amount);
                    var group = groupForFetch(primaryStageIdx, feet);
                    if (group != null) tankFluidNeedMb = Math.min(tankFluidNeedMb, group.portion(key));
                    break;
                }
                if (tankFluidNeedMb > 0) {
                    var source = TankContainerFill.Source.of(chosenTe);
                    var carrying = FluidContainers.carried(mc, tankFluid, source, tankFluidNeedMb,
                            reservations.playerReservationsForStage(primaryStage));
                    if (carrying.inPlace() > 0)
                        inPlaceFills.put(ItemKeyAdapter.fromFluid(tankFluid), carrying.inPlace());
                    StorageFetchAction emptyPreFetch = FluidContainers.tryBuildEmptyContainerPreFetchForTank(
                            chestSnap, rawChestSnap, globalSolidReserve, feet, chosenChest,
                            tankFluidNeedMb, tankFluid, source, carrying);
                    if (emptyPreFetch != null && ProductionInventory.freeSlots(mc) > FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH) {
                        return emptyPreFetch.forStage(primaryStageIdx);
                    }
                    // 只有一组单元时，先把手上的液体倒进机器，再用腾出来的空单元续取。
                    if (carrying.volume() == 0 && canStreamCarriedWaveNow(mc, inv, primaryStage,
                            runningStages.get(primaryStageIdx))) return null;
                }
            }
        }

        BlockPos3 postFetchHint = resolvePostFetchTargetHint(primaryStageIdx, chosenChest);
        Map<ItemKey, Integer> chestStock = chestSnap.get(chosenChest);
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
            // A single carried tank returns to its original slot. Its liquid needs no new item slot.
            int inPlace = inPlaceFills.getOrDefault(reqKey, 0);
            if (take <= 0 && inPlace > 0) take = Math.min(rawWant, inPlace);
            if (take <= 0) {
                slotCappedZeroCount++;
                continue;
            }
            batchList.put(reqKey, take);
            if (selfUnmet && (long) alreadyCarried + take >= singleBatchMin) {
                unmetFirstBatchKeys.remove(reqKey);
                unmetFirstBatchCount = Math.max(0, unmetFirstBatchCount - 1);
            }
            int items = 1 + (take - 1) / unit;
            int nonMergedItems = Math.max(0, items - mergeSpace);
            int newSlots = nonMergedItems > 0 ? 1 + (nonMergedItems - 1) / maxStack : 0;
            estimatedUsedSlots += take <= inPlace ? 0 : newSlots;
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
        // 传入当前选定容器坐标 chosenChest，以便顺路预取精确识别储物抽屉或箱内真实流体容器堆叠上限
        if (extraSlotBudget > 0 && coversCurrentDeficits(batchList, mandatoryDeficits)) {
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
        // 已投炉的原料不再参与顺路预取。后续波次由冶炼炉按尚未投料的数量补齐。
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || isStageRunning(i)) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            if (ps.recipe.producesFluid()) {
                anyUncoveredFluidWork = true;
            }
            var required = requirements(ps, Scope.FETCH);
            if (required.keySet().stream().anyMatch(ItemKey::isFluid)) anyUncoveredFluidWork = true;
            for (var key : StageSupplies.deficits(inv, required, ps).keySet()) {
                if (!HotItemSafetyHelper.isHotKey(key)) allUpcomingKeys.add(key);
            }
        }
        if (anyUncoveredFluidWork && FluidGuiHelper.countEmptyFluidContainersInInventory(mc) < 16) {
            allUpcomingKeys.add(ItemKeyAdapter.getUniversalFluidCellKey());
        }
        allUpcomingKeys.removeIf(ProductionJob::fetchOnlyForCurrentStage);
        return allUpcomingKeys;
    }

    /** 检查指定库存中能否找到运行中机器尚未投入的材料。 */
    static boolean hasSolidPayload(Map<ItemKey, Integer> inv, ActiveMachineRun run) {
        return run.remainingItemsToLoad.entrySet().stream().anyMatch(e -> e.getValue() > 0
                && run.directInput(e.getKey()) && StorageCapacity.countMatching(inv, e.getKey()) > 0);
    }

    static boolean hasTopUpPayload(Map<ItemKey, Integer> inv, ActiveMachineRun run) {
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
            return hasTopUpPayload(inv, activeRun)
                    || activeRun.isReadyToCollectNow(mc, jobTick);
        }
        if (primaryStage == null) return false;
        boolean streamable = primaryStage.recipe.isMachineRecipe()
                || primaryStage.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT;
        if (!streamable) {
            return false;
        }
        var first = requirements(primaryStage, Scope.FIRST_BATCH);
        return StageSupplies.deficits(inv, first, primaryStage.requiredTools, primaryStage.recipe.isTreeFarm() ? 1 : 0)
                .isEmpty();
    }

    static boolean fetchOnlyForCurrentStage(ItemKey key) {
        return key.isWaterOrConcreteBucket() || "water".equals(key.getFluidName())
                || "water".equals(FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(key))
                || "minecraft:bucket".equals(key.registryId)
                || "IguanaTweaksTConstruct:clayBucketFired".equals(key.registryId);
    }

    private Map<ItemKey, StageSupplies.FurnaceFuel> readyFurnaceFuel(Minecraft mc, int first) {
        if (first < 0 || first >= plan.stages.size() || runningStages.containsKey(first) || completedStages[first])
            return Map.of();
        var selected = plan.stages.get(first);
        if (selected.station == null || selected.station.type != StationType.VANILLA_FURNACE) return Map.of();
        int limit = MAX_CONCURRENT_MACHINES - getRunningMachineCount() - otherMachineCount;
        if (limit < 2) return Map.of();
        var wave = new ArrayList<ProductionPlan.PlannedStage>();
        var occupied = new HashSet<BlockPos3>();
        for (var run : runningStages.values()) if (run.assignedStation != null) occupied.add(run.assignedStation.pos);
        wave.add(selected);
        occupied.add(selected.station.pos);
        for (int i = nextPendingIndex(0); i >= 0 && wave.size() < limit; i = nextPendingIndex(i + 1)) {
            var other = plan.stages.get(i);
            if (i == first || other.station == null || other.station.type != StationType.VANILLA_FURNACE
                    || occupied.contains(other.station.pos)) continue;
            var proxy = ProductionLineStore.get().findSingleMachineProxy(other.station.pos);
            if (proxy != null && other.consumedInputs.keySet().stream().allMatch(proxy::routesInput)) continue;
            occupied.add(other.station.pos);
            wave.add(other);
        }
        return supplies.furnaceGroupFuel(mc, wave);
    }

    private int populatePiggybackPreFetch(Minecraft mc,
                                          BlockPos3 storagePos,
                                          Map<ItemKey, Integer> inv,
                                          Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx,
                                          Map<ItemKey, Integer> batchList,
                                          int extraSlotBudget) {
        if (extraSlotBudget <= 0 || chestStock == null || chestStock.isEmpty()) return extraSlotBudget;
        Map<ItemKey, Integer> nearReadyNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(nearReadyNeed, chestStock, primaryStageIdx, true);

        Map<ItemKey, Integer> futureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(futureNeed, chestStock, primaryStageIdx, false);

        Map<ItemKey, Integer> sameKeyFutureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemandForExistingKeys(sameKeyFutureNeed, batchList.keySet(), chestStock);

        // Bring fuel for other ready ovens along with the raw materials in this same chest.
        for (var need : readyFurnaceFuel(mc, primaryStageIdx).entrySet()) {
            var key = need.getKey();
            if (StorageCapacity.countMatching(chestStock, key) <= 0) continue;
            int carried = StorageCapacity.countMatching(inv, key);
            int material = Math.max(nearReadyNeed.getOrDefault(key, 0), sameKeyFutureNeed.getOrDefault(key, 0));
            int total = need.getValue().shoppingTarget(carried, material);
            if (batchList.containsKey(key)) sameKeyFutureNeed.put(key, total);
            else nearReadyNeed.put(key, total);
        }

        // 阶段 A：合并已在取物清单中的物料的后续工序额外需求（固体上限 Math.min(256, actualUpcomingDemand)）
        for (Map.Entry<ItemKey, Integer> up : sameKeyFutureNeed.entrySet()) {
            ItemKey key = up.getKey();
            if (fetchOnlyForCurrentStage(key) || HotItemSafetyHelper.isHotKey(key)) continue;
            int availInChest = StorageCapacity.countMatching(chestStock, key);
            int alreadyHave = StorageCapacity.countMatching(inv, key);
            int alreadyPlanned = batchList.getOrDefault(key, 0);
            // 顺路预取同样按箱内真实流体容器堆叠上限与单件容量计算槽位占用
            int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, storagePos, chestStock, key);
            int maxStack = Math.max(1, spec[0]);
            int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
            int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                    alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
            if (extraSlotBudget > 0 && cappedTotal > alreadyPlanned) {
                var prototype = StorageCapacity.resolveStoredContainerPrototype(mc, storagePos, chestStock, key);
                var space = new SchedulingSnapshot.BagSpace(maxStack,
                        StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, key, prototype, maxStack));
                int slotsBefore = space.slots(alreadyPlanned <= 0 ? 0 : 1 + (alreadyPlanned - 1) / unit);
                int slotsAfter = space.slots(1 + (cappedTotal - 1) / unit);
                int extraSlots = Math.max(0, slotsAfter - slotsBefore);
                if (extraSlots > extraSlotBudget) continue;
                batchList.put(key, cappedTotal);
                extraSlotBudget -= extraSlots;
            }
        }

        // 空容器由实际取液需求按容量单独规划，顺路只补工序本身的材料。
        if (extraSlotBudget > 0) {
            List<Map<ItemKey, Integer>> demandPasses = Arrays.asList(nearReadyNeed, futureNeed);
            for (Map<ItemKey, Integer> passMap : demandPasses) {
                for (Map.Entry<ItemKey, Integer> up : passMap.entrySet()) {
                    if (extraSlotBudget <= 0) break;
                    ItemKey key = up.getKey();
                    if (fetchOnlyForCurrentStage(key) || HotItemSafetyHelper.isHotKey(key)) continue;
                    int availInChest = StorageCapacity.countMatching(chestStock, key);
                    if (availInChest <= 0) continue;
                    int alreadyHave = StorageCapacity.countMatching(inv, key);
                    if (alreadyHave > 0 && GtCraftTools.role(key) != null && alreadyHave <= orderReturns.personalCount(key)
                            && !WorldStation.isVirtualBackpackPos(storagePos)
                            && plan.stages.stream().anyMatch(s -> !completedStages[s.stageIndex] && s.requiredTools.contains(key)
                            && StageSupplies.preferBorrowed(s, key, StorageCapacity.countMatching(inv, key),
                                    orderReturns.personalCount(key)))) alreadyHave = 0;
                    int alreadyPlanned = batchList.getOrDefault(key, 0);
                    // 远期顺路预取按真实容器堆叠上限与单件容量折算槽位预算
                    int[] spec = StorageCapacity.resolveStoredContainerSpec(mc, storagePos, chestStock, key);
                    int maxStack = Math.max(1, spec[0]);
                    int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
                    int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                            alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
                    if (cappedTotal <= alreadyPlanned) continue;

                    var prototype = StorageCapacity.resolveStoredContainerPrototype(mc, storagePos, chestStock, key);
                    var space = new SchedulingSnapshot.BagSpace(maxStack,
                            StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, key, prototype, maxStack));
                    int slotsBefore = space.slots(alreadyPlanned <= 0 ? 0 : 1 + (alreadyPlanned - 1) / unit);
                    int slotsAfter = space.slots(1 + (cappedTotal - 1) / unit);
                    int extraSlotsNeeded = Math.max(0, slotsAfter - slotsBefore);
                    if (extraSlotsNeeded > extraSlotBudget) continue;
                    batchList.put(key, cappedTotal);
                    extraSlotBudget -= extraSlotsNeeded;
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
        boolean carryingUnprotectedHot = !HotItemSafetyHelper.findAllUnprotectedHotItemsInInventory(mc).isEmpty();
        if (!ShoppingSweepPolicy.canContinueSweep(currentSweepStops, freeSlots, carryingUnprotectedHot)) {
            return null;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> inv = reservations.playerStock(mc);
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
        if (rawChestSnap.isEmpty()) return null;
        Map<ItemKey, Integer> globalSolidReserve = FluidContainerReservationPolicy
                .computeLocalSolidReservationsAfterElsewhereStock(reservations.reservedSolidItems(), inv);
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
            inv = reservations.playerStockForStage(mc, current);
            collectStageNonHotDeficits(mc, inv, current, mandatoryDeficits);
            if (current.recipe.isCraftingRecipe() && hasAllRequiredInputsInInventory(inv, current)) return null;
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
        if (refStageIdx >= 0 && refStageIdx < plan.stages.size())
            StageSupplies.preferUsableTools(chestSnap, mandatoryDeficits, plan.stages.get(refStageIdx));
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
                boolean satisfiesAllMand = true; // 既要匹配全部键，也要逐项数量足够。
                int availQty = 0;
                for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                    int avail = StorageCapacity.countMatching(cStock, req.getKey());
                    if (avail > 0) {
                        mandMatches++;
                        availQty = StageSupplies.add(availQty, Math.min(avail, Math.max(1, req.getValue())));
                        if (avail < req.getValue()) satisfiesAllMand = false;
                    }
                }
                int upMatches = 0;
                for (ItemKey uk : upcomingKeys) {
                    if (mandatoryDeficits.containsKey(uk)) continue;
                    int avail = StorageCapacity.countMatching(cStock, uk);
                    if (avail > 0) {
                        upMatches++;
                        availQty = StageSupplies.add(availQty, Math.min(avail, 64));
                    }
                }
                if (mandMatches > 0 || upMatches > 0) {
                    candidates.add(new StationRegistry.StorageSelector.FetchCandidate(
                            cPos, mandMatches, upMatches, mandMatches == mandatoryDeficits.size() && satisfiesAllMand, availQty));
                }
            }

            BlockPos3 nextChest = ShoppingSweepPolicy.selectNextSweepChest(
                    candidates, feet, triedInLoop, currentSweepStops, freeSlots, carryingUnprotectedHot);
            if (nextChest == null) return null;
            triedInLoop.add(nextChest);

            Map<ItemKey, Integer> chestStock = chestSnap.get(nextChest);
            if (chestStock == null || chestStock.isEmpty()) continue;
            // 原生流体须先按端口实况补齐周转容器。不能沿用普通箱子的连扫路径直接空手开罐。
            if (chestStock.keySet().stream().anyMatch(ItemKey::isFluid)) {
                var tile = WorldStation.isZeroWalkVirtualStorage(nextChest) ? null
                        : mc.theWorld.getTileEntity(nextChest.x, nextChest.y, nextChest.z);
                if (tile != null && (UnifiedStorageBridge.isGtDigitalTank(tile)
                        || UnifiedStorageBridge.isStandaloneFluidTank(tile)
                        || com.gtnhrts.compat.FunctionalDrawer.tanks(tile) != null)) continue;
                if (!StationRegistry.get().ae2Fluids(nextChest).isEmpty()
                        && mandatoryDeficits.keySet().stream().anyMatch(ItemKey::isFluid)) continue;
            }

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
                var prototype = StorageCapacity.resolveStoredContainerPrototype(mc, nextChest, chestStock, reqKey);
                var space = new SchedulingSnapshot.BagSpace(maxStack,
                        StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, reqKey, prototype, maxStack));
                int take = (int) Math.min(rawTake, (long) space.fit(Integer.MAX_VALUE, availSweepSlots) * unit);
                if (take <= 0) continue;
                int items = 1 + (take - 1) / unit;
                int slotsNeeded = space.slots(items);
                if (freeSlots - (estimatedUsedSlots + slotsNeeded) < MIN_FREE_SLOTS_AFTER_PREFETCH) continue;
                batchList.put(reqKey, take);
                estimatedUsedSlots += slotsNeeded;
            }
            int extraSlotBudget = Math.max(0, freeSlots - MIN_FREE_SLOTS_AFTER_PREFETCH - estimatedUsedSlots);
            if (coversCurrentDeficits(batchList, mandatoryDeficits)) {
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
        var required = requirements(stage, Scope.FETCH);
        var missing = StageSupplies.deficits(inv, required, stage);
        missing.forEach((key, count) -> {
            if (!HotItemSafetyHelper.isHotKey(key)) deficitsOut.merge(key, count, Math::max);
        });
        FluidContainers.addStartContainers(mc, stage, required.keySet().stream().anyMatch(ItemKey::isFluid), deficitsOut, reservations);
    }

    private void accumulateUpcomingDemandForExistingKeys(Map<ItemKey, Integer> out, Set<ItemKey> existingKeys,
                                                         Map<ItemKey, Integer> chestStock) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || isStageRunning(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0) continue;
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                for (ItemKey ek : existingKeys) {
                    if (req.getKey().matches(ek) && StorageCapacity.countMatching(chestStock, ek) > 0) {
                        out.merge(ek, netReq, StageSupplies::add);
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
            if (completedStages[i] || isStageRunning(i)) continue;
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
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                if (StorageCapacity.countMatching(chestStock, req.getKey()) > 0) {
                    out.merge(req.getKey(), netReq, StageSupplies::add);
                    matchedAny = true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (StorageCapacity.countMatching(chestStock, tool) > 0) {
                    out.merge(tool, Collections.frequency(s.requiredTools, tool), Math::max);
                    matchedAny = true;
                }
            }
            if (matchedAny && i != primaryStageIdx) {
                stagesAdded++;
            }
        }
    }

    /** 只为当前并行波次与下一道可开工工序备容器。已有的满容器在投料后可周转。 */
    private int cellTarget() {
        int running = 0, next = 0;
        for (var stage : plan.stages) {
            if (completedStages[stage.stageIndex] || stage.recipe.isTinkersSmelteryRecipe()) continue;
            var run = runningStages.get(stage.stageIndex);
            if (run == null && !areDependenciesComplete(stage)) continue;
            int demand = FluidContainers.waveDemand(stage, run == null ? 0 : run.collectedOutput);
            if (run == null) next = Math.max(next, demand);
            else running += demand;
            if (running >= 64) break;
        }
        return Math.min(64, running + next);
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
        wasteSources.keySet().retainAll(verifiedByproducts);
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
            var owner = collector.getRun().assignedStation;
            var source = owner == null ? null : ProductionLineStore.get().machineLine(owner.pos);
            if (byproduct && before.count() == 0 && source != null && source.setup.waste() != null
                    && source.setup.waste().accepts(name)) wasteSources.put(name, source);
            else if (!byproduct || wasteSources.get(name) != source) wasteSources.remove(name);
        }
    }

    private boolean tryRecycleCells(Minecraft mc, BlockPos3 feet) {
        return tryRecycleCells(mc, feet, false);
    }

    private boolean tryRecycleCells(Minecraft mc, BlockPos3 feet, boolean finishing) {
        FluidDisposeAction recycle = recyclableCells.isEmpty() ? null : createUnneededFluidRecycleStep(mc, feet);
        if (recycle != null) {
            startStep(recycle, -1, false, false, recycle.getTargetPos());
            return true;
        }
        if (finishing || !RtsConfig.recoverStoredCells
                || !anyUpcomingFluidStages() || ProductionInventory.freeSlots(mc) < 2
                || FluidContainers.countTotalEmptyUniversalCells(mc) >= cellTarget()) return false;
        return tryStoredPartialCell(mc, feet);
    }

    private boolean tryStoredPartialCell(Minecraft mc, BlockPos3 feet) {
        var registry = StationRegistry.get();
        var access = com.gtnhrts.world.StorageAccessConfig.get();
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

    boolean needsCellRecycling(int empty) {
        return empty < cellTarget() && anyUpcomingFluidStages();
    }

    private static boolean canReturnTo(Minecraft mc, BlockPos3 pos, FluidStack fs) {
        var access = com.gtnhrts.world.StorageAccessConfig.get();
        return !WorldStation.isZeroWalkVirtualStorage(pos)
                && access.isStorageWritable(pos, null) && access.isStorageReadable(pos, null)
                && UnifiedStorageBridge.isDisposalTank(mc.theWorld, pos)
                && !StationRegistry.get().isAutomationBufferStorage(mc.theWorld, pos)
                && UnifiedStorageBridge.canReturnFluid(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), fs);
    }

    private static WorldStation returnTank(Minecraft mc, BlockPos3 feet, FluidStack fs) {
        if (!RtsConfig.recoverStoredCells) return null;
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

    private FluidDisposeAction authorizedWaste(String name, Map<ItemKey, Integer> protectedMap) {
        if (orderReturns.inputs.protectsFluid(name)) return null;
        var source = wasteSources.get(name);
        var cells = recyclableCells.get(name);
        if (source == null || cells == null || !verifiedByproducts.contains(name)
                || !isUnneededDisposableByproduct(name, protectedMap)) return null;
        var sink = source.setup.waste();
        if (sink == null || !com.gtnhrts.world.StorageAccessConfig.get().permitsWaste(source, sink.destination(), name))
            return null;
        WorldStation waste = sink.trash() ? WorldStation.fluidTrash(sink.destination(), source.name)
                : WorldStation.storage(sink.destination(), source.name);
        return new FluidDisposeAction(waste, name, cells.count()).forWasteSource(source).expectVolume(cells.amountMb());
    }

    private FluidDisposeAction createUnneededFluidRecycleStep(Minecraft mc, BlockPos3 feet) {
        Map<ItemKey, Integer> protectedMap = reservations.protectedIngredients();
        Set<String> candidates = recyclableFluidNames(mc, protectedMap);
        if (candidates.isEmpty()) return null;
        candidates = new HashSet<>(candidates);
        candidates.removeIf(orderReturns.inputs::protectsFluid);
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            FluidStack fs = FluidDisposeAction.filledUniversalCell(st);
            if (fs == null) continue;
            String name = fs.getFluid().getName().toLowerCase(Locale.ROOT);
            if (!candidates.remove(name)) continue;
            WorldStation tank = returnTank(mc, feet, fs);
            if (tank != null) return FluidDisposeAction.returnToTank(tank, name, recyclableCells.get(name).count())
                    .expectVolume(recyclableCells.get(name).amountMb());
            var disposal = authorizedWaste(name, protectedMap);
            if (disposal != null) return disposal;
        }
        return null;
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
    private static final long MIN_MACHINE_SLACK_TICKS_FOR_PREPARE_AHEAD = 70L;

    private record SnapshotContext(
            SchedulingSnapshot snapshot,
            Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap,
            Map<ItemKey, Integer> globalSolidReserve,
            StorageDepositAction previewDeposit
    ) {}

    /**
     * 统一构建主调度闭环所需的纯只读 {@link SchedulingSnapshot}（零副作用）：
     * <ol>
     *   <li>采集所有运行中机器视图（若存在需立即释放输出的机器则短路，避免无谓扫描仓储与电网）；</li>
     *   <li>采集所有前置已完成的就绪工序视图及匠魂冶炼炉补投状态；</li>
     *   <li>仅在所有前沿都在等机器且空档充裕（{@code >= 70 tick}）时按需采集未预留箱存与下游静态缺口供闲时备料。</li>
     * </ol>
     */
    private boolean usesUnifiedPlanner() {
        return scheduler instanceof com.gtnhrts.production.scheduling.constraint.ConstraintSpacePlanner
                || scheduler instanceof OrToolsJobScheduler;
    }

    /** 汇总当前订单所有未完成工序涉及的固体非热物品/工具键，用于按需裁剪喂给规划器的箱存快照。 */
    private Set<ItemKey> collectOrderRelevantSolidKeys() {
        Set<ItemKey> keys = new LinkedHashSet<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                ItemKey k = e.getKey();
                if (k != null && e.getValue() != null && e.getValue() > 0
                        && !k.isFluid() && !k.isSmelteryFluid()
                        && !fetchOnlyForCurrentStage(k) && !HotItemSafetyHelper.isHotKey(k)) {
                    keys.add(k);
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (tool != null && !tool.isFluid() && !tool.isSmelteryFluid()
                        && !fetchOnlyForCurrentStage(tool) && !HotItemSafetyHelper.isHotKey(tool)) {
                    keys.add(tool);
                }
            }
        }
        return keys;
    }

    /** 从全部未预留箱存中仅保留包含本订单相关固体物料的箱子与对应条目，保证快照轻量且精准。 */
    private static Map<BlockPos3, Map<ItemKey, Integer>> filterOrderRelevantChestSnapshots(
            Map<BlockPos3, Map<ItemKey, Integer>> unreservedChests,
            Set<ItemKey> relevantKeys) {
        if (unreservedChests == null || unreservedChests.isEmpty() || relevantKeys == null || relevantKeys.isEmpty()) {
            return Map.of();
        }
        Map<BlockPos3, Map<ItemKey, Integer>> filtered = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : unreservedChests.entrySet()) {
            BlockPos3 pos = entry.getKey();
            Map<ItemKey, Integer> stock = entry.getValue();
            if (pos == null || stock == null || stock.isEmpty()) continue;
            Map<ItemKey, Integer> kept = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> item : stock.entrySet()) {
                ItemKey k = item.getKey();
                Integer qty = item.getValue();
                if (k == null || qty == null || qty <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
                for (ItemKey want : relevantKeys) {
                    if (k.matches(want) || want.matches(k)) {
                        kept.put(k, qty);
                        break;
                    }
                }
            }
            if (!kept.isEmpty()) {
                filtered.put(pos, kept);
            }
        }
        return filtered;
    }

    private SnapshotContext buildSchedulingSnapshot(Minecraft mc,
                                                    BlockPos3 feet,
                                                    int freeSlots,
                                                    ProductionPlan.PlannedStage openCraftStage,
                                                    DispatchStock stock, boolean safeBag) {
        RunningSnapshotResult runningResult = collectRunningMachineViews(mc, feet, stock);
        int runningCount = getRunningMachineCount();
        var queue = new SchedulingSnapshot.QueueContext(queuePriority, queueDemand,
                queueHasOtherWork, otherMachineCount, incoming);
        int emptyUfc = FluidContainers.countTotalEmptyUniversalCells(mc);
        int ufcTarget = cellTarget();

        Set<Integer> completedSet = collectCompletedStageIndices();
        if (runningResult.hasReleaseOutput) {
            SchedulingSnapshot snap = new SchedulingSnapshot(
                    plan, jobTick, feet, freeSlots, runningCount, MAX_CONCURRENT_MACHINES,
                    pauseNewDispatches, cellBootstrapPending(), emptyUfc, ufcTarget,
                    openCraftingStationPos, stickyFetchStageIdx, -1, null, false,
                    Map.of(), Map.of(), Map.of(), runningResult.views, List.of(),
                    null, 0, completedSet, queue, Map.of());
            return new SnapshotContext(snap, Map.of(), Map.of(), null);
        }

        boolean canDispatch = !pauseNewDispatches && runningCount + otherMachineCount < MAX_CONCURRENT_MACHINES;
        List<SchedulingSnapshot.PendingStageView> pendingViews = new ArrayList<>();
        if (canDispatch) {
            pendingViews.addAll(collectReadyPendingViews(mc, feet, openCraftStage, stock));
        } else if (openCraftStage != null && !pauseNewDispatches) {
            pendingViews.add(new SchedulingSnapshot.PendingStageView(
                    openCraftStage.stageIndex, openCraftStage, true, true, openCraftStage.station, 1,
                    true, false, true, false, "", Map.of(), openCraftStage.recipe.durationTicks,
                    0L, 0L, 0, bucketSlotGrowth(openCraftStage), false, -1, -1800.0D, true));
        }

        int readySmelteryIdx = -1;
        BlockPos3 readySmelteryPos = null;
        if (!pauseNewDispatches && !activeSmelteryMelts.isEmpty()) {
            for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                if (!melt.waveMelting && melt.itemsLoadedTotal < melt.stage.batches) {
                    readySmelteryIdx = melt.stage.stageIndex;
                    readySmelteryPos = melt.smelteryPos;
                    break;
                }
            }
        }

        boolean hasAnyReadyPending = !pendingViews.isEmpty();
        boolean idlePrepareAheadWindow = !queueHasOtherWork && !pauseNewDispatches && !runningStages.isEmpty()
                && !runningResult.hasAnyReadyVisit && !hasAnyReadyPending && readySmelteryIdx < 0
                && freeSlots >= SupplyBatchPlanner.MIN_FREE_SLOTS_FOR_PREPARE_AHEAD
                && runningResult.minTicksUntilMachineDue >= MIN_MACHINE_SLACK_TICKS_FOR_PREPARE_AHEAD
                && safeBag;
        boolean wantChestSnapshot = !pauseNewDispatches && (usesUnifiedPlanner() || idlePrepareAheadWindow);

        boolean allowPrepareAhead = false;
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = Map.of();
        Map<ItemKey, Integer> globalSolidReserve = Map.of();
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = Map.of();
        Map<ItemKey, Integer> playerInv = Map.of();

        if (wantChestSnapshot) {
            playerInv = stock.player(mc);
            Set<ItemKey> relevantKeys = collectOrderRelevantSolidKeys();
            if (!relevantKeys.isEmpty()) {
                rawChestSnap = StationRegistry.get().getFetchSnapshot(exhaustedStoragesForKey);
                if (!rawChestSnap.isEmpty()) {
                    globalSolidReserve = FluidContainerReservationPolicy
                            .computeLocalSolidReservationsAfterElsewhereStock(reservations.reservedSolidItems(), playerInv);
                    Map<BlockPos3, Map<ItemKey, Integer>> unreserved = FluidContainerReservationPolicy
                            .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
                    // Do not promise the same reserved stock to a second order via a speculative chest route.
                    if (!queuePriority.isEmpty()) relevantKeys.removeIf(key ->
                            StorageCapacity.countMatching(queuePriority, key) > 0);
                    chestSnap = filterOrderRelevantChestSnapshots(unreserved, relevantKeys);
                }
            }
            if (idlePrepareAheadWindow && !chestSnap.isEmpty()) {
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    if (areDependenciesComplete(s)) continue;
                    boolean depsRunningOrDone = true;
                    for (int dep : s.dependsOn) {
                        if (dep >= 0 && dep < completedStages.length
                                && !completedStages[dep] && !runningStages.containsKey(dep)) {
                            depsRunningOrDone = false;
                            break;
                        }
                    }
                    Map<ItemKey, Integer> stageInv = reservations.playerStockForStage(mc, s);
                    Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
                    StageSupplies.deficits(stageInv, requirements(s, Scope.FETCH), s).forEach((k, v) -> {
                        if (k != null && v != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()
                                && !fetchOnlyForCurrentStage(k) && !HotItemSafetyHelper.isHotKey(k)) {
                            deficits.put(k, v);
                        }
                    });
                    if (deficits.isEmpty()) continue;
                    pendingViews.add(new SchedulingSnapshot.PendingStageView(
                            i, s, false, depsRunningOrDone, null, 1, false, false, false, false, "",
                            deficits, s.recipe.durationTicks, plan.getCriticalPathTicks(i), 0L,
                            0, 0, false, plan.dependencyLayer(i), 0.0D, false));
                }
                allowPrepareAhead = true;
            }
        }

        StorageDepositAction previewDeposit = null;
        BlockPos3 depositChestPos = null;
        int depositableBagSlots = 0;
        if (usesUnifiedPlanner() && !pauseNewDispatches && freeSlots <= 8
                && jobTick - lastDepositZeroTick >= 100L) {
            Map<ItemKey, Integer> upcomingKeep = collectUpcomingOrderKeepMap();
            previewDeposit = createStorageDepositIfNeeded(
                    mc, null, upcomingKeep, Math.min(12, freeSlots + 6));
            if (previewDeposit != null && previewDeposit.getChestPos() != null) {
                depositChestPos = previewDeposit.getChestPos();
                depositableBagSlots = Math.max(1, previewDeposit.getTargetFreeSlots() - freeSlots);
            }
        }

        SchedulingSnapshot snap = new SchedulingSnapshot(
                plan, jobTick, feet, freeSlots, runningCount, MAX_CONCURRENT_MACHINES,
                pauseNewDispatches, cellBootstrapPending(), emptyUfc, ufcTarget,
                openCraftingStationPos, stickyFetchStageIdx, readySmelteryIdx, readySmelteryPos,
                allowPrepareAhead, playerInv, stock.available(mc), chestSnap, runningResult.views, pendingViews,
                depositChestPos, depositableBagSlots, completedSet, queue, bagSpace(mc, chestSnap));
        return new SnapshotContext(snap, rawChestSnap, globalSolidReserve, previewDeposit);
    }

    private static Map<ItemKey, SchedulingSnapshot.BagSpace> bagSpace(Minecraft mc,
            Map<BlockPos3, Map<ItemKey, Integer>> stocks) {
        Map<ItemKey, SchedulingSnapshot.BagSpace> result = new LinkedHashMap<>();
        stocks.forEach((pos, stock) -> stock.keySet().forEach(key -> {
            if (key.isFluid() || key.isSmelteryFluid()) return;
            var sample = StorageCapacity.resolveStoredContainerPrototype(mc, pos, stock, key);
            int cap = sample == null ? ProductionPlanner.estimateMaxStackSize(key) : sample.getMaxStackSize();
            int merge = StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, key, sample, cap);
            result.merge(key, new SchedulingSnapshot.BagSpace(cap, merge), (a, b) ->
                    new SchedulingSnapshot.BagSpace(Math.min(a.stackLimit(), b.stackLimit()),
                            Math.min(a.mergeSpace(), b.mergeSpace())));
        }));
        return result;
    }

    /** 汇总当前订单真实已完成的工序索引集合，避免规划器靠活跃/待执行补集反推导致同机占用工序被误判为已完成。 */
    private Set<Integer> collectCompletedStageIndices() {
        Set<Integer> done = new LinkedHashSet<>();
        for (int i = 0; i < completedStages.length; i++) {
            if (completedStages[i]) done.add(i);
        }
        return Collections.unmodifiableSet(done);
    }

    /** 汇总全部未完成工序的原料与工具键，供规划期主动卸货预检使用（确保只卸非订单杂物/多余容器，不引发取存乒乓）。 */
    private Map<ItemKey, Integer> collectUpcomingOrderKeepMap() {
        Map<ItemKey, Integer> keep = new LinkedHashMap<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : ps.consumedInputs.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    keep.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
            for (ItemKey tool : ps.requiredTools) {
                if (tool != null) keep.merge(tool, Collections.frequency(ps.requiredTools, tool), Math::max);
            }
        }
        return keep;
    }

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
                if (s.station.type == StationType.GT_SINGLEBLOCK && s.recipe.isMachineRecipe()) {
                    if (unavailableMachine == null) unavailableMachine = s;
                    var live = StationRegistry.get().getStationAt(s.station.pos);
                    com.gtnhrts.FailureLog.event("调度核对 " + s.station.displayName + " @" + s.station.pos
                            + " 设备可见=" + (live != null) + " 兼容=" + StationSelectionPolicy.canPeerStationExecuteStage(live,s)
                            + " 已占用=" + dispatch.isOccupied(s.station.pos) + " 路线不可达=" + dispatch.routeFailed(s,s.station.pos)
                            + " 输入需求=" + StageMetrics.machineSlots(s));
                }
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
            var required = requirements(s, Scope.TOTAL);
            var missing = StageSupplies.deficits(totalAvail, required, s);
            for (ItemKey tool : s.requiredTools) {
                if (isAnyToolLocked(Collections.singletonList(tool))) {
                    lockedTools.add(tool.displayName);
                    diag.append("LOCKED_TOOL[").append(tool.displayName).append("] ");
                } else if (missing.containsKey(tool) && !required.containsKey(tool)) {
                    missingTools.add(tool.displayName);
                    diag.append("MISS_TOOL[").append(tool.displayName).append(" (").append(tool.canonicalKey()).append(")] ");
                }
            }
            for (var req : required.entrySet()) {
                int gap = missing.getOrDefault(req.getKey(), 0);
                if (gap <= 0) continue;
                int netReq = StageSupplies.add(req.getValue(), Collections.frequency(s.requiredTools, req.getKey()));
                int have = Math.max(0, netReq - gap);
                String unit = req.getKey().isFluid() || req.getKey().isSmelteryFluid() ? " mB" : "";
                missingIn.put(req.getKey(), req.getKey().displayName + " (" + have + unit + "/" + netReq + unit + ")");
                diag.append("MISS_IN[").append(req.getKey().canonicalKey()).append(": have=")
                        .append(have).append("/need=").append(netReq).append("] ");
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
    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.PipedInputFluidPolicy}。 */
    public static final class PipedInputFluidPolicy {
        private PipedInputFluidPolicy() {}

        public static Map<String, Integer> allocateStageCreditsForStation(
                Map<BlockPos3, Map<String, Integer>> availableByStationFluid,
                Set<BlockPos3> taintedConflictStations, BlockPos3 stationPos, Map<String, Integer> stageFluidNeeds) {
            return com.gtnhrts.production.scheduling.policy.PipedInputFluidPolicy.allocateStageCreditsForStation(
                    availableByStationFluid, taintedConflictStations, stationPos, stageFluidNeeds);
        }

        public static boolean shouldRetainInputTankFluidOnCleanup(int curTankMb, int initialStandingMb, int pouredByThisRunMb) {
            return com.gtnhrts.production.scheduling.policy.PipedInputFluidPolicy.shouldRetainInputTankFluidOnCleanup(
                    curTankMb, initialStandingMb, pouredByThisRunMb);
        }
    }

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy}。 */
    public static final class FurnaceSuspendPolicy {
        public static final int MIN_SUSPEND_REMAINING_TICKS = com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.MIN_SUSPEND_REMAINING_TICKS;
        public static final int IDLE_WAIT_CONFIRM_TICKS = com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.IDLE_WAIT_CONFIRM_TICKS;
        public static final int POST_RESUME_GRACE_TICKS = com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.POST_RESUME_GRACE_TICKS;
        public static final int MAX_OVERTIME_VERIFY_TICKS = com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.MAX_OVERTIME_VERIFY_TICKS;

        private FurnaceSuspendPolicy() {}

        public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep, boolean hasRunningFurnaceOrSmelter,
                                                          long maxRemainingTicks, int idleWaitTicks) {
            return com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(
                    hasActiveStep, hasRunningFurnaceOrSmelter, maxRemainingTicks, idleWaitTicks);
        }

        public static boolean shouldAutoSuspendSession(boolean hasActiveStep, boolean hasRunningFurnaceOrSmelter,
                                                       long maxRemainingTicks, int idleWaitTicks,
                                                       boolean watchLockedAutomation, int postResumeGraceTicks) {
            return com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.shouldAutoSuspendSession(
                    hasActiveStep, hasRunningFurnaceOrSmelter, maxRemainingTicks, idleWaitTicks,
                    watchLockedAutomation, postResumeGraceTicks);
        }

        public static boolean isCookingComplete(boolean hasAnyStillWorking) {
            return com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.isCookingComplete(hasAnyStillWorking);
        }

        public static boolean shouldAutoResumeSuspendedFurnace(boolean userPaused, boolean furnaceSuspended,
                                                               boolean anyStillWorking, long maxRemainingTicks,
                                                               int overtimeSuspendedTicks) {
            return com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                    userPaused, furnaceSuspended, anyStillWorking, maxRemainingTicks, overtimeSuspendedTicks);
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
    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy}。 */
    public static final class FetchCapacityPolicy {
        public static final int MIN_SPARE_INV_SLOTS_AFTER_FETCH = com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
        public static final int MAX_SINGLE_WAVE_INPUT_SLOTS = com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy.MAX_SINGLE_WAVE_INPUT_SLOTS;

        private FetchCapacityPolicy() {}

        public static int computeMaxFetchAmountForTrip(int requestedAmount, int effectiveFreeInvSlots,
                                                       int containerMaxStackSize, int perContainerAmount,
                                                       int mergeableExistingSpaceInInv, int alreadyCarriedAmount,
                                                       int singleBatchMinAmount) {
            return com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                    requestedAmount, effectiveFreeInvSlots, containerMaxStackSize, perContainerAmount,
                    mergeableExistingSpaceInInv, alreadyCarriedAmount, singleBatchMinAmount);
        }

        public static int clampSingleWaveSlotEstimate(int rawEstimatedSlots, boolean streamableMachineOrCollect) {
            return com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy.clampSingleWaveSlotEstimate(
                    rawEstimatedSlots, streamableMachineOrCollect);
        }

        public static boolean canStreamPartialWaveToMachine(boolean isMachineRecipe, boolean allToolsCarried,
                                                            boolean atLeastOneBatchCarried, boolean allRemainingDeficitsSlotCapped) {
            return com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy.canStreamPartialWaveToMachine(
                    isMachineRecipe, allToolsCarried, atLeastOneBatchCarried, allRemainingDeficitsSlotCapped);
        }
    }

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy}。 */
    public static final class StorageFullGuardPolicy {
        private StorageFullGuardPolicy() {}

        public static int terminalDepositSlots(int free, int matchingCount, int limit, int requested) {
            return com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy.terminalDepositSlots(
                    free, matchingCount, limit, requested);
        }

        public static boolean tryNextDepositChest(boolean noFittingSlot, int attemptsWithoutTransfer) {
            return com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy.tryNextDepositChest(
                    noFittingSlot, attemptsWithoutTransfer);
        }

        public static int depositTarget(int freeSlots, int evictableSlots, int requiredFreeSlots) {
            return com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy.depositTarget(
                    freeSlots, evictableSlots, requiredFreeSlots);
        }

        public static int computePartialStackMergeRoom(int chestTotalCount, int maxStackSize) {
            return com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy.computePartialStackMergeRoom(
                    chestTotalCount, maxStackSize);
        }

        public static boolean shouldAbortForFullInventoryAndStorage(boolean depositActionAvailable,
                                                                    boolean fetchActionAvailable,
                                                                    boolean readyToLaunchWithCarriedInputs,
                                                                    int freeInvSlots) {
            return com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy.shouldAbortForFullInventoryAndStorage(
                    depositActionAvailable, fetchActionAvailable, readyToLaunchWithCarriedInputs, freeInvSlots);
        }
    }

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy}。 */
    public static final class TravelAwareDispatchPolicy {
        public static final int INLINE_STAY_MAX_TICKS = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.INLINE_STAY_MAX_TICKS;
        public static final int SOLO_INLINE_MAX_TICKS = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.SOLO_INLINE_MAX_TICKS;
        public static final double ADJACENT_COLLECT_RADIUS = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.ADJACENT_COLLECT_RADIUS;
        public static final double CHAIN_COLLECT_RADIUS = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.CHAIN_COLLECT_RADIUS;
        public static final double SPRINT_BLOCKS_PER_TICK = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.SPRINT_BLOCKS_PER_TICK;
        public static final int GUI_REOPEN_OVERHEAD_TICKS = com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.GUI_REOPEN_OVERHEAD_TICKS;

        private TravelAwareDispatchPolicy() {}

        public static int estimateRoundTripWalkTicks(double oneWayBlocks) {
            return com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.estimateRoundTripWalkTicks(oneWayBlocks);
        }

        public static boolean shouldRunAsync(boolean isMultiblock, boolean producesHotUnprotected,
                                             boolean isChancedOutput, boolean exceedsSingleLoadCapacity,
                                             int estimatedDurationTicks, boolean hasOtherWork,
                                             double nearestOtherWorkDistBlocks) {
            return com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.shouldRunAsync(
                    isMultiblock, producesHotUnprotected, isChancedOutput, exceedsSingleLoadCapacity,
                    estimatedDurationTicks, hasOtherWork, nearestOtherWorkDistBlocks);
        }

        public static boolean shouldPreemptWithAdjacentCollect(double collectDistBlocks, boolean machineStillWorking) {
            return com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(
                    collectDistBlocks, machineStillWorking);
        }

        public static boolean shouldChainReadyCollectBeforePending(boolean isReadyToCollectNow,
                                                                   double collectDistBlocks,
                                                                   double pendingStageDistBlocks) {
            return com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                    isReadyToCollectNow, collectDistBlocks, pendingStageDistBlocks);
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

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.BootstrapCompletionPolicy}。 */
    public static final class BootstrapCompletionPolicy {
        private BootstrapCompletionPolicy() {}

        public static boolean canCompleteJobDespiteAuxiliaryBootstrapFailure(int failedStageIdx,
                                                                             int fluidCellBootstrapStageIndex,
                                                                             boolean[] completedStages) {
            return com.gtnhrts.production.scheduling.policy.BootstrapCompletionPolicy
                    .canCompleteJobDespiteAuxiliaryBootstrapFailure(failedStageIdx, fluidCellBootstrapStageIndex, completedStages);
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

    /** 与 {@link #computeMinFreeSlotsForPendingStage} 对齐的桶位增长开工下限，避免存仓阈值与开工守卫打架导致误暂停。 */
    static int requiredFreeSlotsForBucketGrowth(ProductionPlan.PlannedStage stage) {
        int growth = bucketSlotGrowth(stage);
        if (growth <= 0) return 0;
        int margin = stage.recipe.kind == RecipeStep.Kind.WATER_FILL
                ? 1
                : FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
        return growth + margin;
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

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.StationSelectionPolicy}。 */
    public static final class StationSelectionPolicy {
        public static final double TIC_CRAFTING_STATION_PREF_MARGIN =
                com.gtnhrts.production.scheduling.policy.StationSelectionPolicy.TIC_CRAFTING_STATION_PREF_MARGIN;

        private StationSelectionPolicy() {}

        public static WorldStation selectNearestNonMachineStation(List<WorldStation> candidates,
                                                                  ProductionPlan.PlannedStage stage,
                                                                  BlockPos3 feet,
                                                                  BlockPos3 openCraftingPos,
                                                                  Set<BlockPos3> occupiedPositions) {
            return com.gtnhrts.production.scheduling.policy.StationSelectionPolicy
                    .selectNearestNonMachineStation(candidates, stage, feet, openCraftingPos, occupiedPositions);
        }

        public static boolean canPeerStationExecuteStage(WorldStation candidate, ProductionPlan.PlannedStage stage) {
            return com.gtnhrts.production.scheduling.policy.StationSelectionPolicy
                    .canPeerStationExecuteStage(candidate, stage);
        }
    }

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy}。 */
    public static final class CollectEligibilityPolicy {
        private CollectEligibilityPolicy() {}

        public static boolean canVisitForCollect(boolean needsTopUp, boolean isBootstrapStage,
                                                 boolean primaryOutputIsFluid, int remainingPrimaryFluidMb,
                                                 int totalEmptyUfc, int totalEmptyStdCells,
                                                 boolean isOutputThousandMultiple, boolean ufcBootstrapPending,
                                                 boolean forceUnblockIdleDeadlock) {
            return com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy.canVisitForCollect(
                    needsTopUp, isBootstrapStage, primaryOutputIsFluid, remainingPrimaryFluidMb,
                    totalEmptyUfc, totalEmptyStdCells, isOutputThousandMultiple, ufcBootstrapPending,
                    forceUnblockIdleDeadlock);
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
                var demandEntries = new ArrayList<>(consumedSolidDemand.entrySet());
                demandEntries.sort(java.util.Comparator.comparingInt(entry ->
                        entry.getKey() == null ? Integer.MAX_VALUE : StageSupplies.rank(entry.getKey())));
                for (var e : demandEntries) {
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
                        net.merge(tk, hold, StageSupplies::add);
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
                    sum = StageSupplies.add(sum, cnt);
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
            // 先扣同一实物。否则通配预留可能吃掉后续精确需求唯一可用的变体。
            int exact = Math.max(0, remainingReservations.getOrDefault(candidateSolidKey, 0));
            int consumed = Math.min(exact, stackCount);
            if (consumed > 0) remainingReservations.put(candidateSolidKey, exact - consumed);
            if (consumed == stackCount) return consumed;
            int remToMatch = stackCount - consumed;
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
                        out.merge(k, cnt, StageSupplies::add);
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
                        totalQty = StageSupplies.add(totalQty, Math.min(avail, need));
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
                        cPos, matches, upMatches, matches == mandatoryDeficits.size() && satisfiesAllMatched, totalQty));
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

    /** 转发至独立纯调度策略包 {@link com.gtnhrts.production.scheduling.policy.EmptyDrainContainerPolicy}。 */
    public static final class EmptyDrainContainerPolicy {
        public static final int MAX_SAFE_BUCKET_DRAIN_FALLBACK =
                com.gtnhrts.production.scheduling.policy.EmptyDrainContainerPolicy.MAX_SAFE_BUCKET_DRAIN_FALLBACK;

        private EmptyDrainContainerPolicy() {}

        public static int computeSafeBucketDrainCap(int remainingCellNeed, int freeMainInvSlots, boolean bucketCanAcceptStageFluid) {
            return com.gtnhrts.production.scheduling.policy.EmptyDrainContainerPolicy.computeSafeBucketDrainCap(
                    remainingCellNeed, freeMainInvSlots, bucketCanAcceptStageFluid);
        }

        public static Set<ItemKey> computeProtectedDrainContainerKeys(boolean hasFluidWork, ItemKey ufcKey,
                                                                      boolean allowStandardCells, boolean allowBuckets) {
            return com.gtnhrts.production.scheduling.policy.EmptyDrainContainerPolicy.computeProtectedDrainContainerKeys(
                    hasFluidWork, ufcKey, allowStandardCells, allowBuckets);
        }
    }
}
