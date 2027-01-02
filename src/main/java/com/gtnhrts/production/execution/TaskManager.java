package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.FailureLog;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.ai.AiAgentController;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.projection.StructureLibBridge;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import com.gtnhrts.features.bees.BeeBreedingAutoController;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController;
import com.gtnhrts.features.botania.BotaniaAutoController;
import com.gtnhrts.features.crops.CropsNhAutoController;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.lootgames.PuzzleController;
import com.gtnhrts.features.sleep.AutoSleepController;
import com.gtnhrts.features.thaumcraft.Tc4CrucibleAutoController;
import com.gtnhrts.features.thaumcraft.Tc4InfusionAutoController;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.actions.Ae2PickBlockFetchAction;
import com.gtnhrts.production.execution.actions.BackpackTask;
import com.gtnhrts.production.execution.actions.Ae2WindowCache;
import com.gtnhrts.production.execution.actions.BlockPlaceAction;
import com.gtnhrts.production.execution.actions.BlueprintAssemblyAction;
import com.gtnhrts.production.execution.actions.BlueprintReadAction;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.production.execution.actions.StockCheckReport;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachinePower;
import com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.production.execution.actions.MineBlockAction;
import com.gtnhrts.production.execution.actions.PutItemAction;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.actions.StructureLibAutoBuildAction;
import com.gtnhrts.production.execution.actions.UseItemOnBlockAction;
import com.gtnhrts.production.execution.actions.WrenchConnectAction;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.VirtualMachineShadowManager;
import com.gtnhrts.compat.tinkers.TinkersUpgrade;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.production.recipe.ToolReplacement;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MovingObjectPosition;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * 全局客户端任务协调器，负责串联 StationRegistry、ProductionQueue、
 * ProductionPlanner、ProductionJob、虚影投影（Ghost Projections）以及 NavigationEngine。
 */
public final class TaskManager {
    private static final TaskManager INSTANCE = new TaskManager();

    private ProductionJob activeJob;
    private ChestIndexAction activeChestIndex;
    private StockCheckReport lastStockCheck;

    public StockCheckReport lastStockCheck() {
        return lastStockCheck != null && lastStockCheck.current(Minecraft.getMinecraft()) ? lastStockCheck : null;
    }
    private MachineRecoveryHarvestAction activeCleanupOrRecovery;
    private DirectFetchAction activeDirectFetch;
    private StorageDepositAction activeDirectDeposit;
    private PutItemAction activeDirectPut;
    private record TerminalDeposit(int slot, ItemStack stack, boolean drain) {}
    // 队首是正在存的一格。只有终端手选存入使用此队列，机器装填、背包卸货不混排。
    private ArrayDeque<TerminalDeposit> terminalDeposits;
    private BackpackTask backpackTask;
    private WrenchConnectAction activeDirectConnect;
    private MineBlockAction activeDirectMine;
    private UseItemOnBlockAction activeDirectUse;
    private BlueprintReadAction activeBlueprintRead;

    public boolean startBlueprintRead(BlueprintReadAction read) {
        if (read == null || isAutoControlActive() || hasPausedOrSuspendedJob()) return false;
        activeBlueprintRead = read;
        return true;
    }

    public boolean isBlueprintConfigActive() {
        return activeBlueprintRead != null || activeProjectionStep instanceof BlueprintAssemblyAction;
    }

    public void cancelBlueprintRead(BlueprintReadAction read) {
        if (read == null || activeBlueprintRead != read) return;
        activeBlueprintRead = null;
        read.cancel(Minecraft.getMinecraft());
    }
    private StructureLibAutoBuildAction activeDirectStructureBuild;
    private JobRecoveryManager.RecoverySnapshot pendingResumeSnapshot;
    private JobRecoveryManager.RecoverySnapshot activeOrder;
    private int activeJobAutoReplanCount;
    private int activeJobChancedReplanCount;
    private int activeJobGuiClosedReplanCount;
    private final Set<InputStall.Source> reviewedShortfalls = new HashSet<>();
    private PendingQueuePlan pendingPlan;
    private long planSerial;
    private final QueueSchedule schedule = new QueueSchedule();
    // 后台订单的机器继续加工，只有当前订单操作窗口和玩家背包。
    private final Map<String, JobRecoveryManager.RecoverySnapshot> heldOrders = new LinkedHashMap<>();
    private final Map<GhostProjection, JobRecoveryManager.RecoverySnapshot> pendingHarvests = new java.util.WeakHashMap<>();

    private static final class PendingQueuePlan {
        final net.minecraft.world.World world;
        final int generation = ClientWarmupManager.currentSessionGeneration();
        final ProductionQueue.QueueEntry entry;
        final GhostProjection projection;
        final JobRecoveryManager.RecoverySnapshot recovery;
        final ItemKey target;
        final int cap;
        final Map<String, Set<MaterialSearch.Visit>> checkedMachines = new LinkedHashMap<>();
        boolean optionalSearch;
        final Set<BlockPos3> checkedBoxes = new java.util.HashSet<>();
        final Set<BlockPos3> unreadBoxes = new java.util.HashSet<>();
        final Set<String> checkedStock = new java.util.HashSet<>();
        final Map<String, String> unverified = new LinkedHashMap<>();
        String checking;
        final Map<ProductionPlan, CompletableFuture<Integer>> limits = new LinkedHashMap<>();

        ProductionPlan display(String id, ProductionPlan plan) {
            return unverified.containsKey(id) ? plan.awaitingStock(shortage(id, plan)) : plan;
        }

        String shortage(String id, ProductionPlan plan) {
            if (plan.materialShortage() && unverified.containsKey(id)) return unverified.get(id)
                    + RtsI18n.zhEn(" · 可做数量待核实", " · Available quantity unverified");
            var result = limits.get(plan);
            if (result == null || result.isCompletedExceptionally()) return plan.availabilitySummary();
            return plan.quantityShortage(result.getNow(0));
        }
        CompletableFuture<ProductionPlan> result;
        List<QueueWorkPlan.Order> scheduled = List.of();
        CompletableFuture<List<QueueWorkPlan.Work>> batch;
        boolean choosingTool, waitingForArea, reusedScan, recheckedStations;
        final Set<ItemKey> missingStations = new java.util.HashSet<>();
        int count, retries, stationCount;
        List<WorldStation> plannedStations = List.of();
        String previousInputStall;
        Map<String, String> pins;
        Map<ItemKey, Integer> stock;
        List<?> context;
        BlockPos3 origin;

        PendingQueuePlan(Minecraft mc, ProductionQueue.QueueEntry entry, GhostProjection projection,
                         JobRecoveryManager.RecoverySnapshot recovery, int cap) {
            world = mc.theWorld;
            this.entry = entry;
            this.projection = projection;
            this.recovery = recovery;
            this.cap = cap;
            target = projection != null ? (recovery != null ? recovery.target : projection.nextMaterial())
                    : entry != null ? entry.target : recovery.target;
        }

        void cancel() {
            limits.values().forEach(f -> f.cancel(false));
            limits.clear();
            if (batch != null) batch.cancel(false);
            batch = null;
            if (result != null) result.cancel(false);
        }
    }
    private final TaskReportMemory stoppedReport = new TaskReportMemory();
    private TaskReport replanningReport;
    private IExecutionStep liveAction;
    private String liveActionName;
    private boolean waitingForPlayer;
    private boolean preparationPaused;
    private String shortageOrder;
    private Map<ItemKey, Integer> shortageNeeds = Map.of();

    private String shortageStatus;
    private long shortageAt;

    private String shortageText(String id, String fallback) {
        if (id == null || !id.equals(shortageOrder) || shortageNeeds.isEmpty()) return fallback;
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return fallback;
        long now = System.currentTimeMillis();
        if (shortageStatus != null && now >= shortageAt && now - shortageAt < 250) return shortageStatus;
        shortageAt = now;
        var stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        var saved = heldOrders.get(id);
        if (saved != null) saved.returns.inputs.subtract(stock);
        schedule.reserveEarlier(stock, queueIds(), id);
        for (var entry : shortageNeeds.entrySet()) {
            int have = StorageCapacity.countMatching(stock, entry.getKey());
            if (have >= entry.getValue()) continue;
            return shortageStatus = (activeChestIndex == null ? RtsI18n.zhEn("备料", "Prepare") : activeChestIndex.progressLabel())
                    + " · " + entry.getKey().displayName + " " + have + "/" + entry.getValue()
                    + RtsI18n.zhEn(" · 缺 ", " · Need ") + (entry.getValue() - have)
                    + (entry.getKey().isFluid() ? " L" : "");
        }
        return shortageStatus = RtsI18n.zhEn("备料完成，下一步投料", "Ready to load");
    }
    private Object tracedWorld, tracedPlayer;
    private int tracedDimension;
    private Object tracedAction;

    private void traceSession(Minecraft mc) {
        if (tracedWorld != mc.theWorld || tracedPlayer != mc.thePlayer || tracedDimension != mc.thePlayer.dimension) {
            tracedWorld = mc.theWorld;
            tracedPlayer = mc.thePlayer;
            tracedDimension = mc.thePlayer.dimension;
            tracedAction = null;
            FailureLog.startSession(tracedDimension);
            FailureLog.announceReporting(mc);
        }
        Object action = activeJob != null ? activeJob : pendingPlan != null ? pendingPlan
                : activeDirectFetch != null ? activeDirectFetch : activeDirectDeposit != null ? activeDirectDeposit
                : activeDirectPut != null ? activeDirectPut : activeCleanupOrRecovery != null ? activeCleanupOrRecovery
                : activeChestIndex != null ? activeChestIndex : activeProjectionStep;
        if (action == tracedAction) return;
        tracedAction = action;
        FailureLog.task(action == null ? null : activeJob != null
                ? "合成 " + activeJob.getPlan().orderName() + " ×" + activeJob.getPlan().targetCount
                        + " order=" + activeQueueEntryId
                : action.getClass().getSimpleName()
                        + (action instanceof IExecutionStep step ? " " + FailureLog.describe(step::getStatusText) : ""));
    }

    public void reportProblem(String name, String step, String reason) {
        var nav = NavigationEngine.get();
        String route = nav.getState() == NavigationEngine.State.FAILED ? nav.routeDescription() : "";
        stoppedReport.remember(TaskReport.problem(TaskReport.State.FAILED, name, step, reason, route),
                null, System.currentTimeMillis());
    }

    /** Called on the client thread by the island and the commander's status bar. */
    public TaskReport taskReport() {
        TaskReport current = currentTaskReport();
        if (!waitingForPlayer || current != null && (current.stopped() || current.state() == TaskReport.State.PAUSED))
            return current;
        return new TaskReport(TaskReport.State.WAITING,
                current == null ? RtsI18n.zhEn("自动操作", "Automation") : current.task(),
                current == null ? "" : current.step(),
                RtsI18n.zhEn("正在等待玩家结束容器交互", "Waiting for player inventory interaction"),
                RtsI18n.zhEn("关闭背包或容器界面，稍后自动继续", "Close the inventory or container to resume automatically"), "");
    }

    private static TaskReport waitingForArea(ItemKey target, int count) {
        String status = ServerUtilitiesClaims.workspaceStatus();
        if (status.isEmpty()) status = RtsI18n.zhEn("正在核对设备", "Checking stations");
        return new TaskReport(TaskReport.State.WAITING, target.displayName + " ×" + count, status,
                ServerUtilitiesClaims.blockedReason(),
                RtsI18n.zhEn("核对后自动继续原订单", "The same order will resume after verification"), "");
    }

    private TaskReport currentTaskReport() {
        if (AutoSleepController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("夜间自动睡眠", "Auto sleep"),
                    AutoSleepController.get().getStatusText(), "", "", "");
        }
        if (activeJob != null) return activeJob.taskReport();
        if (preparationPaused) {
            var card = orderHud(null);
            if (card != null) return new TaskReport(TaskReport.State.PAUSED, card.product(), card.action(), "", "", "");
        }
        if (activeChestIndex != null && !activeChestIndex.isDone()) return activeChestIndex.report();
        if (pendingResumeSnapshot != null && activeCleanupOrRecovery == null && ServerUtilitiesClaims.checkingStations())
            return waitingForArea(pendingResumeSnapshot.target, pendingResumeSnapshot.originalCount);
        if (pendingPlan != null) {
            if (activeCleanupOrRecovery != null && activeCleanupOrRecovery.findingMaterials())
                return new TaskReport(TaskReport.State.WORKING, pendingPlan.target.displayName,
                        RtsI18n.zhEn("核对原机余料", "Checking previous machine"),
                        activeCleanupOrRecovery.getStatusText(), "", "");
            if (pendingPlan.waitingForArea) return waitingForArea(pendingPlan.target, pendingPlan.count);
            if (replanningReport != null) return replanningReport;
            var request = pendingPlan;
            String task = request.target == null ? RtsI18n.zhEn("合成规划", "Craft plan") : request.target.displayName;
            String step = request.result == null ? RtsI18n.zhEn("正在扫描可用工作站", "Scanning stations")
                    : RtsI18n.zhEn("正在核对合成树与库存", "Checking crafting tree and stock");
            return new TaskReport(TaskReport.State.WORKING, task, step, "", "", "");
        }
        if (liveAction != null) return new TaskReport(TaskReport.State.WORKING, liveActionName,
                liveAction.getStatusText(), "", "", "");
        if (AutoSleepController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("夜间自动睡眠", "Auto sleep"),
                    AutoSleepController.get().getStatusText(), "", "", "");
        }
        var nav = NavigationEngine.get();
        if (nav.isBusy()) {
            var miner = MiningManager.get().getMiner();
            String what = miner.isActive() ? RtsI18n.zhEn("挖矿", "Mining") : RtsI18n.zhEn("导航", "Navigation");
            String step = nav.getState() == NavigationEngine.State.CALCULATING
                    ? RtsI18n.zhEn("计算路线", "Finding route") : RtsI18n.zhEn("前往目标", "Walking to target");
            return new TaskReport(TaskReport.State.WORKING, what, step, nav.routeDescription(), "", "");
        }
        if (BotaniaAutoController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("植物魔法", "Botania"),
                    BotaniaAutoController.get().getStatusText(), "", "", "");
        }
        if (BloodMagicAutoController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("血魔法祭坛", "Blood Altar"),
                    BloodMagicAutoController.get().getStatusText(), "", "", "");
        }
        if (Tc4CrucibleAutoController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("坩埚炼金", "Crucible Alchemy"),
                    Tc4CrucibleAutoController.get().getStatusText(), "", "", "");
        }
        if (Tc4InfusionAutoController.get().isActive()) {
            return new TaskReport(TaskReport.State.WORKING, RtsI18n.zhEn("奥术注魔", "Arcane Infusion"),
                    Tc4InfusionAutoController.get().getStatusText(), "", "", "");
        }
        if (MiningManager.get().getMiner().isActive() || CropsNhAutoController.get().isActive()
                || BeeBreedingAutoController.get().isActive()) return null; // The live activity has its own island summary.
        TaskReport stopped = stoppedReport.read(System.currentTimeMillis(),
                id -> ProductionQueue.get().findByEntryId(id) != null);
        if (stopped != null) return stopped;
        if (nav.getState() == NavigationEngine.State.FAILED && nav.hasRecentFailure()) {
            return TaskReport.problem(TaskReport.State.FAILED, RtsI18n.zhEn("寻路", "Navigation"),
                    nav.routeDescription(), nav.getLastFailureReason(), "");
        }
        return null;
    }

    private boolean runningQueue;
    private int activeQueueEntryIndex = -1;
    private String activeQueueEntryId;
    private String nextRequestedEntryId;
    // 点名启动的任务独立等待，不应顺带启动列表里从未点过开始的任务。
    private final java.util.LinkedHashSet<String> requestedOrders = new java.util.LinkedHashSet<>();

    /** 可无头测试的纯 Java 并发队列派发策略（零 Minecraft 运行时依赖）。 */
    public static final class QueueDispatchLogic {
        public enum EnqueueDecision {
            START_IMMEDIATELY,
            APPEND_TO_RUNNING_QUEUE
        }

        private QueueDispatchLogic() {}

        public static EnqueueDecision decideOnAdd(boolean hasActiveWork) {
            return decideOnAdd(hasActiveWork, 0);
        }

        public static EnqueueDecision decideOnAdd(boolean hasActiveWork, int precedingOrders) {
            return hasActiveWork || precedingOrders > 0
                    ? EnqueueDecision.APPEND_TO_RUNNING_QUEUE : EnqueueDecision.START_IMMEDIATELY;
        }

        /** FIX-009：当已有活动任务处于用户暂停（F6）或熔炉自动挂起态时，恢复指令应原地解除挂起而非销毁重规划。 */
        public static boolean shouldUnpauseInPlaceOnResume(boolean hasActiveRunningJob, boolean isPausedOrSuspended) {
            return hasActiveRunningJob && isPausedOrSuspended;
        }

        /** FIX-009：新任务入队启动前，若当前活动任务正处于熔炉自动挂起态（非用户手动暂停），先自动唤醒其完成收尾并顺延队列。 */
        public static boolean shouldAutoWakeFurnaceSuspendedBeforeEnqueue(boolean hasActiveRunningJob,
                                                                          boolean isFurnaceSuspended,
                                                                          boolean isUserPaused) {
            return hasActiveRunningJob && isFurnaceSuspended && !isUserPaused;
        }

        public static boolean shouldAutoAdvanceAfterCompletion(boolean autoAdvanceEnabled, int remainingQueueSize) {
            return autoAdvanceEnabled && remainingQueueSize > 0;
        }

        public static int nextIndexAfterRemoving(int removedIdx, int newQueueSize) {
            return newQueueSize > 0 ? 0 : -1;
        }

        public static boolean shouldPauseForShortage(boolean planSuccess, boolean hasAutoIndexFallback) {
            return !planSuccess && !hasAutoIndexFallback;
        }

        /**
         * [FIX-030 / BUG-030]：当投影建造（{@code PROJECT}）、精准拆除（{@code MINE}）或直接取存动作运行期间收到 {@code CRAFT} 请求时，
         * 空闲后唤醒待启动的任务。点名启动和全部开始分别选择下一项。
         */
        public static boolean shouldAutoLaunchIdleRunningQueue(boolean runningQueue,
                                                               boolean hasActiveJob,
                                                               boolean hasPendingPlan,
                                                               boolean hasActiveChestIndex,
                                                               boolean isAutoControlActive,
                                                               boolean hasPendingReadyProjectionOrDemolition,
                                                               int queueSize) {
            return runningQueue
                    && !hasActiveJob
                    && !hasPendingPlan
                    && !hasActiveChestIndex
                    && !isAutoControlActive
                    && !hasPendingReadyProjectionOrDemolition
                    && queueSize > 0;
        }
    }

    /** 可无头测试的纯 Java 紧急停止与 GUI 意外关闭自动恢复策略（零 Minecraft / LWJGL 引用）。 */
    public static final class StopAndRecoveryPolicy {
        public static final int MAX_GUI_CLOSED_REPLANS = 1;
        private static final int MAX_GUI_RECOVERIES_PER_ORDER = 12;
        private static final int MAX_MATERIAL_REPLANS = 12;

        private StopAndRecoveryPolicy() {}

        static boolean isChancedShortfall(String message, String reason) {
            return message != null && message.contains("CHANCED_SHORTFALL[")
                    || reason != null && reason.contains("CHANCED_SHORTFALL[");
        }

        public static boolean shouldPauseAutoBuildOnStop(boolean notify,
                                                         boolean hadActiveProjection,
                                                         boolean autoBuildEnabled,
                                                         int projectionCount) {
            return notify && (hadActiveProjection || (autoBuildEnabled && projectionCount > 0));
        }

        public static boolean shouldPauseAutoDemolishOnStop(boolean notify,
                                                            boolean hadActiveDemolition,
                                                            boolean autoDemolishEnabled,
                                                            int demolitionCount) {
            return notify && (hadActiveDemolition || (autoDemolishEnabled && demolitionCount > 0));
        }

        /**
         * [FIX-062 / DOT-STOP-QUEUE]：区分“用户/指令显式取消（{@code STOP}，{@code explicitUserStop == true}）”
         * 与“世界卸载/内部任务切换（{@code stopAll(false)}）”：
         * 显式 {@code STOP} 属于取消当前活动/待规划订单，必须从生产队列移除该活动项且清理其对应恢复快照，杜绝下一单完成后旧单自动幽灵复活。
         */
        public static boolean shouldCancelActiveOrderOnStop(boolean explicitUserStop, boolean wasJobForProjection) {
            return explicitUserStop && !wasJobForProjection;
        }

        /**
         * [FIX-062]：仅在非显式取消的被动中断（如退出世界卸载 {@code stopAll(false)}）时为运行中生产任务写入恢复快照；
         * 用户显式 {@code STOP} 取消时绝不回写恢复记录（手动暂停恢复请走 {@code PAUSE} / {@code pauseActiveJob}）。
         */
        public static boolean shouldPersistRecoverySnapshotOnStop(boolean explicitUserStop,
                                                                  boolean activeJobRunning,
                                                                  boolean wasJobForProjection) {
            return !explicitUserStop && activeJobRunning && !wasJobForProjection;
        }

        /**
         * [FIX-062]：空闲态下通过单目标入口（{@code CRAFT} / {@code startQueueEntry}）启动单个指定条目时不自动开启全队列连排，
         * 仅在繁忙态追加排队或用户显式点击“全部开始（{@code startQueueProduction}）”时才启用队列顺延。
         */
        public static boolean shouldAutoAdvanceAfterSingleEntryStart(boolean alreadyBusy) {
            return alreadyBusy;
        }

        /** 首道工序也允许用新核实的库存差异恢复，整单仍受材料重算次数限制。 */
        public static boolean shouldReplanInputStall(boolean missingInputs, boolean madeProgress, int materialRetries) {
            return shouldReplanInputStall(missingInputs, madeProgress, materialRetries, false);
        }

        public static boolean shouldReplanInputStall(boolean missingInputs, boolean madeProgress, int materialRetries,
                                                     boolean newStockEvidence) {
            return missingInputs && materialRetries < MAX_MATERIAL_REPLANS && (madeProgress || newStockEvidence);
        }

        /** 仅摆料后未出现配方预览时可以重新选路。取货后的入包异常必须保留订单，不能重做原料。 */
        public static boolean shouldReplanMissingCraftPreview(String reason) {
            return reason != null && reason.startsWith("Crafting recipe output did not appear for ");
        }

        public static boolean shouldAutoReplanGuiClosed(String failureText, int alreadyReplannedCount) {
            return shouldAutoReplanGuiClosed(failureText, alreadyReplannedCount, false);
        }

        /** 同一停滞点只恢复一次。重新规划后确实做完了工序，才允许再次处理新的界面故障。 */
        public static boolean shouldAutoReplanGuiClosed(String failureText, int alreadyReplannedCount,
                                                        boolean madeProgress) {
            return failureText != null
                    && (failureText.contains("GUI closed") || failureText.startsWith("Timed out opening GUI of "))
                    && alreadyReplannedCount < MAX_GUI_RECOVERIES_PER_ORDER
                    && (madeProgress || alreadyReplannedCount < MAX_GUI_CLOSED_REPLANS);
        }

        static boolean shouldRecoverDrainCells(ProductionJob job, int retries) {
            return retries < MAX_MATERIAL_REPLANS && !job.cellBootstrapPending()
                    && (job.missingDrainCells() || shouldAutoReplanEmptyFluidCells(job.getFailureReason(), retries));
        }

        /** 旧式机器仅接受明确的输出槽缺容器回报。调度空闲不能证明需要补做。 */
        public static boolean shouldAutoReplanEmptyFluidCells(String failureText, int alreadyReplannedCount) {
            return alreadyReplannedCount < MAX_MATERIAL_REPLANS && failureText != null
                    && failureText.contains(" output tank full of ") && failureText.contains("); out of empty Fluid Cells");
        }

        /**
         * 打水前因背包同步或中途中转导致空桶暂时缺失时，允许重新盘点实时背包与仓储并按剩余目标续产；
         * 若全基地确实缺桶，重规划会直接报出真实缺料而不会无限重试。
         */
        public static boolean shouldAutoReplanMissingWaterContainer(String failureText, int alreadyReplannedCount) {
            return alreadyReplannedCount < MAX_MATERIAL_REPLANS
                    && com.gtnhrts.production.execution.actions.WaterFillAction.PacingPolicy
                            .isMissingEmptyContainerFailure(failureText);
        }

        public static String classifyChatTone(String formattedMsg) {
            if (formattedMsg == null || formattedMsg.isEmpty()) return "accent";
            if (formattedMsg.contains("\u00a7c") || formattedMsg.contains("\u00a74")) return "err";
            if (formattedMsg.contains("\u00a7a") || formattedMsg.contains("\u00a72")) return "ok";
            if (formattedMsg.contains("\u00a7e") || formattedMsg.contains("\u00a76")) return "warn";
            return "accent";
        }
    }

    /** 可无头测试的纯 Java 多组投影方块批量取物计算器（Bug #6 与 #13）。 */
    public static final class ProjectionFetchPlanner {
        public static final int MAX_CHAINED_STOPS = 8;
        public static final double MAX_CHAINED_DIST_BLOCKS = 14.0;
        public static final double MAX_CHAINED_DIST_SQ = MAX_CHAINED_DIST_BLOCKS * MAX_CHAINED_DIST_BLOCKS;

        private ProjectionFetchPlanner() {}

        public static boolean canChainNearbyStorageStop(int currentStops, double distSq, boolean isVirtual) {
            if (currentStops >= MAX_CHAINED_STOPS) return false;
            return isVirtual || distSq <= MAX_CHAINED_DIST_SQ;
        }

        public static Map<ItemKey, Integer> planBatchForContainer(
                ItemKey primaryKey,
                int primaryTotalQueued,
                int primaryAlreadyInInv,
                Map<ItemKey, Integer> extraTotalQueued,
                Map<ItemKey, Integer> currentInvStock,
                Map<ItemKey, Integer> containerStock,
                int freeInvSlots) {
            Map<ItemKey, Integer> batch = new LinkedHashMap<>();
            if (primaryKey == null || containerStock == null || containerStock.isEmpty()) return batch;
            int slotBudget = Math.max(1, freeInvSlots - 2);
            int primaryMaxStack = Math.max(1, ProductionPlanner.estimateMaxStackSize(primaryKey));
            int primaryNeed = Math.max(0, primaryTotalQueued - primaryAlreadyInInv);
            int primaryAvail = countMatchingStatic(containerStock, primaryKey);
            if (primaryNeed > 0 && primaryAvail > 0) {
                int partialRoom = (primaryAlreadyInInv > 0 && primaryMaxStack > 1)
                        ? ((primaryMaxStack - (primaryAlreadyInInv % primaryMaxStack)) % primaryMaxStack)
                        : 0;
                int maxCarry = partialRoom + slotBudget * primaryMaxStack;
                int take = Math.max(1, Math.min(primaryAvail, Math.min(primaryNeed, maxCarry)));
                batch.put(primaryKey, take);
                int extraAbovePartial = Math.max(0, take - partialRoom);
                int slotsUsed = extraAbovePartial > 0 ? ((extraAbovePartial + primaryMaxStack - 1) / primaryMaxStack) : 0;
                slotBudget = Math.max(0, slotBudget - slotsUsed);
            }
            if (slotBudget > 0 && extraTotalQueued != null) {
                for (Map.Entry<ItemKey, Integer> ex : extraTotalQueued.entrySet()) {
                    if (slotBudget <= 0) break;
                    ItemKey k = ex.getKey();
                    if (k == null || k.equals(primaryKey)) continue;
                    int alreadyInv = countMatchingStatic(currentInvStock, k);
                    int needMore = ex.getValue() - alreadyInv;
                    if (needMore <= 0) continue;
                    int avail = countMatchingStatic(containerStock, k);
                    if (avail <= 0) continue;
                    int maxStack = Math.max(1, ProductionPlanner.estimateMaxStackSize(k));
                    int partialRoom = (alreadyInv > 0 && maxStack > 1)
                            ? ((maxStack - (alreadyInv % maxStack)) % maxStack)
                            : 0;
                    int maxCarry = partialRoom + slotBudget * maxStack;
                    int take = Math.min(avail, Math.min(needMore, maxCarry));
                    if (take <= 0) continue;
                    int extraAbovePartial = Math.max(0, take - partialRoom);
                    int slotsNeed = extraAbovePartial > 0 ? ((extraAbovePartial + maxStack - 1) / maxStack) : 0;
                    if (slotsNeed <= slotBudget) {
                        batch.put(k, take);
                        slotBudget -= slotsNeed;
                    }
                }
            }
            return batch;
        }

        private static int countMatchingStatic(Map<ItemKey, Integer> map, ItemKey key) {
            if (map == null || map.isEmpty() || key == null) return 0;
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
                if (e.getValue() > 0 && e.getKey() != null && e.getKey().matches(key)) {
                    sum += e.getValue();
                }
            }
            return sum;
        }
    }

    // 合法生存模式虚影投影自动建造状态
    private GhostProjection activeProjection;
    private IExecutionStep activeProjectionStep;
    private boolean activeJobIsForProjection;
    private int projectionChainFetchCount;
    private final java.util.Set<BlockPos3> projectionVisitedChestsThisTrip = new java.util.HashSet<>();
    private int projectionTickCounter;
    private long lastProjectionScanMs;
    private long lastObservedProjectionAddMs;
    private int projectionBatchWaitTicks;
    /** 放置投影方块后的 GT5u TileEntity 延迟同步观察器，等待 BaseMetaTileEntity.mMetaTileEntity 同步完成后再检测 StructureLib。 */
    private BlockPos3 pendingStructureCheckPos;
    private int pendingStructureCheckTicks;

    // 合法生存模式 RTS 精准拆除队列状态
    private DemolitionManager.DemolitionTarget activeDemolition;
    private IExecutionStep activeDemolitionStep;
    private BlockPos3 lastBlockedDemolition;
    private long lastBlockedDemolitionMs;
    private int lastBlockedDimension;
    private boolean repeatedDemolitionRoute;
    private final Map<String, Long> recentToolFetchMissMs = new java.util.HashMap<>();

    private String lastNotice = "";
    private long lastNoticeTimeMs;
    private BlockPos3 lastLookedStoragePos;
    private boolean wasInWorld;
    private boolean wasManualStorageOpen;
    private final Ae2WindowCache manualMe = new Ae2WindowCache();
    private net.minecraft.inventory.Container manualWindow;
    /** AE2 PacketPickBlock 因缺货未命中后的短暂冷却表，确保立即回退到箱子提取或合成流程。 */
    private final Map<String, Long> recentAe2PickBlockMissMs = new java.util.HashMap<>();

    private TaskManager() {
        ProductionQueue.get().protectExecutingEntries(this::isQuantityLocked);
        ProductionQueue.get().bindRecoveryContext(this::recoveryPinContextFor);
    }

    private ProductionQueue.RecoveryPinContext recoveryPinContextFor(ProductionQueue.QueueEntry row) {
        if (row == null) return null;
        JobRecoveryManager.RecoverySnapshot snap = heldOrders.get(row.entryId);
        if (snap == null) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null) {
                JobRecoveryManager.RecoverySnapshot disk = JobRecoveryManager.get().loadForOrder(mc, row.entryId);
                if (disk != null && row.entryId.equals(disk.entryId) && row.target.equals(disk.target)) {
                    snap = disk;
                }
            }
        }
        if (snap == null || !row.target.equals(snap.target)) return null;
        return new ProductionQueue.RecoveryPinContext(snap.recipePins, snap.confirmedRecipes, snap.committedRecipes);
    }

    public static TaskManager get() {
        return INSTANCE;
    }

    /** Called on the client thread, including after tick() has closed a failed recording. */
    public ProductionRecorder.Archive productionArchive(String type) {
        var scoped = ProductionRecorder.currentArchive();
        if (scoped != null) return scoped;
        if (activeJob == null) return null;
        return switch (type) {
            case "合成执行", "合成异常", "合成连续重试", "合成暂停", "存仓卡顿", "存仓重复空转",
                    "等待排液容器", "物品操作待核对", "无法确认光标来源", "点击异常" -> activeJob.productionArchive();
            default -> null;
        };
    }

    /** Foreground only. A parked worker owns its own starting balance, never the latest checkpoint. */
    public ProductionHud productionHud() {
        if (activeJobIsForProjection || manualInspection()) return null;
        if (activeJob == null) return pendingPlan != null || pendingResumeSnapshot != null ? orderHud(null) : null;
        var plan = activeJob.getPlan();
        var order = activeOrder;
        if (order != null && !order.matchesOrder(activeQueueEntryId == null ? order.entryId : activeQueueEntryId,
                plan.target)) order = null;
        int prior = order == null ? 0 : order.confirmedOutput;
        int total = order == null ? plan.targetCount : order.originalCount;
        try {
            var queue = ProductionQueue.get();
            var row = activeQueueEntryIndex >= 0 && activeQueueEntryIndex < queue.size()
                    ? queue.getEntries().get(activeQueueEntryIndex) : null;
            if (row == null || !row.entryId.equals(activeQueueEntryId)) row = queue.findByEntryId(activeQueueEntryId);
            if (row != null) total = row.isKit() ? 0 : row.getCount();
            return activeJob.hud(prior, total, System.currentTimeMillis(), waitingForPlayer);
        } catch (RuntimeException | LinkageError ignored) {
            return ProductionHud.message(plan.orderName(), 0, 0, false, TaskReport.State.WORKING, "",
                    RtsI18n.zhEn("正在核对收货", "Checking receipts"));
        }
    }

    private ProductionHud lastOrderHud;

    /** Keep queue planning and a retained order on the same two-line surface. */
    public ProductionHud orderHud(TaskReport report) {
        if (activeJob != null || activeJobIsForProjection || manualInspection()) return null;
        if (pendingPlan != null || pendingResumeSnapshot != null) {
            var saved = pendingPlan == null ? pendingResumeSnapshot : pendingPlan.recovery;
            var row = pendingPlan == null ? null : pendingPlan.entry;
            ItemKey target = pendingPlan == null ? saved.target : pendingPlan.target;
            if (target == null) return null;
            int goal = row != null ? (row.isKit() ? 0 : row.getCount()) : saved == null
                    || ProductionQueue.isKit(saved.recipePins) ? 0 : saved.originalCount;
            if (!preparationPaused && waitingForPlayer) return ProductionHud.waiting(target.displayName,
                    saved == null ? 0 : saved.confirmedOutput, goal, ProductionHud.liquid(target));
            var station = activeCleanupOrRecovery == null ? null : activeCleanupOrRecovery.visitingMachine();
            boolean physical = ProductionHud.physical(station);
            return new ProductionHud(target.displayName, saved == null ? 0 : saved.confirmedOutput, goal,
                    ProductionHud.liquid(target), -1, preparationPaused ? TaskReport.State.PAUSED : TaskReport.State.WORKING,
                    physical ? station.displayName : "", physical ? station.getTelemetryPos() : null,
                    (preparationPaused ? RtsI18n.zhEn("已暂停 · ", "Paused · ") : "")
                            + shortageText(row == null ? null : row.entryId,
                            activeChestIndex != null ? activeChestIndex.progressLabel()
                            : activeCleanupOrRecovery != null ? RtsI18n.zhEn("正在核对收货", "Checking receipts")
                            : RtsI18n.zhEn("正在备料", "Preparing materials")), 0, false, -1, false);
        }
        var stopped = stoppedReport.orderFor(report);
        if (stopped == null) return report == null && System.currentTimeMillis() - lastNoticeTimeMs < 10000
                ? lastOrderHud : null;
        var row = ProductionQueue.get().findByEntryId(stopped.entry());
        if (row == null) return null;
        var saved = heldOrders.get(stopped.entry());
        return ProductionHud.message(row.target.displayName, saved == null ? 0 : saved.confirmedOutput,
                row.isKit() ? 0 : row.getCount(), ProductionHud.liquid(row.target), report.state(),
                stopped.machine(), shortageText(stopped.entry(), stopped.guidance()));
    }

    public BlockPos3 renderTarget(boolean route, Minecraft mc) {
        if (manualInspection()) return inspectionHighlight(false);
        if (!activeJobIsForProjection && (activeJob != null || pendingPlan != null || pendingResumeSnapshot != null)) {
            if (mc == null || mc.theWorld == null || mc.thePlayer == null
                    || tracedWorld != null && (mc.theWorld != tracedWorld || mc.thePlayer != tracedPlayer
                    || mc.thePlayer.dimension != tracedDimension)) return null;
            var hud = productionHud();
            return hud == null ? null : hud.controller();
        }
        return route ? getHighlightedTarget() : inspectionHighlight(false);
    }

    public ProductionJob getActiveJob() {
        return activeJob;
    }

    /** 只有已经核实的普通仓储取存改变旧库存，产线收货由各自工序结算。 */
    public void outputChestTransfer(BlockPos3 pos, BlockPos3 partner, ItemKey item, int moved) {
        var runs = new java.util.LinkedHashSet<ActiveMachineRun>();
        if (activeJob != null) runs.addAll(activeJob.recoveryRuns());
        schedule.addMachineRunsTo(runs);
        for (var run : runs) run.outputChestTransfer(pos, partner, item, moved);
    }

    public ProductionJob jobFor(ProductionQueue.QueueEntry row) {
        if (row == null) return null;
        if (row.entryId.equals(activeQueueEntryId)) return activeJob;
        var worker = schedule.get(row.entryId);
        return worker != null && worker.job().started() ? worker.job() : null;
    }

    public String heldReason(String id) { return schedule.reason(id); }

    public boolean userPaused(String id) { return schedule.paused(id); }

    public ProductionTimeline orderProgress(ProductionPlan plan) {
        if (plan == null) return null;
        return activeJob != null && activeJob.getPlan() == plan ? activeJob.timeline() : schedule.progress(plan);
    }

    public boolean keepExecutionTree(ProductionQueue.QueueEntry row) {
        return row != null && (isExecutingEntry(row) || schedule.hasPausedTree(row));
    }

    public boolean plannedForQueue(String id) { return schedule.get(id) != null; }

    public boolean foreground(ProductionQueue.QueueEntry row) {
        return row != null && row.entryId.equals(activeQueueEntryId) && activeJob != null;
    }

    public GhostProjection getActiveProjection() {
        return activeProjection;
    }

    public DemolitionManager.DemolitionTarget getActiveDemolition() {
        return activeDemolition;
    }

    /** 终端草稿尚未入队，扣除正在执行的其他单的净需求。暂停订单只保留原机。 */
    public void reserveForPreview(Map<ItemKey, Integer> stock, String id) {
        if (activeJob != null && !activeJob.isUserPaused() && !java.util.Objects.equals(id, activeQueueEntryId))
            ProductionQueue.deductBaseResources(stock, activeJob.outstanding());
        if (runningQueue) schedule.reserveEarlier(stock, queueIds(), id);
    }

    public boolean isRunningQueue() {
        return runningQueue;
    }

    /** 已经在投料的订单仍按开工时的计划执行，不能让界面显示成刚选的新路线。 */
    public boolean isExecutingEntry(ProductionQueue.QueueEntry row) {
        return row != null && (foreground(row) || plannedForQueue(row.entryId)
                || pendingPlan != null && pendingPlan.entry == row
                || pendingResumeSnapshot != null && row.entryId.equals(pendingResumeSnapshot.entryId));
    }

    /** 运行中的行禁止隐式合并、重排或覆盖执行计划。显式改总量走 reviseOrderTotal。 */
    public boolean isQuantityLocked(ProductionQueue.QueueEntry row) {
        return row != null && (isExecutingEntry(row) || heldOrders.containsKey(row.entryId));
    }

    public boolean reviseOrderTotal(String id, int total) {
        var queue = ProductionQueue.get();
        var row = queue.findByEntryId(id);
        if (row == null || !queue.reviseOrderTotal(id, total)) return false;
        if (pendingPlan != null && pendingPlan.entry == row) {
            pendingPlan.cancel();
            pendingPlan.result = null;
            pendingPlan.retries = 0;
        }
        // Do not rewrite activeOrder.originalCount here. Its difference from the
        // current plan size is the carry-over from previous, already delivered batches.
        if (activeJob != null && !activeJobIsForProjection && id.equals(activeQueueEntryId))
            rememberOrder(Minecraft.getMinecraft(), checkpointJob());
        return true;
    }

    public static boolean isReservedProductionHotbarSlot(int slot) {
        return ProductionHotbar.isReserved(slot);
    }

    /** 中断订单仍可能按原仓室清账，恢复流程和直接取存同样持有设备。 */
    public boolean hasWorkspaceOperations() {
        return hasActiveWorkspaceOperation()
                || heldOrders.values().stream().anyMatch(JobRecoveryManager.RecoverySnapshot::needsHarvest);
    }

    public boolean hasActiveWorkspaceOperation() {
        return activeJob != null || pendingPlan != null || activeCleanupOrRecovery != null || activeChestIndex != null
                || activeDirectFetch != null || activeDirectDeposit != null || activeDirectPut != null || backpackTask != null
                || pendingResumeSnapshot != null;
    }

    public boolean isProductionControlActive() {
        if (preparationPaused) return false;
        return pendingPlan != null || pendingResumeSnapshot != null || (activeJob != null && activeJob.getState() == ProductionJob.State.RUNNING
                && !activeJob.isPausedOrSuspended()) || (activeChestIndex != null && !activeChestIndex.isDone());
    }

    boolean isContainerAutomationActive() {
        return MachinePower.visiting() || isProductionControlActive() || isBlueprintConfigActive() || activeDirectFetch != null
                || activeDirectDeposit != null || activeCleanupOrRecovery != null || activeDirectPut != null || backpackTask != null
                || BotaniaAutoController.get().isActive()
                || BloodMagicAutoController.get().isActive()
                || Tc4CrucibleAutoController.get().isActive()
                || Tc4InfusionAutoController.get().isActive();
    }

    /** 当自动生产任务、投影建造、精准拆除、箱子索引扫描、恢复/清理、打草刷种或自动寻路任一处于运行态时返回 true。 */
    public boolean isAutoControlActive() {
        return hasTaskAutomationActive()
                || AutoSleepController.get().isActive()
                || NavigationEngine.get().isBusy();
    }

    private boolean hasTaskAutomationActive() {
        return MachinePower.visiting() || isProductionControlActive()
                || hasNonProductionAutomationActive();
    }

    private boolean hasNonProductionAutomationActive() {
        return PuzzleController.get().running()
                || activeProjectionStep != null
                || activeDemolitionStep != null
                || pendingStructureCheckPos != null
                || activeCleanupOrRecovery != null
                || activeDirectFetch != null
                || activeDirectDeposit != null
                || backpackTask != null
                || activeDirectPut != null
                || activeDirectConnect != null
                || activeDirectMine != null
                || activeBlueprintRead != null
                || activeDirectUse != null
                || activeDirectStructureBuild != null
                || CropsNhAutoController.get().isActive()
                || BeeBreedingAutoController.get().isActive()
                || BotaniaAutoController.get().isActive()
                || BloodMagicAutoController.get().isActive()
                || Tc4CrucibleAutoController.get().isActive()
                || Tc4InfusionAutoController.get().isActive()
                || MiningManager.get().surfaceOil().moving()
                || MiningManager.get().getMiner().isActive();
    }

    /** 生产任务在后台等待机器加工或已挂起/暂停时，不阻止夜间自动找床睡眠。 */
    private boolean isBusyForAutoSleep() {
        boolean productionBusy = pendingPlan != null
                || pendingResumeSnapshot != null
                || (activeChestIndex != null && !activeChestIndex.isDone())
                || (activeJob != null && !activeJob.isIdleForAutoSleep());
        boolean taskBusy = productionBusy || hasNonProductionAutomationActive();
        if (AutoSleepController.get().isActive()) {
            return taskBusy;
        }
        return taskBusy || NavigationEngine.get().isBusy();
    }

    /** 当生产任务处于用户手动暂停（F6）或等待熔炉烧制自动挂起状态时返回 true（Bug #15）。 */
    public boolean hasPausedOrSuspendedJob() {
        return preparationPaused || activeJob != null && activeJob.isPausedOrSuspended();
    }

    /**
     * [FIX-062]：显式暂停当前运行中的生产任务（保留队列条目并持久化断点恢复快照，供后续 {@code RESUME} 续跑，严格区别于 {@code STOP} 取消）。
     */
    public boolean pauseActiveJob() {
        Minecraft mc = Minecraft.getMinecraft();
        if (activeJob == null || activeJob.getState() != ProductionJob.State.RUNNING) {
            return false;
        }
        if (!activeJob.isUserPaused()) {
            if (waitForMoldBeforePause()) return true;
            if (activeJob.getState() == ProductionJob.State.RUNNING) {
                FailureLog.record(mc, "手动暂停", FailureLog.describe(activeJob::diagnosticContext),
                        "用户暂停运行中任务（附当前状态快照）");
            }
            activeJob.pauseByUser(mc);
        }
        rememberPause(mc);
        String msg = RtsI18n.zhEn("任务已暂停：", "Task paused: ") + activeJob.getPlan().target.displayName;
        setNotice(msg);
        GtnhRtsMod.LOG.info("[GTNH-RTS] {}", msg);
        return true;
    }

    /**
     * 统一的 F6 / KEY_STOP_ALL 快捷键状态切换逻辑（Bug #15）：
     * <ul>
     *   <li>{@link ProductionJob} 正在运行 -> 优雅暂停（保持燃烧中的熔炉继续工作，释放鼠标与视角控制）</li>
     *   <li>{@link ProductionJob} 处于暂停或熔炉挂起状态 -> 立即恢复运行</li>
     *   <li>其他自动化任务正在运行（投影建造/刷种等）-> 干净地停止</li>
     *   <li>当前空闲且存在可恢复的中断生产任务 -> 恢复中断的生产任务</li>
     *   <li>当前空闲且生产队列中有待办项 -> 启动生产队列</li>
     * </ul>
     */
    public String togglePauseOrStopFromHotkey() {
        Minecraft mc = Minecraft.getMinecraft();
        String keyLbl = RtsKeyHandler.stopAllKeyLabel();
        if (activeJob == null && !activeJobIsForProjection && (pendingPlan != null || pendingResumeSnapshot != null)) {
            preparationPaused = !preparationPaused;
            if (preparationPaused) NavigationEngine.get().cancel();
            else if (pendingPlan != null && (activeChestIndex != null || activeCleanupOrRecovery != null
                    && activeCleanupOrRecovery.findingMaterials() && !activeCleanupOrRecovery.unsettledMove())) {
                if (activeChestIndex != null) {
                    activeChestIndex.cancel(mc);
                    activeChestIndex = null;
                } else {
                    activeCleanupOrRecovery.cancel(mc);
                    activeCleanupOrRecovery = null;
                }
                pendingPlan.checkedStock.remove(pendingPlan.checking);
                pendingPlan.unverified.remove(pendingPlan.checking);
            }
            setNotice(preparationPaused ? RtsI18n.zhEn("任务已暂停", "Task paused") : RtsI18n.zhEn("已继续任务", "Resumed"));
            return getLastNotice();
        }
        if (activeJob != null && activeJob.getState() == ProductionJob.State.RUNNING) {
            if (activeJob.isPausedOrSuspended()) {
                if (ClickReceipts.live().unsettled() && activeJob.isUserPaused()) {
                    // 继续前补采最后一次背包变化。原点击结算前仍不允许任何新派工。
                    observePaused(mc);
                    schedule.resume(activeQueueEntryId);
                } else if (!canResumeOrder() || refreshPausedOrder(mc)) return getLastNotice();
                activeJob.resumeFromPause(mc);
                String msg = RtsI18n.zhEn("已继续任务：", "Resumed task: ") + activeJob.getPlan().target.displayName;
                setNotice(msg);
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("任务已继续", "Task Resumed"), activeJob.getPlan().target.displayName, "ok");
                com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(msg, "ok", true);
                GtnhRtsMod.LOG.info("[GTNH-RTS] {}", msg);
                return msg;
            } else {
                if (waitForMoldBeforePause()) return getLastNotice();
                if (activeJob.getState() == ProductionJob.State.RUNNING) {
                    FailureLog.record(mc, "手动暂停", FailureLog.describe(activeJob::diagnosticContext),
                            "用户快捷键暂停运行中任务（附当前状态快照）");
                }
                activeJob.pauseByUser(mc);
                rememberPause(mc);
                String msg = RtsI18n.zhEn(
                        "任务已暂停 · 按 [" + keyLbl + "] 继续（Shift+" + keyLbl + " 彻底停止）",
                        "Task paused · Press [" + keyLbl + "] to resume (Shift+" + keyLbl + " to hard stop)");
                setNotice(msg);
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("任务已暂停", "Task Paused"),
                        RtsI18n.zhEn("按 [" + keyLbl + "] 继续", "Press [" + keyLbl + "] to resume"), "warn");
                com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(msg, "warn", true);
                GtnhRtsMod.LOG.info("[GTNH-RTS] {}", msg);
                return msg;
            }
        }
        boolean projOrDemoQueued = (ProjectionManager.get().isAutoBuildEnabled() && !ProjectionManager.get().isEmpty())
                || (DemolitionManager.get().isAutoDemolishEnabled()
                        && !DemolitionManager.get().isEmpty());
        if (isAutoControlActive() || projOrDemoQueued) {
            stopAll(true);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("一键急停", "Emergency Stop"),
                    RtsI18n.zhEn("自动化已暂停/停止 · 按[" + keyLbl + "]可恢复",
                            "Automation paused/stopped · Press [" + keyLbl + "] to recover"), "err");
            return RtsI18n.zhEn("自动化已停止", "Automation stopped");
        }
        if (hasRecoverableJob()) {
            boolean ok = resumeInterruptedJob();
            if (!ok && getLastNotice() != null && !getLastNotice().isBlank()) return getLastNotice();
            String msg = ok
                    ? RtsI18n.zhEn("已继续上次合成", "Resumed interrupted production job")
                    : RtsI18n.zhEn("无法恢复中断任务", "Cannot resume interrupted job");
            MuoniumIslandBridge.publishNotice(
                    ok ? RtsI18n.zhEn("任务已恢复", "Job Resumed") : RtsI18n.zhEn("恢复失败", "Recovery Failed"),
                    msg, ok ? "ok" : "warn");
            return msg;
        }
        if (!ProductionQueue.get().isEmpty()) {
            boolean ok = startQueueProduction();
            return ok
                    ? RtsI18n.zhEn("已开始按顺序合成", "Started production queue")
                    : RtsI18n.zhEn("暂时无法开始合成", "Cannot start production queue");
        }
        return "";
    }

    public boolean hasRecoverableJob() {
        Minecraft mc = Minecraft.getMinecraft();
        return activeJob == null && JobRecoveryManager.get().hasRecoverable(mc);
    }

    public String getRecoverySummary() {
        JobRecoveryManager.RecoverySnapshot snap = JobRecoveryManager.get().load(Minecraft.getMinecraft());
        if (snap == null) return "";
        snap = currentTotal(snap);
        int rem = snap.computeRemaining(JobRecoveryManager.countTargetInInventory(Minecraft.getMinecraft(), snap.target));
        return rem + "/" + snap.originalCount + "x " + snap.target.displayName;
    }

    private boolean canResumeOrder() {
        if (!ClickReceipts.live().unsettled()) return true;
        setNotice(RtsI18n.zhEn("上次点击仍在等待核对，请稍后继续", "Waiting for the previous click. Resume after verification."));
        return false;
    }

    public JobRecoveryManager.RecoverySnapshot pendingDelivery(String id) {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || activeJobIsForProjection
                || pendingPlan != null || pendingResumeSnapshot != null || activeCleanupOrRecovery != null) return null;
        var saved = id == null ? JobRecoveryManager.get().load(mc) : heldOrders.get(id);
        if (saved == null && id != null) saved = JobRecoveryManager.get().loadForOrder(mc, id);
        if (saved == null || !saved.awaitsDelivery()) return null;
        if (activeJob != null && (!activeJob.isUserPaused() || activeOrder == null
                || !saved.matchesOrder(activeOrder.entryId, activeOrder.target))) return null;
        return saved;
    }

    /** The player certifies only the already-fed batches shown in the dialog. Never discard
     * unrelated machines, liquid returns or an outstanding transfer to unlock an order. */
    public boolean confirmManualDelivery(JobRecoveryManager.RecoverySnapshot saved) {
        Minecraft mc = Minecraft.getMinecraft();
        if (saved == null || saved != pendingDelivery(saved.entryId) || !canResumeOrder()
                || ManualDelivery.live().awaiting() || mc.thePlayer.inventory.getItemStack() != null
                || HeadlessContainerHelper.shouldYieldContainerActions(mc) || schedule.hasWorkers()
                || ServerUtilitiesClaims.checkingStations() || !ServerUtilitiesClaims.blockedReason().isEmpty()) return false;
        if (activeJob != null) {
            if (!activeJob.lineTransfersSettled() || !checkpointJob().pendingDeliveries.equals(saved.pendingDeliveries))
                return false;
            activeJob.closeRecording(mc, "REPLANNED");
            activeJob.cancel(mc);
            activeJob = null;
            NavigationEngine.get().cancel();
        } else if (terminalBusy()) return false;
        var updated = currentTotal(saved).deliveriesReceived();
        schedule.resume(saved.entryId);
        runningQueue = updated.queueMode;
        resetOrderRetries();
        rememberOrder(mc, updated);
        return beginRecovery(mc, updated);
    }

    public boolean resumeInterruptedJob() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (preparationPaused) {
            togglePauseOrStopFromHotkey();
            return !preparationPaused;
        }
        if (activeJob != null && activeJob.isUserPaused() && ClickReceipts.live().unsettled()) {
            togglePauseOrStopFromHotkey();
            return !activeJob.isUserPaused();
        }
        if (!canResumeOrder() || pendingPlan != null || pendingResumeSnapshot != null) return false;
        // 用户暂停后重新核对库存；仍在烧制或并行加工的任务保留原调度。
        if (QueueDispatchLogic.shouldUnpauseInPlaceOnResume(
                activeJob != null && activeJob.getState() == ProductionJob.State.RUNNING,
                activeJob != null && activeJob.isPausedOrSuspended())) {
            if (refreshPausedOrder(mc)) return true;
            activeJob.resumeFromPause(mc);
            String msg = RtsI18n.zhEn("已继续任务：", "Resumed task: ") + activeJob.getPlan().target.displayName;
            setNotice(msg);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("任务已继续", "Task Resumed"), activeJob.getPlan().target.displayName, "ok");
            sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
            GtnhRtsMod.LOG.info("[GTNH-RTS] {}", msg);
            return true;
        }
        if (activeJob != null) return false;
        JobRecoveryManager.RecoverySnapshot snap = JobRecoveryManager.get().load(mc);
        if (snap == null) {
            setNotice(RtsI18n.tr("gtnhrts.recovery.none", "No interrupted job to recover"));
            return false;
        }
        stopAll(false);
        schedule.resume(snap.entryId);
        runningQueue = snap.queueMode;
        return beginRecovery(mc, snap);
    }

    /** 新单、人工恢复或结束时重置。自动重算要保留整单的尝试次数和已核实的缺口。 */
    private void resetOrderRetries() {
        replanningReport = null;
        activeJobAutoReplanCount = 0;
        activeJobChancedReplanCount = 0;
        activeJobGuiClosedReplanCount = 0;
        reviewedShortfalls.clear();
    }

    private boolean waitForMoldBeforePause() {
        if (!activeJob.deferPauseForMold()) return false;
        String msg = RtsI18n.zhEn("固化器正在按量加工，安全停机后暂停", "Will pause once casting can safely stop");
        setNotice(msg);
        com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(msg, "warn", true);
        return true;
    }

    private void observePaused(Minecraft mc) {
        activeJob.observePausedMachines(System.currentTimeMillis());
        // 未决的物品由原动作核对，其他工序的手动转移仍要在暂停期间记下。
        boolean changed = activeJob.observeManualOutput(mc);
        if (activeOrder != null && (activeJob.observePausedSupply(mc, activeOrder.intermediates) || changed))
            rememberOrder(mc, checkpointJob());
    }

    private boolean refreshPausedOrder(Minecraft mc) {
        schedule.resume(activeQueueEntryId);
        if (!activeJobIsForProjection && activeJob.isUserPaused()) observePaused(mc);
        // The output may have been collected while the live job was paused.
        var saved = activeOrder == null ? null : pendingDelivery(activeOrder.entryId);
        if (saved != null && saved.pendingDeliveries.stream().allMatch(d -> missingDelivery(mc, d) == 0)
                && (confirmManualDelivery(saved) || activeJob == null)) return true;
        if (activeJob.hasManualCompletion()) return false;
        if (!activeJob.canRefreshPausedPlan()) {
            var supplied = activeJob.suppliedIntermediate(mc);
            if (supplied == null || activeJobIsForProjection || activeOrder == null) return false;
            GtnhRtsMod.LOG.info("[Resume] Player supplied {}, recalculating remaining stages", supplied);
        }
        resetOrderRetries();
        retryFromInventory(mc);
        return true; // 旧任务已经交给恢复流程，即使仍需手动核对也不能恢复原动作。
    }

    private boolean pausedProduction() {
        return activeJob != null && activeJob.isUserPaused() && !activeJobIsForProjection && activeQueueEntryId != null;
    }

    private void rememberPause(Minecraft mc) {
        if (activeJobIsForProjection) return;
        if (activeQueueEntryId != null) schedule.pause(activeQueueEntryId, activeJob);
        rememberOrder(mc, checkpointJob());
    }

    private void rememberOrder(Minecraft mc, JobRecoveryManager.RecoverySnapshot snap) {
        if (snap.entryId != null) heldOrders.put(snap.entryId, snap);
        if (snap.entryId != null && (runningQueue || schedule.paused(snap.entryId)))
            JobRecoveryManager.get().saveParked(mc, snap);
        JobRecoveryManager.get().saveSnapshotDirect(mc, snap);
    }

    private JobRecoveryManager.RecoverySnapshot checkpointJob() {
        Minecraft mc = Minecraft.getMinecraft();
        var checkpoint = activeOrder.checkpointJob(mc, runningQueue, activeJob);
        return activeJob.isPausedOrSuspended() && !activeJobIsForProjection && !checkpoint.pendingDeliveries.isEmpty()
                ? checkpoint.preserveDeliveries(JobRecoveryManager.get().loadForOrder(mc, checkpoint.entryId)) : checkpoint;
    }

    private boolean retryFromInventory(Minecraft mc) {
        return retryFromInventory(mc, null);
    }

    private boolean retryFromInventory(Minecraft mc, ItemKey chancedOutput) {
        var snap = checkpointJob().retryChancedOutput(chancedOutput);
        if (!activeJobIsForProjection) rememberOrder(mc, snap);
        else if (activeProjection != null && snap.needsHarvest()) pendingHarvests.put(activeProjection, snap);
        activeJob.closeRecording(mc, "REPLANNED");
        activeJob.cancel(mc);
        activeJob = null;
        NavigationEngine.get().cancel();
        return beginRecovery(mc, snap);
    }

    private static JobRecoveryManager.RecoverySnapshot currentTotal(JobRecoveryManager.RecoverySnapshot snap) {
        var owner = ProductionQueue.get().findByEntryId(snap.entryId);
        return owner != null && owner.target.equals(snap.target) && owner.getCount() != snap.originalCount
                ? snap.forEntry(owner.getCount(), snap.recipePins) : snap;
    }

    private static int missingDelivery(Minecraft mc, JobRecoveryManager.Delivery delivery) {
        return delivery.missing(JobRecoveryManager.countTargetInInventory(mc, delivery.item()),
                pos -> ManualDelivery.permitted(mc, pos, delivery.item()));
    }

    private boolean beginRecovery(Minecraft mc, JobRecoveryManager.RecoverySnapshot snap) {
        snap = currentTotal(snap);
        StorageAccessConfig.get().beginProductionRange(InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        stoppedReport.clear();
        if (HeadlessContainerHelper.shouldYieldContainerActions(mc) || mc.thePlayer.inventory.getItemStack() != null
                || ManualDelivery.live().awaiting()) {
            pendingResumeSnapshot = snap;
            setNotice(RtsI18n.zhEn("等待玩家完成容器操作后继续核对", "Waiting for inventory interaction to finish"));
            return true;
        }
        // 不在重连的空范围里核销交付、回收在途产物或改写原单。
        if (ServerUtilitiesClaims.checkingStations() || (!snap.liveIn(mc) || StorageAccessConfig.get().workChunks().usesClaims())
                && ClientWarmupManager.get().isStationScanPending()) {
            pendingResumeSnapshot = snap;
            setNotice(waitingForArea(snap.target, snap.originalCount).step());
            return true;
        }
        if ((!snap.pendingDeliveries.isEmpty() || !snap.inFlightMachines.isEmpty() || snap.hasPendingReturns())
                && !ServerUtilitiesClaims.blockedReason().isEmpty()) {
            holdForArea(mc, snap, snap.target, snap.originalCount, snap.entryId);
            return false;
        }
        for (var delivery : snap.pendingDeliveries) {
            int missing = missingDelivery(mc, delivery);
            if (missing <= 0) continue;
            var run = ClickReceipts.live().unsettled() ? null : snap.nextPickup(mc, delivery, missing);
            if (run != null) {
                pendingResumeSnapshot = snap;
                activeCleanupOrRecovery = MachineRecoveryHarvestAction.collectLine(run, delivery.item());
                setNotice(RtsI18n.zhEn("按投料前记录续收 ", "Checking original output port · ") + delivery.line());
                return true;
            }
            String msg = RtsI18n.zhEn("产线待收。取入背包或存入可核对的仓储，已收完可在总览确认收货。 ",
                    "Collect into inventory or verified storage. If already collected, confirm in Overview. ")
                    + delivery.line() + " · " + delivery.item().displayName + " ×" + missing
                    + snap.transfers().outputHint(delivery.item());
            if (activeJobIsForProjection) releaseCraftProjection(msg);
            else {
                rememberOrder(mc, snap);
                holdOrder(ProductionQueue.get().findByEntryId(snap.entryId), msg, null);
            }
            activeQueueEntryId = null;
            activeQueueEntryIndex = -1;
            setNotice(msg);
            if (!activeJobIsForProjection) lastOrderHud = ProductionHud.message(snap.target.displayName,
                    snap.confirmedOutput, snap.originalCount, ProductionHud.liquid(snap.target),
                    TaskReport.State.HELD, delivery.line(), RtsI18n.zhEn("请收货后在总览确认", "Collect and confirm in Overview"));
            sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + msg);
            return false;
        }
        if (!snap.pendingDeliveries.isEmpty()) {
            snap = snap.deliveriesReceived();
            if (!activeJobIsForProjection) rememberOrder(mc, snap);
        }
        if (!snap.inFlightMachines.isEmpty() || snap.hasPendingReturns()) {
            if (!snap.liveIn(mc)) StationRegistry.get().scanAroundPlayer();
            pendingResumeSnapshot = snap;
            activeCleanupOrRecovery = new MachineRecoveryHarvestAction(snap);
            if (runningQueue)
                activeCleanupOrRecovery.reserveForOtherOrders(schedule.context(queueIds(), snap.entryId).others());
            String msg = RtsI18n.trf("gtnhrts.recovery.harvesting",
                    "Recovering interrupted %dx %s: harvesting %d in-flight machine(s)...",
                    snap.originalCount, snap.target.displayName, snap.inFlightMachines.size());
            setNotice(msg);
            sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + msg);
            return true;
        }
        return finishResumeAfterHarvest(mc, snap);
    }

    private boolean finishResumeAfterHarvest(Minecraft mc, JobRecoveryManager.RecoverySnapshot snap) {
        if (mc == null || mc.thePlayer == null || snap == null) return false;
        ProductionQueue.QueueEntry entry = ProductionQueue.get().findByEntryId(snap.entryId);
        GhostProjection ghost = activeJobIsForProjection ? activeProjection : null;
        if (ghost != null) pendingHarvests.remove(ghost);
        else {
            snap = snap.afterHarvest(JobRecoveryManager.countTargetInInventory(mc, snap.target))
                    .checkpoint(runningQueue, Collections.emptyList(), System.currentTimeMillis());
            rememberOrder(mc, snap);
        }
        pendingPlan = new PendingQueuePlan(mc, entry, ghost, snap, snap.originalCount);
        if (!snap.liveIn(mc)) ClientWarmupManager.get().requestStationScan(mc);
        setNotice(RtsI18n.zhEn("正在核对库存和剩余工序 ", "Rechecking stock and remaining stages for ") + snap.target.displayName);
        return true;
    }

    private void applyRecoveryPlan(Minecraft mc, PendingQueuePlan request, ProductionPlan plan, int index) {
        plan = request.display(request.recovery.entryId, plan);
        if (request.entry != null) request.entry.setLastPlan(plan);
        if (!plan.success) {
            if (request.entry != null) {
                ProductionQueue.get().setSelectedIndex(index);
                ProductionQueue.get().setLastDiagnosticPlan(request.entry, plan);
            }
            String reason = request.shortage(request.recovery.entryId, plan);
            if (!request.recovery.committedRecipes.isEmpty() && !request.limits.containsKey(plan)
                    && !request.unverified.containsKey(request.recovery.entryId)) reason = TaskReport.resumeBlocker(plan);
            if (request.previousInputStall != null) {
                reason += RtsI18n.zhEn(" 上次中断时，", " At the last interruption, ") + request.previousInputStall;
            }
            planningFailed(request, reason, null, plan);
            return;
        }
        activeQueueEntryIndex = index;
        activeQueueEntryId = request.entry == null ? null : request.entry.entryId;
        activeJobIsForProjection = false;
        java.util.Set<String> clearedKeys = request.entry == null
                ? Collections.emptySet() : request.entry.clearedRouteKeys();
        var branches = JobRecoveryManager.planBranches(plan, request.pins);
        Map<String, String> committed = JobRecoveryManager.mergeCommittedRecipes(
                request.recovery.committedRecipes,
                branches.committed(),
                request.pins,
                clearedKeys);
        // 本轮试算用的 pins 还包含自动承诺。分开保存，避免下一次欠产把旧承诺当作手选。
        var savedPins = ProductionQueue.get().resolveRecoveryPins(request.entry, request.recovery.recipePins,
                Map.of(), Map.of());
        activeOrder = request.recovery.forEntry(request.entry == null ? request.recovery.originalCount
                : request.entry.getCount(), savedPins, committed);
        if (request.entry != null && !clearedKeys.isEmpty()) {
            request.entry.clearRouteClearMarks();
            ProductionQueue.get().flushQueue();
        }
        if (request.entry != null && ProductionQueue.get().getLastDiagnosticEntry() == request.entry)
            ProductionQueue.get().clearLastDiagnosticPlan();
        replanningReport = null;
        activeJob = new ProductionJob(plan, activeOrder.confirmedRecipes, activeOrder.returns, branches.mixed());
        activeJob.setPlanSource(planSource(request));
        activeJob.recordProduction(mc, activeOrder.entryId, activeOrder.originalCount, request.plannedStations,
                request.recovery != null, request.projection != null);
        rememberOrder(mc, checkpointJob());
        String msg = RtsI18n.trf("gtnhrts.recovery.resumed",
                "Resumed %s: %d/%d remaining (%d stages replanned)",
                plan.orderName(), request.count, activeOrder.originalCount, plan.stages.size());
        setNotice(msg);
        sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
    }

    /** 特性 5：按需一键清空世界中指定机器/工作站内所有非编程电路的残留物品与流体。 */
    public boolean cleanupStation(WorldStation station) {
        if (station == null || StationRegistry.get().getRecoveryStation(station.pos) == null) return false;
        stopAll(false);
        pendingResumeSnapshot = null;
        activeCleanupOrRecovery = new MachineRecoveryHarvestAction(
                Collections.singletonList(station.pos), false);
        setNotice(RtsI18n.trf("gtnhrts.cleanup.starting", "Cleaning residual items/fluids from %s...", station.displayName));
        return true;
    }

    public boolean terminalBusy() {
        return isAutoControlActive() || hasPausedOrSuspendedJob() || hasPendingReadyProjectionOrDemolition();
    }

    public boolean unloadBackpack(BackpackStorageBridge.CarriedBackpack bag) {
        if (terminalBusy() || !RtsConfig.backpacks.allows(bag.model, 0)) return false;
        StationRegistry.get().scanAroundPlayer();
        backpackTask = new BackpackTask(List.of(bag), true);
        return true;
    }

    public boolean startOrePacking(List<BackpackStorageBridge.CarriedBackpack> bags) {
        if (bags.isEmpty() || isContainerAutomationActive() || !MiningManager.get().getMiner().isActive()) return false;
        backpackTask = new BackpackTask(bags, false);
        return true;
    }

    public boolean packingOres() { return backpackTask != null && backpackTask.mining(); }

    public void cancelPacking(Minecraft mc) {
        if (packingOres()) {
            backpackTask.cancel(mc);
            backpackTask = null;
        }
    }

    /** 终端只投递玩家点中的那一格，留给执行动作再次核对物品与仓储权限。 */
    public boolean depositTerminalSlot(int slot, ItemStack expected) {
        return depositTerminalSlot(slot, expected, false);
    }

    /** 仅卸掉所选的一件容器中的流体，空容器留在玩家背包。 */
    public boolean depositTerminalFluid(int slot, ItemStack expected) {
        return depositTerminalSlot(slot, expected, true);
    }

    public int terminalDepositCount() {
        return terminalDeposits == null ? 0 : terminalDeposits.size();
    }

    private boolean depositTerminalSlot(int slot, ItemStack expected, boolean drain) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null || slot < 0 || slot >= 36
                || expected == null || !ItemStack.areItemStacksEqual(expected, mc.thePlayer.inventory.mainInventory[slot]))
            return false;
        if (terminalDeposits != null) {
            // 前一项可能正在点击或拿着物品。这里只记下请求，不碰窗口和光标。
            if (terminalDeposits.stream().anyMatch(d -> d.slot == slot)) {
                setNotice(RtsI18n.zhEn("该格已在存入队列中", "This slot is already queued"));
                return true;
            }
            if (drain && UnifiedStorageBridge.ae2FluidExchange(expected, null) == null
                    && FunctionalDrawer.exchange(expected, null) == null) return false;
            terminalDeposits.addLast(new TerminalDeposit(slot, expected.copy(), drain));
            setNotice(RtsI18n.zhEn("已排队 · ", "Queued · ") + expected.getDisplayName()
                    + RtsI18n.zhEn(" · 第 " + terminalDeposits.size() + " 项", " · #" + terminalDeposits.size()));
            return true;
        }
        if (terminalBusy() || mc.thePlayer.inventory.getItemStack() != null
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || ClickReceipts.live().owns(mc.thePlayer.openContainer)) return false;
        activeDirectPut = planDeposit(mc, slot, expected, drain);
        if (activeDirectPut == null) return false;
        terminalDeposits = new ArrayDeque<>();
        terminalDeposits.addLast(new TerminalDeposit(slot, expected.copy(), drain));
        setNotice(drain ? activeDirectPut.getStatusText()
                : RtsI18n.zhEn("正在存入 ", "Storing ") + expected.getDisplayName() + " ×" + expected.stackSize);
        return true;
    }

    private void finishDirectPut(Minecraft mc, boolean success) {
        setNotice(success ? activeDirectPut.completionText()
                : (RtsI18n.zhEn("装填失败: ", "Loading failed: ") + activeDirectPut.getFailureReason()));
        activeDirectPut = null;
        if (terminalDeposits == null) return;
        terminalDeposits.removeFirst();
        if (!success && !terminalDeposits.isEmpty()) sendChat(getLastNotice());
        while (!terminalDeposits.isEmpty()) {
            var next = terminalDeposits.getFirst();
            // 前一项可能刚放满箱子，或玩家已挪走下一格。临到执行才按现状选仓。
            boolean same = ItemStack.areItemStacksEqual(next.stack, mc.thePlayer.inventory.mainInventory[next.slot]);
            if (same) activeDirectPut = planDeposit(mc, next.slot, next.stack, next.drain);
            if (activeDirectPut != null) return;
            terminalDeposits.removeFirst();
            setNotice(RtsI18n.zhEn("跳过 ", "Skipped ") + next.stack.getDisplayName() + (same
                    ? RtsI18n.zhEn(" · 没有可用仓储", " · No writable storage")
                    : RtsI18n.zhEn(" · 背包原槽已变化", " · Stack changed")));
            sendChat(getLastNotice());
        }
        terminalDeposits = null;
    }

    public PutItemAction oreDestination(Minecraft mc, int slot, ItemStack stack) {
        return BackpackTask.ore(stack) ? planDeposit(mc, slot, stack, false) : null;
    }

    private PutItemAction planDeposit(Minecraft mc, int slot, ItemStack expected, boolean drain) {
        ItemKey item = ItemKeyAdapter.fromStack(expected);
        if (item == null) return null;
        var exchange = drain ? UnifiedStorageBridge.ae2FluidExchange(expected, null) : null;
        var drawerExchange = drain ? FunctionalDrawer.exchange(expected, null) : null;
        if (drain && exchange == null && drawerExchange == null) return null;
        StationRegistry registry = StationRegistry.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        registry.refreshWireless(mc.thePlayer, feet);
        var snapshot = registry.getStorageContentsSnapshot();
        var choices = new java.util.ArrayList<StationRegistry.StorageSelector.DepositCandidate>();
        for (WorldStation storage : registry.getStationsOfType(StationType.STORAGE)) {
            BlockPos3 pos = storage.pos;
            if (!registry.acceptsTerminalDeposit(pos, feet) || BackpackStorageBridge.isVirtualBackpackPos(pos)
                    || registry.isAutomationBufferStorage(mc.theWorld, pos)) continue;
            if (drain) {
                boolean wireless = StationRegistry.AE2_WIRELESS_POS.equals(pos);
                var tile = wireless ? null : mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (exchange != null && (wireless || UnifiedStorageBridge.isAe2TerminalOrChest(tile))) {
                    choices.add(new StationRegistry.StorageSelector.DepositCandidate(pos, 9999,
                            registry.ae2Fluids(pos).containsKey(exchange.fluid()) ? 1 : 0));
                } else if (drawerExchange != null && FunctionalDrawer.isFluidDrawer(tile)) {
                    var view = FunctionalDrawer.tanks(tile);
                    var tank = view == null ? null : view.destination(drawerExchange.fluid(), drawerExchange.amount());
                    if (tank != null) choices.add(new StationRegistry.StorageSelector.DepositCandidate(
                            pos, 1, tank.template() == null ? 0 : 1));
                }
                continue;
            }
            if (StationRegistry.AE2_WIRELESS_POS.equals(pos)) {
                if (!UnifiedStorageBridge.isLinkedWirelessTerminal(expected))
                    choices.add(new StationRegistry.StorageSelector.DepositCandidate(pos, 9999, 0));
                continue;
            }
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (FunctionalDrawer.isDrawer(tile)) {
                var drawer = FunctionalDrawer.destination(tile, expected);
                if (drawer != null)
                    choices.add(new StationRegistry.StorageSelector.DepositCandidate(pos, 1, drawer.empty() ? 0 : 1));
                continue;
            }
            if (tile == null || UnifiedStorageBridge.isRestrictedNonDepositTile(tile)) continue;
            int matching = snapshot.containsKey(pos) ? snapshot.get(pos).getOrDefault(item, 0) : 0;
            int free = ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(registry.getKnownFreeSlots(pos),
                    matching, expected.getMaxStackSize(), expected.stackSize);
            if (free > 0) choices.add(new StationRegistry.StorageSelector.DepositCandidate(pos, free, matching > 0 ? 1 : 0));
        }
        BlockPos3 dest = StationRegistry.StorageSelector.selectBestDeposit(choices, feet, 1);
        if (dest == null) {
            String blocked = ServerUtilitiesClaims.blockedReason();
            if (!blocked.isEmpty()) setNotice(blocked);
            return null;
        }
        if (drain) {
            var host = StationRegistry.AE2_WIRELESS_POS.equals(dest) ? null : mc.theWorld.getTileEntity(dest.x, dest.y, dest.z);
            boolean drawer = FunctionalDrawer.isFluidDrawer(host);
            return PutItemAction.drainContainer(dest, expected, slot, drawer ? drawerExchange : exchange, drawer);
        }
        return new PutItemAction(dest, item, expected, slot, choices);
    }

    /** 终端、AI 和开发桥共用同一条取物路径。流体按 mB 计量，固体按件。 */
    public boolean startFetchFromStorage(ItemKey target, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (target == null || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            setNotice(RtsI18n.zhEn("没有有效的取物目标或玩家", "Missing withdrawal target or player"));
            return false;
        }
        int maximum = DirectFetchAction.maximum(target);
        if (count <= 0 || count > maximum) {
            setNotice(RtsI18n.zhEn("取物数量须为 1–", "Request must be between 1 and ") + maximum
                    + (target.isFluid() ? " mB" : RtsI18n.zhEn(" 件", " items")));
            return false;
        }
        if (terminalBusy() || ClickReceipts.live().owns(mc.thePlayer.openContainer)) {
            setNotice(RtsI18n.zhEn("有任务正在执行或暂停，请先完成任务", "Finish the active or paused job first"));
            return false;
        }
        if (mc.thePlayer.inventory.getItemStack() != null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) {
            setNotice(RtsI18n.zhEn("请先放下光标物品并关闭容器", "Clear the cursor and close the container first"));
            return false;
        }
        var request = new DirectFetchAction(target, count);
        if (!request.start(mc)) {
            String blocked = ServerUtilitiesClaims.blockedReason();
            setNotice(blocked.isEmpty() ? request.getFailureReason() : blocked);
            return false;
        }
        activeDirectFetch = request;
        setNotice(RtsI18n.zhEn("正在从存储取料 ", "Fetching from storage ") + TaskReport.amount(target, count));
        return true;
    }

    /** 合法生存模式投料：将玩家背包中的 {@code count} 个 {@code target} 放入 {@code pos} 处的任意容器/锅炉/漏斗。 */
    public boolean startPutItemIntoContainer(BlockPos3 pos, ItemKey target, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (pos == null || target == null || count <= 0 || mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (!StorageAccessConfig.get().canPutDirectly(pos)) {
            String blocked = ServerUtilitiesClaims.blockedReason();
            setNotice(blocked.isEmpty() ? RtsI18n.zhEn("目标禁止存入物品 ", "Deposit disabled at ") + pos : blocked);
            return false;
        }
        stopAll(false);
        activeDirectPut = new PutItemAction(pos, target, count);
        setNotice(RtsI18n.zhEn("正在装填 ", "Loading ") + count + "x " + target.displayName + " -> @" + pos);
        return true;
    }

    /** 合法生存模式管线连接：使用玩家的 GT 扳手或剪线钳连接 GT6 风格管道/线缆。 */
    public boolean startWrenchConnect(BlockPos3 pos, List<net.minecraftforge.common.util.ForgeDirection> sides) {
        Minecraft mc = Minecraft.getMinecraft();
        if (pos == null || sides == null || sides.isEmpty() || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return false;
        }
        stopAll(false);
        activeDirectConnect = new WrenchConnectAction(pos, sides);
        setNotice(RtsI18n.zhEn("正在连接管道 @", "Connecting pipe @") + pos + " -> " + sides);
        return true;
    }

    /** 合法生存模式方块/GT 机器拆卸：使用玩家真实的 GT 扳手 / 镐 / 斧进行精准挖掘。 */
    public boolean startMineBlock(BlockPos3 pos) {
        Minecraft mc = Minecraft.getMinecraft();
        if (pos == null || mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (!DemolitionManager.isDemolishableWorldBlock(mc.theWorld, pos)) {
            setNotice(RtsI18n.zhEn("该方块不可拆除或受被动产线保护 @",
                    "Block cannot be demolished or is protected by a passive line @") + pos);
            return false;
        }
        stopAll(false);
        var original = DemolitionManager.directTarget(mc.theWorld, pos);
        if (original == null) return false;
        activeDirectMine = new MineBlockAction(original, false, RtsConfig.avoidAoEToolsForDemolition);
        setNotice(RtsI18n.zhEn("正在合法拆除 @", "Safely demolishing @") + pos);
        return true;
    }

    /** 在已放置的多方块控制器上触发 GTNH 原生 StructureLib 全息投影仪 + AE2 无线终端自动搭建。 */
    public boolean startStructureLibAutoBuild(BlockPos3 controllerPos) {
        return startStructureLibAutoBuild(controllerPos, 40);
    }

    public boolean startStructureLibAutoBuild(BlockPos3 controllerPos, int maxClicks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (controllerPos == null || mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        stopAll(false);
        activeDirectStructureBuild = new StructureLibAutoBuildAction(controllerPos, maxClicks);
        setNotice(RtsI18n.zhEn("正在调用 GTNH 全息投影仪从 AE2 自动建造多方块 @",
                "Auto-building multiblock from AE2 via GTNH Hologram Projector @") + controllerPos);
        return true;
    }

    /** 合法生存模式手持物品右键方块指定朝向面交互（如手持岩浆单元右键焦黑储罐、打火石点燃下界传送门）。 */
    public boolean startUseItemOnBlock(BlockPos3 pos, ItemKey itemKey, int times, net.minecraftforge.common.util.ForgeDirection side) {
        Minecraft mc = Minecraft.getMinecraft();
        if (pos == null || itemKey == null || mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        stopAll(false);
        activeDirectUse = new UseItemOnBlockAction(pos, itemKey, times, side);
        setNotice(RtsI18n.zhEn("正在使用 ", "Using ") + itemKey.displayName + " @" + pos);
        return true;
    }

    /** 将背包多余杂物卸入空间充裕的非抽屉普通箱子，直到腾出至少 {@code targetFreeSlots} 个空闲槽位。 */
    public boolean startDepositSurplusToChest(int targetFreeSlots) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        StorageDepositAction deposit = SurplusDeposit.forManualSort(mc, targetFreeSlots);
        if (deposit == null) {
            setNotice(RtsI18n.zhEn("附近没有能存放物品的仓储或已连接的 AE2 终端", "No writable storage or linked AE2 terminal found"));
            return false;
        }
        stopAll(false);
        activeDirectDeposit = deposit;
        setNotice(deposit.getStatusText());
        return true;
    }

    public String getLastNotice() {
        return lastNotice;
    }

    public long getLastNoticeTimeMs() {
        return lastNoticeTimeMs;
    }

    public void setNotice(String notice) {
        lastOrderHud = null;
        this.lastNotice = notice != null ? notice : "";
        this.lastNoticeTimeMs = System.currentTimeMillis();
    }

    public BlockPos3 getHighlightedTarget() {
        if (activeChestIndex != null) return inspectionHighlight(false);
        if (activeProjection != null) return activeProjection.pos;
        if (activeDemolition != null) return activeDemolition.pos;
        return activeJob != null ? activeJob.getHighlightedTarget() : null;
    }

    public BlockPos3 inspectionHighlight(boolean partner) {
        return activeChestIndex == null ? null : activeChestIndex.highlighted(Minecraft.getMinecraft(), partner);
    }

    public boolean manualInspection() {
        return activeChestIndex != null && activeChestIndex.manual();
    }

    public boolean skipInspection(Minecraft mc, boolean exclude) {
        if (activeChestIndex == null || !activeChestIndex.skip(mc, exclude)) return false;
        String notice = exclude ? RtsI18n.zhEn("已拉黑，可在工作区的“黑名单”中解除拉黑", "Blacklisted · Unblock in Workspace → Blacklist")
                : RtsI18n.zhEn("本次跳过，下次仍会检查", "Skipped for this check only");
        setNotice(notice);
        MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("检查库存", "Check stock"), notice, "info");
        return true;
    }

    public void inspectionClick(Minecraft mc, BlockPos3 pos) {
        if (manualInspection()) activeChestIndex.playerClicked(mc, pos);
    }

    void inspectionWindow(Minecraft mc, net.minecraft.inventory.Container window) {
        if (manualInspection()) activeChestIndex.playerOpened(mc, window);
        MachinePower.manualWindow(mc, window);
        ManualDelivery.live().opened(mc, window, window != null
                && !activeJobIsForProjection && (activeJob == null || activeJob.isPausedOrSuspended())
                && activeCleanupOrRecovery == null && activeChestIndex == null
                ? deliveryOrder(mc) : null);
    }

    private JobRecoveryManager.RecoverySnapshot deliveryOrder(Minecraft mc) {
        return pendingResumeSnapshot != null ? pendingResumeSnapshot : JobRecoveryManager.get().load(mc);
    }

    private void observeDeliveries(Minecraft mc) {
        if (!ManualDelivery.live().observing()) return;
        var previous = deliveryOrder(mc);
        var paused = activeJob != null && activeJob.isUserPaused() && activeOrder != null && previous != null
                && previous.matchesOrder(activeOrder.entryId, activeOrder.target) ? activeJob : null;
        var updated = ManualDelivery.live().tick(mc, previous, paused, this::checkpointJob);
        if (updated == previous) return;
        if (pendingResumeSnapshot == previous) pendingResumeSnapshot = updated;
        rememberOrder(mc, updated);
    }

    /** 在终止动作、撤销导航或替换重规划的订单前读取。 */
    public String failureContext() {
        if (activeJob != null && !activeJob.isPausedOrSuspended()) {
            return (activeJobIsForProjection ? "投影补料" : "自动合成") + " queue=" + activeQueueEntryId
                    + " 重规划=" + activeJobAutoReplanCount + " 概率重试=" + activeJobChancedReplanCount
                    + " 界面重试=" + activeJobGuiClosedReplanCount + " "
                    + FailureLog.describe(activeJob::diagnosticContext) + "\n" + activeJob.diagnosticDetail();
        }
        var miner = MiningManager.get().getMiner();
        if (miner.isActive()) return "挖矿 " + miner.diagnosticContext();
        if (activeChestIndex != null) return "仓储扫描 " + activeChestIndex.getStatusText();
        if (activeCleanupOrRecovery != null) return "回收 " + activeCleanupOrRecovery.diagnosticDetail();
        if (activeProjectionStep != null) return "投影建造 " + activeProjectionStep.diagnosticDetail();
        if (activeDemolitionStep != null) return "拆除 " + activeDemolitionStep.diagnosticDetail();
        if (activeDirectFetch != null) return "取物 " + activeDirectFetch.diagnosticDetail();
        if (activeDirectDeposit != null) return "存仓 " + activeDirectDeposit.diagnosticDetail();
        if (activeDirectPut != null) return "装填 " + activeDirectPut.diagnosticDetail();
        if (activeDirectMine != null) return "拆除 " + activeDirectMine.diagnosticDetail();
        if (activeDirectConnect != null) return "管道连接 " + activeDirectConnect.diagnosticDetail();
        if (activeDirectUse != null) return "使用物品 " + activeDirectUse.diagnosticDetail();
        if (activeDirectStructureBuild != null) return "多方块建造 " + activeDirectStructureBuild.diagnosticDetail();
        if (activeBlueprintRead != null) return "蓝图读取 " + activeBlueprintRead.diagnosticDetail();
        if (CropsNhAutoController.get().isActive()) return "作物杂交 " + CropsNhAutoController.get().diagnosticContext();
        if (BeeBreedingAutoController.get().isActive()) return "蜜蜂杂交 " + BeeBreedingAutoController.get().diagnosticContext();
        if (BotaniaAutoController.get().isActive()) return "植物魔法 " + BotaniaAutoController.get().diagnosticContext();
        if (BloodMagicAutoController.get().isActive()) return "血魔法 " + BloodMagicAutoController.get().diagnosticContext();
        if (Tc4CrucibleAutoController.get().isActive()) return "坩埚炼金 " + Tc4CrucibleAutoController.get().diagnosticContext();
        if (Tc4InfusionAutoController.get().isActive()) return "奥术注魔 " + Tc4InfusionAutoController.get().diagnosticContext();
        return "独立操作";
    }

    /**
     * 扫描附近的机器、工作台与箱子，并刷新 {@link ProductionQueue} 中的所有生产计划。
     */
    public int scanAndReplanQueue() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return 0;

        int scanned = StationRegistry.get().scanAroundPlayer();
        com.gtnhrts.api.ui.CraftingUiApi.get().requestQueuePreview();
        setNotice(RtsI18n.trf("gtnhrts.notice.scanned", "Scanned %d base station(s)", scanned));
        return scanned;
    }

    public boolean startQueueProduction() {
        if (ProductionQueue.get().isEmpty()) {
            setNotice(RtsI18n.tr("gtnhrts.notice.queue_empty", "Production queue is empty - click an item in NEI to add"));
            return false;
        }
        if (!canResumeOrder()) return false;
        if (preparationPaused) return resumeInterruptedJob();
        if (!pausedProduction() && (activeJob != null || pendingPlan != null || pendingResumeSnapshot != null)) {
            requestedOrders.clear();
            runningQueue = true;
            return activeJob == null || !activeJob.isPausedOrSuspended() || resumeInterruptedJob();
        }
        var entries = ProductionQueue.get().getEntries();
        for (int index = 0; index < entries.size(); index++) {
            if (schedule.paused(entries.get(index).entryId)) continue;
            stopAll(false);
            runningQueue = true;
            return launchQueueEntry(index);
        }
        setNotice(RtsI18n.zhEn("请在暂停的订单上选择继续合成", "Resume a paused order to continue"));
        return false;
    }

    /** 注魔临时让出操作权，只执行补罐单，不停止上层任务，也不启动已有的手动订单。 */
    public boolean startEssentiaContainerOrder(int index) {
        if (index < 0 || index >= ProductionQueue.get().size()
                || !Tc4InfusionAutoController.get().isWaitingForOrder()
                || runningQueue || activeJob != null || isAutoControlActive() || hasPausedOrSuspendedJob()
                || hasPendingReadyProjectionOrDemolition()) return false;
        return launchQueueEntry(index);
    }

    /** FIX-009：新订单只唤醒熔炉自动挂起的工作，手动暂停的订单保持原状。 */
    private void wakeSuspendedFurnaceForQueue() {
        if (activeJob != null && QueueDispatchLogic.shouldAutoWakeFurnaceSuspendedBeforeEnqueue(
                activeJob.getState() == ProductionJob.State.RUNNING,
                activeJob.isFurnaceSuspended(), activeJob.isUserPaused())) {
            activeJob.resumeFromPause();
        }
    }

    /** 点名启动只在其他任务占用角色时排队。其他终端操作仍遵守 terminalBusy。 */
    public boolean willQueueEntryWait() {
        return !pausedProduction() && QueueDispatchLogic.decideOnAdd(terminalBusy())
                == QueueDispatchLogic.EnqueueDecision.APPEND_TO_RUNNING_QUEUE;
    }

    /**
     * 启动 {@link ProductionQueue} 中单个指定条目的生产流程。
     * 忙时等当前工作交接，只有已经选择全部开始时才顺延整张列表。
     */
    public boolean startQueueEntry(int index) {
        if (index < 0 || index >= ProductionQueue.get().size()) {
            setNotice(RtsI18n.tr("gtnhrts.notice.no_target", "No target selected"));
            return false;
        }
        var queued = ProductionQueue.get().getEntries().get(index);
        if (preparationPaused && queued.entryId.equals(activeQueueEntryId)) return resumeInterruptedJob();
        if (pausedProduction()) {
            if (queued.entryId.equals(activeQueueEntryId)) return resumeInterruptedJob();
            if (!canResumeOrder()) return false;
        }
        schedule.requestResume(queued.entryId);
        wakeSuspendedFurnaceForQueue();
        // FIX-030：若当前有活动控制或已有备妥材料的待放置投影/待拆除方块，则将生产订单排入运行队列等待其收尾后自动接续
        if (willQueueEntryWait()) {
            if (!queued.entryId.equals(activeQueueEntryId) && (pendingPlan == null || queued != pendingPlan.entry)) {
                if (runningQueue) nextRequestedEntryId = queued.entryId;
                else requestedOrders.add(queued.entryId);
            }
            String qmsg = RtsI18n.zhEn(
                    "已安排接续合成 · " + queued.target.displayName + " ×" + queued.getCount(),
                    "Scheduled to craft · " + queued.target.displayName + " ×" + queued.getCount());
            setNotice(qmsg);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("已加入任务列表", "Added to tasks"),
                    RtsI18n.zhEn(
                            queued.target.displayName + " ×" + queued.getCount() + "（任务列表共 " + ProductionQueue.get().size() + " 项）",
                            queued.target.displayName + " ×" + queued.getCount() + " (" + ProductionQueue.get().size() + " tasks)"),
                    "ok");
            return true;
        }
        stopAll(false);
        runningQueue = StopAndRecoveryPolicy.shouldAutoAdvanceAfterSingleEntryStart(false);
        return launchQueueEntry(index);
    }

    /** 手动暂停后点名的新单独立执行。空闲时只计算可自动接续的前单。 */
    public boolean willAppendOrder() {
        return !pausedProduction() && (terminalBusy() || ProductionQueue.get().getEntries().stream()
                .anyMatch(row -> !schedule.paused(row.entryId)));
    }

    public boolean enqueueOrStart(ItemKey target, ItemStack iconStack, int count, String pinnedMachineId) {
        if (target == null || count <= 0) return false;
        if (pausedProduction() && !canResumeOrder()) return false;
        boolean append = willAppendOrder();
        int idx = ProductionQueue.get().addNewEntryWithPinnedRecipe(target, iconStack, count, pinnedMachineId);
        return dispatchNewOrder(idx, append);
    }

    /** “开始”将当前预览原样转为正式任务，不能改为从队首派工。 */
    public boolean enqueueDraftOrStart(ProductionQueue.QueueEntry draft) {
        if (draft == null || draft.target == null || draft.getCount() <= 0) return false;
        if (pausedProduction() && !canResumeOrder()) return false;
        var queue = ProductionQueue.get();
        int index = queue.enqueueDraft(draft);
        if (index < 0) return false;
        queue.flushQueue();
        return startQueueEntry(index);
    }

    private boolean dispatchNewOrder(int idx, boolean append) {
        if (idx < 0) return false;
        ProductionQueue queue = ProductionQueue.get();
        queue.flushQueue();
        if (append) {
            // 空闲时由 tick 从队首启动。已有任务时保留当前任务及玩家点名的下一单。
            wakeSuspendedFurnaceForQueue();
            requestedOrders.clear();
            runningQueue = true;
            var draft = queue.getEntries().get(idx);
            String qmsg = RtsI18n.zhEn(
                    "已排到队尾，共 " + queue.size() + " 项 · " + draft.target.displayName + " ×" + draft.getCount(),
                    "Appended to queue (" + queue.size() + " total): " + draft.target.displayName + " ×" + draft.getCount());
            setNotice(qmsg);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("已排到队尾", "Appended to Queue"),
                    RtsI18n.zhEn(
                            draft.target.displayName + " ×" + draft.getCount() + "（队列 " + queue.size() + " 项）",
                            draft.target.displayName + " ×" + draft.getCount() + " (" + queue.size() + " queued)"),
                    "ok");
            Builder3DHud.postGlobalToast(qmsg);
            sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + qmsg);
            return true;
        }
        if (pausedProduction()) stopAll(false);
        runningQueue = StopAndRecoveryPolicy.shouldAutoAdvanceAfterSingleEntryStart(false);
        return launchQueueEntry(idx);
    }

    private static List<String> queueIds() {
        return ProductionQueue.get().getEntries().stream().map(row -> row.entryId).toList();
    }

    /** 在客户端线程固定配方、顺序和数量，后台求解器不读取玩家或实体。旧断点先走原有收料流程。 */
    private List<QueueWorkPlan.Order> queueCandidates(Minecraft mc, PendingQueuePlan request, int first) {
        if (!runningQueue || request.projection != null || request.recovery != null || first < 0) return List.of();
        var queue = ProductionQueue.get();
        var rows = queue.getEntries();
        var result = new java.util.ArrayList<QueueWorkPlan.Order>();
        for (int i = first; i < rows.size(); i++) {
            var row = rows.get(i);
            if (schedule.paused(row.entryId)) continue;
            if (row.isToolUpgrade() || schedule.scheduled(row.entryId) || heldOrders.containsKey(row.entryId)
                    || JobRecoveryManager.get().loadForOrder(mc, row.entryId) != null) break;
            var pins = queue.getEffectivePinnedRecipes(row);
            if (ToolReplacement.isReplacement(pins.get(row.target.canonicalKey()))) break;
            result.add(new QueueWorkPlan.Order(row.entryId, row.target, row.getCount(), pins));
        }
        return List.copyOf(result);
    }

    private void applyQueueBatch(Minecraft mc, PendingQueuePlan request) {
        var queue = ProductionQueue.get();
        var planned = new java.util.ArrayList<QueueWorkPlan.Work>();
        for (var work : request.batch.join()) {
            if (queue.toolPreferences().firstChoice(work.original(), work.order().pins()) != null) break;
            planned.add(work);
        }
        int ready = 0;
        for (var work : QueueWorkPlan.combine(planned)) {
            var order = work.order();
            var row = queue.findByEntryId(order.id());
            var plan = request.display(order.id(), work.original());
            row.setLastPlan(plan);
            if (!plan.success) {
                queue.setLastDiagnosticPlan(row, plan);
                queue.history().record(row, ProductionHistory.Result.FAILED);
                String reason = request.shortage(row.entryId, plan);
                schedule.hold(row.entryId, reason, QueueWorkPlan.reservedForShortage(plan), List.of());
                sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + row.target.displayName
                        + RtsI18n.zhEn(" 已挂起 · ", " on hold · ") + reason);
                continue;
            }
            if (queue.getLastDiagnosticEntry() == row) queue.clearLastDiagnosticPlan();
            var branches = JobRecoveryManager.planBranches(plan, order.pins());
            var snapshot = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, order.target(), order.count(), true,
                    order.pins(), branches.committed()).bind(order.id()).sharingInventory();
            snapshot.returns.start(mc);
            var job = new ProductionJob(work.execution(), Map.of(), snapshot.returns, branches.mixed());
            job.setPlanSource(planSource(request));
            job.recordProduction(mc, order.id(), order.count(), request.plannedStations, false, false);
            row.clearRouteClearMarks();
            schedule.park(new QueueSchedule.Worker(job, snapshot));
            ready++;
        }
        queue.flushQueue();
        FailureLog.event("队列派工 可执行=" + ready + " 挂起=" + (planned.size() - ready));
        if (ready > 0) setNotice(RtsI18n.zhEn("正在安排合成 · ", "Scheduling orders · ") + ready);
        else setNotice(request.shortage(request.entry.entryId, request.batch.join().get(0).original()));
        advanceQueue(-1);
    }

    private void holdOrder(ProductionQueue.QueueEntry row, String reason, ProductionPlan plan) {
        if (row == null || !runningQueue) {
            runningQueue = false;
            return;
        }
        schedule.hold(row.entryId, reason, QueueWorkPlan.reservedForShortage(plan), List.of());
        runningQueue = queueIds().stream().anyMatch(id -> !schedule.blocked(id));
    }

    private void parkForeground(Minecraft mc) {
        activeOrder = activeOrder.sharingInventory();
        var worker = new QueueSchedule.Worker(activeJob, activeOrder, activeJobAutoReplanCount,
                activeJobChancedReplanCount, activeJobGuiClosedReplanCount, Set.copyOf(reviewedShortfalls), replanningReport);
        JobRecoveryManager.get().saveParked(mc, checkpointJob());
        schedule.park(worker);
        activeJob = null;
        activeOrder = null;
        activeQueueEntryIndex = -1;
        activeQueueEntryId = null;
        resetOrderRetries();
    }

    private void activate(String id) {
        var worker = schedule.take(id);
        activeJob = worker.job();
        activeOrder = worker.order();
        activeQueueEntryId = id;
        activeQueueEntryIndex = ProductionQueue.get().indexOfEntryId(id);
        activeJobIsForProjection = false;
        resetOrderRetries();
        activeJobAutoReplanCount = worker.materials();
        activeJobChancedReplanCount = worker.chance();
        activeJobGuiClosedReplanCount = worker.windows();
        reviewedShortfalls.addAll(worker.reviewed());
        replanningReport = worker.report();
        stoppedReport.clear();
    }

    /** 机器可以并行运行，但跨单切换只发生在光标清空、窗口关闭且本单无可派工序时。 */
    private boolean dispatchQueue(Minecraft mc) {
        if (activeJobIsForProjection || activeQueueEntryId == null || activeJob.isUserPaused()) return true;
        if (!runningQueue) {
            activeJob.queueContext(schedule.singleOrder(), false);
            return true;
        }
        schedule.advance(mc);
        if (!activeJob.freeForQueue() || ClickReceipts.live().unsettled()
                || HeadlessContainerHelper.isServerContainerOpen(mc) || mc.thePlayer.inventory.getItemStack() != null)
            return true;
        var ids = queueIds();
        schedule.observed(activeQueueEntryId, activeJob.yieldedDispatch(), activeJob.awaitingProtection());
        var next = schedule.next(ids, activeQueueEntryId);
        if (next != null && !activeQueueEntryId.equals(next)) {
            parkForeground(mc);
            activate(next);
        } else if (activeJob.yieldedDispatch()) {
            // 启动后追加的订单也参与并行。已投料的工序不重新合批。
            int requested = nextRequestedEntryId == null ? -1 : ids.indexOf(nextRequestedEntryId);
            if (requested >= 0 && !schedule.scheduled(nextRequestedEntryId)
                    && !nextRequestedEntryId.equals(activeQueueEntryId)) {
                nextRequestedEntryId = null;
                parkForeground(mc);
                launchQueueEntry(requested);
                return false;
            }
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                if (id.equals(activeQueueEntryId) || schedule.scheduled(id)) continue;
                parkForeground(mc);
                launchQueueEntry(i);
                return false;
            }
        }
        activeJob.queueContext(schedule.context(ids, activeQueueEntryId), schedule.hasWorkers());
        return true;
    }

    private void advanceQueue(int removed) {
        if (!runningQueue) {
            int index = takeRequestedOrder(ProductionQueue.get(), requestedOrders);
            if (index >= 0) launchQueueEntry(index);
            return;
        }
        var ids = queueIds();
        int requested = nextRequestedEntryId == null ? -1 : ids.indexOf(nextRequestedEntryId);
        int preferred = nextQueuedIndex(removed);
        String next = requested >= 0 && !schedule.blocked(ids.get(requested)) ? ids.get(requested) : schedule.next(ids, null);
        if (next != null && schedule.get(next) != null) {
            activate(next);
            return;
        }
        for (int i = 0; i < ids.size(); i++) {
            int pos = (Math.max(0, preferred) + i) % ids.size();
            if (!schedule.scheduled(ids.get(pos))) {
                launchQueueEntry(pos);
                return;
            }
        }
        runningQueue = false;
    }

    static int takeRequestedOrder(ProductionQueue queue, java.util.LinkedHashSet<String> requests) {
        var it = requests.iterator();
        while (it.hasNext()) {
            int index = queue.indexOfEntryId(it.next());
            it.remove();
            if (index >= 0) return index;
        }
        return -1;
    }

    private int nextQueuedIndex(int removedIndex) {
        var queue = ProductionQueue.get();
        int requested = nextRequestedEntryId == null ? -1 : queue.indexOfEntryId(nextRequestedEntryId);
        nextRequestedEntryId = null;
        return requested >= 0 ? requested : QueueDispatchLogic.nextIndexAfterRemoving(removedIndex, queue.size());
    }

    public void discardProductionEntry(String entryId) {
        requestedOrders.remove(entryId);
        ProductionQueue queue = ProductionQueue.get();
        ProductionQueue.QueueEntry entry = queue.findByEntryId(entryId);
        if (entry == null) return;
        int index = queue.indexOfEntryId(entryId);
        boolean advance = runningQueue && (activeJob == null || !activeJob.isUserPaused());
        queue.discardEntry(entryId);
        boolean cancelled = cancelDiscardedProduction(entry);
        if (queue.isEmpty()) runningQueue = false;
        else if (cancelled && advance) {
            runningQueue = true;
            advanceQueue(index);
        }
    }

    public void clearProductionQueue() {
        requestedOrders.clear();
        nextRequestedEntryId = null;
        var queue = ProductionQueue.get();
        for (var row : queue.getEntries()) queue.history().record(row, ProductionHistory.Result.CANCELLED);
        queue.clear();
        runningQueue = false;
        cancelDiscardedProduction(null);
    }

    /** 传入订单时只取消这一单。传入 null 表示玩家清空生产队列。 */
    private boolean cancelDiscardedProduction(ProductionQueue.QueueEntry entry) {
        Minecraft mc = Minecraft.getMinecraft();
        boolean all = entry == null;
        boolean lastOfTarget = !all && !ProductionQueue.get().hasQueuedTarget(entry.target);
        boolean cancelPlan = pendingPlan != null && pendingPlan.projection == null
                && (all || pendingPlan.entry != null && entry.entryId.equals(pendingPlan.entry.entryId));
        boolean cancelIndex = cancelPlan && activeChestIndex != null;
        boolean cancelJob = activeJob != null && !activeJobIsForProjection
                && (all || entry.entryId.equals(activeQueueEntryId)
                    || (activeQueueEntryId == null && lastOfTarget && entry.target.equals(activeJob.getPlan().target)));
        boolean cancelRecovery = pendingResumeSnapshot != null && !activeJobIsForProjection
                && (all || (pendingResumeSnapshot.entryId != null ? entry.entryId.equals(pendingResumeSnapshot.entryId)
                        : lastOfTarget && entry.target.equals(pendingResumeSnapshot.target)));

        if (cancelPlan || cancelRecovery) preparationPaused = false;
        if (cancelPlan) {
            if (activeCleanupOrRecovery != null && activeCleanupOrRecovery.findingMaterials()) {
                activeCleanupOrRecovery.cancel(mc);
                activeCleanupOrRecovery = null;
            }
            activeQueueEntryId = null;
            activeQueueEntryIndex = -1;
            pendingPlan.cancel();
            pendingPlan = null;
        }
        if (cancelIndex) {
            if (activeChestIndex != null) activeChestIndex.cancel(mc);
            activeChestIndex = null;
        }
        if (cancelRecovery) {
            pendingResumeSnapshot = null;
            activeQueueEntryId = null;
            activeQueueEntryIndex = -1;
            if (activeCleanupOrRecovery != null) activeCleanupOrRecovery.cancel(mc);
            activeCleanupOrRecovery = null;
        }
        if (cancelJob) {
            JobRecoveryManager.rememberLocations(activeJob.recoveryRuns());
            activeJob.heldInputs().releaseForNextOrder();
            activeJob.cancel(mc);
            activeJob = null;
            activeQueueEntryId = null;
            activeQueueEntryIndex = -1;
        }
        if (cancelIndex || cancelRecovery || cancelJob) {
            NavigationEngine.get().cancel();
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        for (var worker : schedule.workers())
            if (all || entry.entryId.equals(worker.order().entryId)) {
                JobRecoveryManager.rememberLocations(worker.job().recoveryRuns());
                worker.job().heldInputs().releaseForNextOrder();
            }
        heldOrders.forEach((id, saved) -> {
            if (all || entry.entryId.equals(id)) saved.returns.inputs.releaseForNextOrder();
        });
        StationRegistry.get().flushStorageCacheIfNeeded(true);
        if (all) {
            heldOrders.clear();
            schedule.reset();
            JobRecoveryManager.get().clear(mc);
        } else {
            heldOrders.remove(entry.entryId);
            schedule.remove(entry.entryId);
            JobRecoveryManager.RecoverySnapshot saved = JobRecoveryManager.get().load(mc);
            if (saved == null || saved.entryId != null || lastOfTarget) {
                JobRecoveryManager.get().clearForOrder(mc, entry.entryId, entry.target);
            }
        }
        boolean cancelled = cancelPlan || cancelIndex || cancelJob || cancelRecovery;
        if (cancelled) {
            runningQueue = false;
            setNotice(RtsI18n.zhEn("已取消合成任务", "Production order cancelled"));
        }
        return cancelled;
    }

    private static void finishQueueEntry(String entryId, int fallbackIndex, ProductionHistory.Result result) {
        var queue = ProductionQueue.get();
        int index = entryId == null ? fallbackIndex : queue.indexOfEntryId(entryId);
        if (index < 0 || index >= queue.size()) return;
        queue.finishEntry(queue.getEntries().get(index).entryId, result);
    }

    private boolean launchQueueEntry(int index) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (index < 0 || index >= ProductionQueue.get().size()) {
            runningQueue = false;
            return false;
        }

        ProductionQueue.QueueEntry entry = ProductionQueue.get().getEntries().get(index);
        if (schedule.paused(entry.entryId)) return false;
        schedule.resume(entry.entryId);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // Anchoring a following range at these same feet changes its revision but
        // not its cells. Check the last preview scan before locking the range.
        boolean recent = StationRegistry.get().hasRecentStationScan(feet);
        StorageAccessConfig.get().beginProductionRange(feet);
        stoppedReport.clear();
        replanningReport = null;
        JobRecoveryManager.RecoverySnapshot saved = heldOrders.get(entry.entryId);
        if (saved == null) saved = JobRecoveryManager.get().loadForOrder(mc, entry.entryId);
        if (saved != null && entry.entryId.equals(saved.entryId) && entry.target.equals(saved.target)) {
            resetOrderRetries();
            return beginRecovery(mc, saved);
        }
        pendingPlan = new PendingQueuePlan(mc, entry, null, null, 0);
        pendingPlan.reusedScan = recent;
        if (!recent) ClientWarmupManager.get().requestStationScan(mc);
        setNotice(RtsI18n.zhEn("正在扫描工作站并规划合成 ", "Scanning stations and planning ") + pendingPlan.entry.target.displayName);
        return true;
    }

    private void releaseCraftProjection(String failure) {
        if (activeProjection != null) {
            if (failure != null) activeProjection.recordFailure(failure, 15000L);
            else activeProjection.setStatus(GhostProjection.Status.PENDING, "");
            activeProjection = null;
            ProjectionManager.get().setActiveTargetPos(null);
        }
        activeJobIsForProjection = false;
    }

    private void planningFailed(PendingQueuePlan request, String reason) {
        planningFailed(request, reason, null, null);
    }

    private void planningFailed(PendingQueuePlan request, String reason, Throwable error, ProductionPlan plan) {
        logPlanningFailure(request, reason, error, plan);
        if (request.projection != null) releaseCraftProjection(reason);
        else {
            ProductionQueue.get().history().record(request.entry, ProductionHistory.Result.FAILED);
            holdOrder(request.entry, reason, plan);
            reason = RtsI18n.zhEn("本单已挂起。", "Order on hold. ") + reason;
        }
        activeQueueEntryId = null;
        activeQueueEntryIndex = -1;
        setNotice(reason);
        sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + reason);
    }

    private String planSource(PendingQueuePlan request) {
        return (request.recovery == null ? "新订单" : "恢复订单")
                + (ProductionQueue.get().requiresPatterns() ? " 样板" : " 样板优先") + " 扫描工作站=" + request.stationCount
                + " 规划起点=" + request.origin + " 规划重试=" + request.retries
                + (request.projection == null ? "" : " 投影位置=" + request.projection.pos);
    }

    private void logPlanningFailure(PendingQueuePlan request, String reason, Throwable error, ProductionPlan plan) {
        String entry = request.entry == null ? null : request.entry.entryId;
        int count = request.count > 0 ? request.count : request.entry != null ? request.entry.getCount() : Math.max(1, request.cap);
        var report = TaskReport.planning(request.target, count,
                request.limits.containsKey(plan) ? null : plan, reason, entry != null,
                recipe -> request.origin == null ? "" : StationDiagnostics.explain(recipe,
                        StationRegistry.get().getDiscoveredStationsForManagement(request.origin),
                        StorageAccessConfig.get(), request.origin));
        stoppedReport.remember(report, entry, System.currentTimeMillis(), "", ProductionHud.guidance(plan, report));
        if (error == null && plan != null && (plan.missing.isEmpty() ? plan.hasMissingPattern()
                : plan.missing.stream().allMatch(gap -> gap.missingPattern() || gap.unavailablePin()))) {
            FailureLog.event("规划等待样板或指定配方 " + reason);
            return;
        }
        FailureLog.record(Minecraft.getMinecraft(), "合成规划", "order=" + request.target.displayName
                + " x" + request.count + " stations=" + request.stationCount + " retries=" + request.retries
                + (request.projection == null ? "" : " projection=" + request.projection.pos), reason, error,
                () -> "合成规划 " + planSource(request) + "\n"
                        + (plan == null ? "中断时尚未生成合成树" : PlanDiagnostics.describe(plan, null, java.util.Set.of())));
    }

    /** 领地确认为空需要玩家处理。保留原单，不记录为合成失败或伪造缺料、缺机器。 */
    private void holdForArea(Minecraft mc, JobRecoveryManager.RecoverySnapshot saved, ItemKey target, int count, String id) {
        String reason = ServerUtilitiesClaims.blockedReason();
        if (activeJobIsForProjection) {
            releaseCraftProjection(reason);
            return;
        }
        if (saved != null) rememberOrder(mc, saved);
        activeQueueEntryId = null;
        activeQueueEntryIndex = -1;
        runningQueue = false;
        stoppedReport.remember(new TaskReport(TaskReport.State.HELD, target.displayName + " ×" + count,
                RtsI18n.zhEn("已保留原订单", "Order retained"), reason,
                RtsI18n.zhEn("回到本队领地后继续", "Return to team claims and resume"), ""), id, System.currentTimeMillis());
        setNotice(reason);
        sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + reason);
    }

    private void tickQueuePlanning(Minecraft mc) {
        PendingQueuePlan request = pendingPlan;
        ProductionQueue queue = ProductionQueue.get();
        GhostProjection ghost = request.projection;
        int index = request.entry == null ? -1 : queue.indexOfEntryId(request.entry.entryId);
        ProjectionManager pm = ProjectionManager.get();
        if (mc.theWorld != request.world || request.generation != ClientWarmupManager.currentSessionGeneration()
                || (request.entry != null && index < 0)
                || (ghost != null && (!pm.isAutoBuildEnabled() || pm.getProjection(ghost.dimensionId, ghost.pos) != ghost
                    || !request.target.equals(ghost.nextMaterial())))) {
            pendingPlan = null;
            request.cancel();
            if (ghost != null) releaseCraftProjection(null);
            else {
                activeQueueEntryIndex = -1;
                activeQueueEntryId = null;
                runningQueue = false;
            }
            return;
        }
        if (request.choosingTool || request.result != null && !request.result.isDone()
                || request.limits.values().stream().anyMatch(f -> !f.isDone())) return;
        if (ClientWarmupManager.get().isStationScanPending()) return;
        if (request.waitingForArea) {
            if (ServerUtilitiesClaims.checkingStations()) return;
            request.waitingForArea = false;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        StationRegistry registry = StationRegistry.get();
        List<WorldStation> stations = registry.getPlanningStations(mc.theWorld, feet);
        Map<ItemKey, Integer> stock = registry.collectAvailableStock(mc.thePlayer);
        // 本轮无法核实的来源不参加试算。按去重后的实物视图扣除各键，保留原缓存供再次回访。
        if (!request.unreadBoxes.isEmpty()) {
            var visible = registry.getStorageContentsSnapshot();
            for (var pos : request.unreadBoxes)
                visible.getOrDefault(pos, Map.of()).forEach((item, n) ->
                        stock.computeIfPresent(item, (key, old) -> old <= n ? null : old - n));
        }
        if (request.recovery != null) request.recovery.returns.inputs.subtract(stock);
        if (runningQueue && request.entry != null && ghost == null)
            schedule.reserveEarlier(stock, queueIds(), request.entry.entryId);
        Map<String, String> pins = request.recovery != null
                ? queue.resolveRecoveryPins(request.entry, request.recovery.recipePins,
                        request.recovery.confirmedRecipes, request.recovery.committedRecipes)
                : queue.getEffectivePinnedRecipes(request.entry);
        if (!request.missingStations.isEmpty()) {
            pins = queue.retryMissingStations(request.entry, request.target, pins,
                    request.recovery.confirmedRecipes, request.missingStations);
        }
        int needed;
        if (ToolReplacement.isReplacement(pins.get(request.target.canonicalKey()))) {
            needed = TinkersUpgrade.remaining(mc.thePlayer.inventory, stock, request.target, pins, request.recovery != null);
            if (needed < 0) {
                pendingPlan = null;
                planningFailed(request, RtsI18n.zhEn("未找到原工具或换件中的半成品，请检查背包和工作站。",
                        "Original or partially upgraded tool missing. Check inventory and station."));
                return;
            }
        } else if (ghost != null) {
            boolean ready = countMatchingStock(registry.collectPlayerInventoryStock(mc.thePlayer), request.target) > 0
                    || findNearestChestWith(stations, registry.getStorageContentsSnapshot(), request.target, feet) != null;
            needed = CraftPlanning.projectionBatch(pm.countQueuedFor(ghost.dimensionId, request.target), request.cap, ready);
        } else if (request.recovery != null) {
            JobRecoveryManager.RecoverySnapshot order = request.entry == null ? request.recovery
                    : request.recovery.forEntry(request.entry.getCount(), request.recovery.recipePins);
            needed = order.computeRemaining(JobRecoveryManager.countTargetInInventory(mc, request.target));
        } else needed = request.entry.getCount();

        if (needed <= 0) {
            pendingPlan = null;
            if (ghost == null && request.recovery != null && request.recovery.returns.hasReceipts()) {
                // Recovery may have harvested the last target. Finish outstanding returns without crafting again.
                applyRecoveryPlan(mc, request, ProductionPlan.ok(request.target, 0, List.of(), Map.of(), stock, null), index);
                return;
            }
            if (ghost != null) releaseCraftProjection(null);
            else {
                String id = request.entry != null ? request.entry.entryId
                        : request.recovery != null ? request.recovery.entryId : null;
                JobRecoveryManager.get().clearForOrder(mc, id, request.target);
                if (request.entry != null) {
                    heldOrders.remove(request.entry.entryId);
                    schedule.remove(request.entry.entryId);
                    queue.finishEntry(request.entry.entryId, ProductionHistory.Result.COMPLETED);
                }
                activeQueueEntryIndex = -1;
                activeQueueEntryId = null;
                if (queue.isEmpty()) runningQueue = false;
            }
            int surplus = request.recovery == null ? 0 : Math.max(0,
                    request.recovery.confirmedOutput - currentTotal(request.recovery).originalCount);
            setNotice(RtsI18n.zhEn("已复核，现有物品满足需求 ", "Stock now covers ") + request.target.displayName
                    + (surplus > 0 ? RtsI18n.zhEn(" · 已投批次多收 ", " · Already loaded batches delivered extra ×") + surplus : ""));
            sendChat(getLastNotice());
            return;
        }
        ItemKey cell = ItemKeyAdapter.getUniversalFluidCellKey();
        if (request.origin == null) request.origin = feet;
        CraftPlanning.sortStations(stations, request.origin);
        List<?> context = QueuePlanCache.context(request.generation, InGameRecipeSource.get().getIndexRevision(),
                StorageAccessConfig.get().getRevision(), RtsI18n.activeLanguageCode(), request.origin, cell, stations);
        var recovered = request.recovery == null ? Map.<ItemKey, Integer>of()
                : request.recovery.intermediates.available(item -> JobRecoveryManager.countTargetInInventory(mc, item));
        if (!recovered.isEmpty()) context = List.of(context, recovered);
        ProductionPlan plan = null;
        try {
            if (request.result != null) plan = request.result.join();
        } catch (CompletionException | java.util.concurrent.CancellationException error) {
            pendingPlan = null;
            GtnhRtsMod.LOG.error("Could not plan production for " + request.target, error);
            planningFailed(request, RtsI18n.zhEn("规划中断 ", "Planning interrupted for ") + request.target.displayName, error, null);
            return;
        }
        var candidates = queueCandidates(mc, request, index);
        if (request.result != null && (!context.equals(request.context) || !candidates.equals(request.scheduled)
                || request.batch != null && CraftPlanning.staleQueue(request.batch.join(), request.stock, stock, cell)
                || CraftPlanning.stale(request.count, needed, request.stock, stock, request.pins, pins, plan, cell))) {
            if (++request.retries > 3) {
                pendingPlan = null;
                String change = request.count != needed ? RtsI18n.zhEn("需求数量", "Requested amount")
                        : !request.pins.equals(pins) ? RtsI18n.zhEn("指定配方", "Selected recipe")
                        : !candidates.equals(request.scheduled) ? RtsI18n.zhEn("合成队列", "Order queue")
                        : !context.equals(request.context) ? RtsI18n.zhEn("工作站或配方设置", "Station or recipe settings")
                        : RtsI18n.zhEn("所需材料库存", "Required stock");
                String reason = change + RtsI18n.zhEn("在规划时发生变化", " changed during planning");
                if (plan != null && !plan.success && !plan.missing.isEmpty()) {
                    String gaps = plan.missing.stream().filter(gap -> gap.item != null)
                            .map(gap -> TaskReport.join(gap.item.displayName, gap.reason))
                            .distinct().limit(3).collect(java.util.stream.Collectors.joining(" / "));
                    if (!gaps.isBlank()) reason = TaskReport.join(reason,
                            RtsI18n.zhEn("上次方案缺少 ", "Missing in the last plan ") + gaps);
                }
                planningFailed(request, reason, null, plan);
                return;
            }
            request.result = null;
            setNotice(RtsI18n.zhEn("库存或做法已变化，重新规划 ", "Replanning after a change to stock or method for ") + request.target.displayName);
        }
        if (request.result == null) {
            request.limits.clear();
            request.count = needed;
            request.stationCount = stations.size();
            request.stock = stock; // collectAvailableStock 已经返回独立副本
            request.pins = new LinkedHashMap<>(pins);
            request.context = context;
            GtnhRtsMod.LOG.info("[CraftPlan] {} {} x{} stations={} refresh={}",
                    ghost != null ? "projection" : request.recovery == null ? "order" : "recovery",
                    request.target.canonicalKey(), needed, stations.size(), request.retries);
            request.plannedStations = List.copyOf(stations);
            request.scheduled = candidates;
            if (candidates.size() > 1) {
                request.batch = CraftPlanning.submitQueue(++planSerial, candidates, request.stock,
                        request.plannedStations, cell, request.origin, context);
                request.result = request.batch.thenApply(plans -> plans.get(0).original());
            } else {
                request.batch = null;
                request.result = CraftPlanning.submit(++planSerial, request.target, needed, ghost != null,
                        request.stock, request.plannedStations, request.pins, cell, request.origin, context, recovered);
            }
            return;
        }
        // 恢复订单时缺机器可能连带产生“缺样板”。先用已同步的设备重算一次，不能被后者挡掉。
        if (!plan.success && request.recovery != null && !request.recheckedStations
                && plan.missing.stream().anyMatch(gap -> gap.stationMissing)) {
            if (ServerUtilitiesClaims.checkingStations()) {
                request.waitingForArea = true;
            } else {
                request.recheckedStations = true;
                ClientWarmupManager.get().requestStationScan(mc);
            }
            request.reusedScan = false;
            request.result = null;
            request.retries = 0;
            com.gtnhrts.FailureLog.event("续单缺少设备，重新核对工作区 原工作站=" + request.stationCount
                    + " 等待领地=" + request.waitingForArea);
            setNotice(RtsI18n.zhEn("正在核对原订单的设备 ", "Rechecking machines for ") + request.target.displayName);
            return;
        }
        if (!plan.success && request.recovery != null && request.recheckedStations
                && request.missingStations.isEmpty() && !ServerUtilitiesClaims.checkingStations()
                && ServerUtilitiesClaims.blockedReason().isEmpty()) {
            for (var gap : plan.missing) {
                if (gap.stationMissing && gap.item != null) request.missingStations.add(gap.item);
            }
            var retry = queue.retryMissingStations(request.entry, request.target, pins,
                    request.recovery.confirmedRecipes, request.missingStations);
            if (!retry.equals(pins)) {
                FailureLog.event("续单重新选择缺设备的子配方 " + request.missingStations);
                request.result = null;
                return;
            }
        }
        // 背包内能做的仍然可以做。领地或区块未到时，不把暂时看不见的设备记作缺失。
        if (!plan.success && !plan.hasUnavailableOutputRecipe()
                && plan.missing.stream().noneMatch(gap -> gap.missingPattern() || gap.unavailablePin())) {
            if (request.reusedScan) {
                request.reusedScan = false;
                request.result = null;
                ClientWarmupManager.get().requestStationScan(mc);
                return;
            }
            if (ServerUtilitiesClaims.checkingStations()) {
                request.waitingForArea = true;
                request.result = null;
                request.retries = 0;
                setNotice(waitingForArea(request.target, request.count).step());
                return;
            }
            if (!ServerUtilitiesClaims.blockedReason().isEmpty() && ghost == null) {
                pendingPlan = null;
                holdForArea(mc, request.recovery, request.target, request.count,
                        request.entry == null ? null : request.entry.entryId);
                return;
            }
        }
        if (ServerUtilitiesClaims.blockedReason().isEmpty()) {
            if (request.batch == null) {
                String id = request.entry != null ? request.entry.entryId
                        : request.recovery == null ? null : request.recovery.entryId;
                if (checkShortage(mc, request, id, plan, pins, cell, recovered)) return;
            } else for (var work : request.batch.join()) {
                if (checkShortage(mc, request, work.order().id(), work.original(), work.order().pins(), cell, Map.of()))
                    return;
            }
        }
        var choice = queue.toolPreferences().firstChoice(plan, pins);
        if (choice != null) {
            request.choosingTool = LiquidCommanderScreen.chooseToolMaterial(mc, choice,
                    material -> finishToolChoice(mc, request, choice, material));
            return;
        }
        pendingPlan = null;
        if (ghost != null) {
            applyProjectionPlan(mc, request, plan);
        } else if (request.recovery != null) {
            applyRecoveryPlan(mc, request, plan, index);
        } else if (request.batch != null) {
            applyQueueBatch(mc, request);
        } else {
            applyQueuePlan(mc, index, request, plan);
        }
    }

    private boolean finishToolChoice(Minecraft mc, PendingQueuePlan request, GtCraftTools.Role role, String material) {
        if (pendingPlan != request || mc.theWorld != request.world
                || request.generation != ClientWarmupManager.currentSessionGeneration()) return true;
        if (material == null) {
            pendingPlan = null;
            String reason = RtsI18n.zhEn("已暂停。继续任务时可重新选择", "Paused. Resume to choose a material for ")
                    + role.title() + RtsI18n.zhEn("的材料。", ".");
            if (request.projection != null) {
                ProjectionManager.get().setAutoBuildEnabled(false);
                releaseCraftProjection(null);
                reason = RtsI18n.zhEn("自动建造已暂停。重新开启后可选择工具材料。",
                        "Auto-build paused. Enable it again to choose a tool material.");
            } else {
                if (request.recovery == null && request.entry != null) {
                    rememberOrder(mc, JobRecoveryManager.RecoverySnapshot.beginOrder(mc, request.target,
                            request.entry.getCount(), runningQueue, request.pins).bind(request.entry.entryId));
                }
                runningQueue = false;
            }
            activeQueueEntryId = null;
            activeQueueEntryIndex = -1;
            setNotice(reason);
            sendChat(reason);
            return true;
        }
        if (!ProductionQueue.get().setToolPreference(role, material)) return false;
        // 玩家选择期间物料和工作站可能变化。丢弃试算，按新材料重新规划。
        request.choosingTool = false;
        request.result = null;
        request.retries = 0;
        return true;
    }

    private boolean checkShortage(Minecraft mc, PendingQueuePlan request, String id, ProductionPlan plan,
                                  Map<String, String> pins, ItemKey cell, Map<ItemKey, Integer> recovered) {
        if (request.limits.containsKey(plan)) return false;
        var gaps = materialGaps(plan, pins);
        gaps.keySet().removeIf(key -> plan.isProduct(key) || key.isSmelteryFluid());
        if (request.projection == null && request.entry != null && request.entry.entryId.equals(id)) {
            shortageStatus = null;
            shortageOrder = id;
            shortageNeeds = new LinkedHashMap<>();
            if (plan.materialShortage()) gaps.forEach((item, count) -> shortageNeeds.put(item,
                    StageSupplies.add(StorageCapacity.countMatching(plan.initialStockSnapshot, item), count)));
        }
        var wanted = MaterialSearch.intermediates(plan, pins);
        boolean reuse = !wanted.isEmpty() && request.projection == null;
        if (reuse || !gaps.isEmpty() || plan.success && !plan.baseResourcesUsed.isEmpty() && request.projection == null) {
            var peers = schedule.context(queueIds(), id);
            var occupied = new java.util.HashSet<BlockPos3>();
            for (var run : peers.machines()) MachinePorts.reserve(run, occupied);
            JobRecoveryManager.get().reserveMachines(mc, occupied);
            occupied.addAll(request.checkedBoxes);
            var visited = request.checkedMachines.computeIfAbsent(id, ignored -> new java.util.HashSet<>());
            request.optionalSearch = plan.success;
            if (reuse) activeCleanupOrRecovery = MaterialSearch.next(wanted,
                    visited, occupied, peers.others());
            // 外接箱也可能是本单已采用的历史库存。先按原规则验证，不能让可选回访掩盖必需的核实。
            if (activeCleanupOrRecovery == null && plan.success)
                activeChestIndex = ChestIndexAction.verifyRecorded(mc, plan.baseResourcesUsed,
                        plan.initialStockSnapshot, occupied);
            if (activeCleanupOrRecovery == null && activeChestIndex == null && reuse)
                activeChestIndex = ChestIndexAction.verifyIntermediate(mc, wanted, occupied);
            if (activeCleanupOrRecovery == null && activeChestIndex == null && reuse) {
                var boxes = StationRegistry.get().pendingOutputs(wanted.keySet(), occupied, false);
                activeChestIndex = ChestIndexAction.verifyOutput(mc, boxes, occupied);
            }
            if (activeCleanupOrRecovery == null && activeChestIndex == null && !gaps.isEmpty()) {
                gaps.forEach(wanted::putIfAbsent);
                activeCleanupOrRecovery = MaterialSearch.next(wanted,
                        visited, occupied, peers.others());
                if (activeCleanupOrRecovery == null && request.checkedStock.add(id))
                    activeChestIndex = ChestIndexAction.recheck(mc, gaps, Set.of(), wanted.keySet(), occupied);
            }
            if (!plan.success && activeCleanupOrRecovery == null && activeChestIndex == null)
                activeCleanupOrRecovery = MaterialSearch.revisit(wanted, visited, occupied, peers.others());
            if (activeCleanupOrRecovery != null || activeChestIndex != null) {
                request.checking = id;
                request.cancel();
                request.result = null;
                request.retries = 0;
                setNotice(activeChestIndex != null ? activeChestIndex.getStatusText()
                        : activeCleanupOrRecovery.getStatusText());
                return true;
            }
        }
        if (request.projection != null || !plan.materialShortage() || request.unverified.containsKey(id)) return false;
        request.limits.put(plan, CraftPlanning.capacity(++planSerial, plan, request.plannedStations, pins,
                cell, request.origin, recovered));
        return true;
    }

    private static Map<ItemKey, Integer> materialGaps(ProductionPlan plan, Map<String, String> pins) {
        Map<ItemKey, Integer> missing = new LinkedHashMap<>();
        for (var gap : plan.missing) {
            if (gap.item == null || gap.missingCount <= 0 || gap.stationMissing || gap.missingPattern()
                    || gap.unavailablePin() || !ProductionQueue.useStock(pins, gap.item)) continue;
            missing.merge(gap.item, gap.missingCount, Math::max);
        }
        return missing;
    }

    private void applyQueuePlan(Minecraft mc, int index, PendingQueuePlan request, ProductionPlan plan) {
        ProductionQueue queue = ProductionQueue.get();
        ProductionQueue.QueueEntry entry = request.entry;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        plan = request.display(entry.entryId, plan);
        entry.setLastPlan(plan);

        if (!plan.success) {
            // 无领地时仍可完成背包内的合成。失败后不再发起自动盘点。
            String blocked = ServerUtilitiesClaims.blockedReason();
            GtnhRtsMod.LOG.info("[CraftPlan] Order {} for {} x{} failed with {} stations: {}",
                    entry.entryId, entry.target.canonicalKey(), request.count, request.stationCount, plan.summary);
            // 保留原订单、数量、钉选和诊断，不再把缺料单当成已完成项移除。
            queue.history().record(entry, ProductionHistory.Result.FAILED);
            queue.setLastDiagnosticPlan(entry, plan);
            ProductionQueue.get().setSelectedIndex(index);
            holdOrder(entry, request.shortage(entry.entryId, plan), plan);
            activeQueueEntryIndex = -1;
            activeQueueEntryId = null;
            String notice = request.shortage(entry.entryId, plan);
            if (!blocked.isEmpty() && !plan.hasUnavailableOutputRecipe()
                    && plan.missing.stream().noneMatch(ProductionPlan.MissingRequirement::missingPattern)) {
                notice = blocked + " · " + notice;
            }
            logPlanningFailure(request, notice, null, plan);
            setNotice(notice);
            String problem = queue.requiresPatterns() ? RtsI18n.zhEn("请检查样板、本单做法和库存", "Check patterns, order choices and stock")
                    : plan.hasUnavailableOutputRecipe() ? RtsI18n.zhEn("未找到合成方式", "Crafting method unavailable")
                    : RtsI18n.zhEn("当前无法生产", "Cannot craft");
            MuoniumIslandBridge.publishNotice(
                    problem, notice, "warn");
            Builder3DHud.postGlobalToast(
                    notice);
            sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + notice);
            // 自动打开展示精确缺失原料与缺失机器站点的配方树界面（Bug #4）
            if (!runningQueue) RtsRecipeButton.showOrderFailure(mc);
            return;
        }

        activeQueueEntryIndex = index;
        activeQueueEntryId = entry.entryId;
        if (ProductionQueue.get().getLastDiagnosticEntry() == entry) ProductionQueue.get().clearLastDiagnosticPlan();
        activeJobIsForProjection = false;
        resetOrderRetries();
        var branches = JobRecoveryManager.planBranches(plan, request.pins);
        entry.clearRouteClearMarks();
        ProductionQueue.get().flushQueue();
        activeOrder = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, entry.target, entry.getCount(), runningQueue,
                request.pins, branches.committed()).bind(entry.entryId);
        if (schedule.hasWorkers()) activeOrder = activeOrder.sharingInventory();
        activeJob = new ProductionJob(plan, Collections.emptyMap(), activeOrder.returns, branches.mixed());
        activeJob.setPlanSource(planSource(request));
        activeJob.recordProduction(mc, activeOrder.entryId, activeOrder.originalCount, request.plannedStations,
                request.recovery != null, request.projection != null);
        JobRecoveryManager.get().saveActiveProgress(mc, activeOrder, runningQueue, activeJob);
        setNotice(plan.summary);
        sendChat(EnumChatFormatting.GREEN + RtsI18n.trf("chat.gtnhrts.starting_job",
                "[GTNH-RTS] Starting %dx %s (%d stage(s), %d stations scanned)",
                entry.getCount(), plan.orderName(), plan.stages.size(), request.stationCount));
        for (ProductionPlan.PlannedStage s : plan.stages) {
            GtnhRtsMod.LOG.info("[GTNH-RTS]   Stage: {}", s);
        }
    }

    public boolean startProduction(ItemKey target, int count) {
        if (isAutoControlActive() || hasPausedOrSuspendedJob() || hasPendingReadyProjectionOrDemolition()) {
            return enqueueOrStart(target, null, count, null);
        }
        int idx = ProductionQueue.get().addNewEntryWithPinnedRecipe(target, null, count, null);
        if (idx < 0) return false;
        return startQueueEntry(idx);
    }

    /** 界面和后台共用的坐标导航。半径为零时必须走到目标格。 */
    public void walkTo(BlockPos3 target, int radius) {
        if (target == null) return;
        stopAll(false);
        NavigationEngine.get().setGoalAndPath(radius <= 0 ? Goals.block(target) : Goals.near(target, radius));
    }

    public void walkToGround(int x, int z, int radius) {
        stopAll(false);
        NavigationEngine.get().setGoalAndPath(new Goals.GroundNear(x, z, radius), false, false, true, true);
    }

    public void walkToStation(WorldStation station) {
        if (station == null) return;
        stopAll(false);
        NavigationEngine.get().setGoalAndPath(Goals.getToBlock(station.pos));
        setNotice(RtsI18n.trf("gtnhrts.notice.walking_to", "Walking to %s @%s", station.displayName, station.pos));
    }

    public void stopAll(boolean notify) {
        requestedOrders.clear();
        preparationPaused = false;
        lastOrderHud = null;
        shortageOrder = null;
        stoppedReport.clear();
        replanningReport = null;
        waitingForPlayer = false;
        liveAction = null;
        nextRequestedEntryId = null;
        Minecraft mc = Minecraft.getMinecraft();
        boolean wasAutoActive = isAutoControlActive();
        MachinePower.end(mc, false);
        if (mc != null && mc.thePlayer != null && ClickReceipts.live().owns(mc.thePlayer.openContainer))
            HeadlessContainerHelper.requestPlayerHandoff(mc);
        ClickReceipts.live().reset();
        PuzzleController.get().stop();
        boolean wasRunningQueue = this.runningQueue;
        boolean sameSession = mc != null && mc.thePlayer != null && mc.theWorld != null
                && (tracedWorld == null || tracedWorld == mc.theWorld && tracedDimension == mc.thePlayer.dimension);
        if (sameSession) {
            if (activeJob != null && activeJob.isUserPaused() && !activeJobIsForProjection) {
                activeJob.observeManualOutput(mc);
                if (activeOrder != null) activeJob.observePausedSupply(mc, activeOrder.intermediates);
            }
            for (var worker : schedule.workers()) {
                if (!worker.job().started()) continue;
                var snap = worker.order().checkpointJob(mc, true, worker.job());
                heldOrders.put(snap.entryId, snap);
                JobRecoveryManager.get().saveParked(mc, snap);
            }
            schedule.resetWorkers();
            if (!notify && pausedProduction()) {
                schedule.pause(activeQueueEntryId, activeJob);
                activeOrder = activeOrder.sharingInventory();
            }
        } else schedule.reset();
        boolean wasJobForProjection = this.activeJobIsForProjection;
        boolean hadActiveProjection = (this.activeProjection != null
                || this.activeProjectionStep != null
                || this.pendingStructureCheckPos != null);
        boolean hadActiveDemolition = (this.activeDemolition != null || this.activeDemolitionStep != null);
        String cancellingEntryId = this.activeQueueEntryId != null
                ? this.activeQueueEntryId
                : (this.pendingPlan != null && this.pendingPlan.entry != null
                        ? this.pendingPlan.entry.entryId
                        : null);
        int cancellingEntryIdx = this.activeQueueEntryIndex;
        ItemKey cancellingTarget = (this.activeJob != null && this.activeJob.getPlan() != null)
                ? this.activeJob.getPlan().target
                : null;
        if (cancellingTarget == null && cancellingEntryId != null) {
            ProductionQueue.QueueEntry cancellingEntry = ProductionQueue.get().findByEntryId(cancellingEntryId);
            if (cancellingEntry != null) {
                cancellingTarget = cancellingEntry.target;
            }
        }
        if (cancellingTarget == null && pendingPlan != null) cancellingTarget = pendingPlan.target;
        if (cancellingTarget == null && this.pendingResumeSnapshot != null) {
            cancellingTarget = this.pendingResumeSnapshot.target;
            cancellingEntryId = this.pendingResumeSnapshot.entryId;
        }
        this.runningQueue = false;
        StorageAccessConfig.get().endProductionRange();
        if (pendingPlan != null) pendingPlan.cancel();
        pendingPlan = null;
        activeQueueEntryIndex = -1;
        activeQueueEntryId = null;
        activeJobIsForProjection = false;
        resetOrderRetries();
        if (activeProjectionStep != null) {
            activeProjectionStep.cancel(mc);
            activeProjectionStep = null;
        }
        if (activeProjection != null) {
            if (activeProjection.getStatus() != GhostProjection.Status.DONE) {
                activeProjection.setStatus(GhostProjection.Status.PENDING, "");
            }
            activeProjection = null;
        }
        ProjectionManager.get().setActiveTargetPos(null);
        pendingStructureCheckPos = null;
        pendingStructureCheckTicks = 0;
        if (activeDemolitionStep != null) {
            activeDemolitionStep.cancel(mc);
            activeDemolitionStep = null;
        }
        if (activeDemolition != null) {
            if (activeDemolition.getStatus() != DemolitionManager.Status.DONE) {
                activeDemolition.setStatus(com.gtnhrts.building.projection.DemolitionManager.Status.PENDING, "");
            }
            activeDemolition = null;
        }
        DemolitionManager.get().setActiveTargetPos(null);
        if (activeCleanupOrRecovery != null) {
            activeCleanupOrRecovery.cancel(mc);
            activeCleanupOrRecovery = null;
        }
        if (activeDirectFetch != null) {
            activeDirectFetch.cancel(mc);
            if (notify) sendChat(EnumChatFormatting.YELLOW + activeDirectFetch.getFailureReason());
            activeDirectFetch = null;
        }
        if (backpackTask != null) {
            backpackTask.cancel(mc);
            backpackTask = null;
        }
        if (activeDirectDeposit != null) {
            activeDirectDeposit.cancel(mc);
            activeDirectDeposit = null;
        }
        terminalDeposits = null;
        if (activeDirectPut != null) {
            activeDirectPut.cancel(mc);
            activeDirectPut = null;
        }
        if (activeDirectConnect != null) {
            activeDirectConnect.cancel(mc);
            activeDirectConnect = null;
        }
        if (activeDirectMine != null) {
            activeDirectMine.cancel(mc);
            activeDirectMine = null;
        }
        cancelBlueprintRead(activeBlueprintRead);
        if (activeDirectUse != null) {
            activeDirectUse.cancel(mc);
            activeDirectUse = null;
        }
        if (activeDirectStructureBuild != null) {
            activeDirectStructureBuild.cancel(mc);
            activeDirectStructureBuild = null;
        }
        pendingResumeSnapshot = null;
        if (activeChestIndex != null) {
            activeChestIndex.cancel(mc);
            activeChestIndex = null;
        }
        if (activeJob != null) {
            if (notify && activeJob.getState() == ProductionJob.State.RUNNING) {
                FailureLog.record(mc, "手动停止", FailureLog.describe(activeJob::diagnosticContext),
                        "用户主动停止运行中任务（附当前状态快照）");
            }
            if (StopAndRecoveryPolicy.shouldPersistRecoverySnapshotOnStop(
                    notify, activeJob.getState() == ProductionJob.State.RUNNING, wasJobForProjection)) {
                var saved = activeOrder.checkpointJob(sameSession ? mc : null, wasRunningQueue, activeJob);
                if (sameSession && activeJob.isPausedOrSuspended() && !saved.pendingDeliveries.isEmpty())
                    saved = saved.preserveDeliveries(JobRecoveryManager.get().load(mc));
                if (sameSession) rememberOrder(mc, saved);
                else JobRecoveryManager.get().saveBeforeWorldChange(saved);
            }
            if (notify && sameSession) {
                JobRecoveryManager.rememberLocations(activeJob.recoveryRuns());
                activeJob.heldInputs().releaseForNextOrder();
            }
            if (!notify) activeJob.closeRecording(mc, "INTERRUPTED");
            activeJob.cancel(mc);
            activeJob = null;
        }
        if (notify && sameSession) StationRegistry.get().flushStorageCacheIfNeeded(true);
        if (StopAndRecoveryPolicy.shouldCancelActiveOrderOnStop(notify, wasJobForProjection)) {
            if (cancellingEntryId != null || cancellingEntryIdx >= 0) {
                heldOrders.remove(cancellingEntryId);
                schedule.remove(cancellingEntryId);
                finishQueueEntry(cancellingEntryId, cancellingEntryIdx, ProductionHistory.Result.CANCELLED);
            }
            if (cancellingTarget != null) {
                JobRecoveryManager.get().clearForOrder(mc, cancellingEntryId, cancellingTarget);
            }
        }
        if (notify) {
            CropsNhAutoController.get().stop();
            BotaniaAutoController.get().stop();
            BloodMagicAutoController.get().stop();
            Tc4CrucibleAutoController.get().stop();
            Tc4InfusionAutoController.get().stop();
        } else {
            CropsNhAutoController.get().pauseBreeding();
            BotaniaAutoController.get().pause();
            BloodMagicAutoController.get().pause();
            Tc4CrucibleAutoController.get().pause();
            Tc4InfusionAutoController.get().pause();
        }
        BeeBreedingAutoController.get().stop();
        AutoSleepController.get().cancel(mc);
        if (notify) {
            AiAgentController.get().cancelCurrentRequest();
        }
        OreSimUiApi.get().stopMiner();
        if (MiningManager.get().surfaceOil().active()) MiningManager.get().surfaceOil().stop();
        NavigationEngine.get().cancel();
        if (wasAutoActive) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        if (notify) {
            ProjectionManager pm = ProjectionManager.get();
            DemolitionManager dm = DemolitionManager.get();
            boolean pausedBuild = StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(
                    true, hadActiveProjection, pm.isAutoBuildEnabled(), pm.size());
            boolean pausedDemo = StopAndRecoveryPolicy.shouldPauseAutoDemolishOnStop(
                    true, hadActiveDemolition, dm.isAutoDemolishEnabled(), dm.size());
            if (pausedBuild) {
                pm.setAutoBuildEnabled(false);
            }
            if (pausedDemo) {
                dm.setAutoDemolishEnabled(false);
            }
            if (pausedBuild || pausedDemo) {
                String stopToast = pausedBuild && pausedDemo
                        ? RtsI18n.zhEn("已急停任务并暂停自动建造与自动拆除",
                                "Emergency stopped task and paused auto-build & auto-demolition")
                        : (pausedBuild
                                ? RtsI18n.zhEn("已急停任务并暂停幽灵投影自动建造",
                                        "Emergency stopped task and paused ghost projection auto-build")
                                : RtsI18n.zhEn("已急停任务并暂停安全自动拆除",
                                        "Emergency stopped task and paused safe auto-demolition"));
                setNotice(stopToast);
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("一键急停", "Emergency Stop"), stopToast, "err");
                com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(stopToast, "err", true);
                GtnhRtsMod.LOG.info("[GTNH-RTS] {}", stopToast);
            } else {
                setNotice(RtsI18n.tr("gtnhrts.notice.stopped", "Stopped"));
                sendChat(EnumChatFormatting.YELLOW + RtsI18n.tr("chat.gtnhrts.stopped",
                        "[GTNH-RTS] Stopped active task and pathing."));
            }
        }
    }

    private boolean repeatedDemolitionRoute(IExecutionStep step) {
        if (step != activeDemolitionStep || activeDemolition == null
                || !(step instanceof MineBlockAction mine) || !mine.routeBlocked()) return false;
        long now = System.currentTimeMillis();
        if (lastBlockedDemolition != null && lastBlockedDimension == activeDemolition.dimensionId
                && lastBlockedDemolition.distSq(mine.getPos()) <= 16 * 16 && now - lastBlockedDemolitionMs < 30_000)
            return true;
        lastBlockedDemolition = mine.getPos();
        lastBlockedDimension = activeDemolition.dimensionId;
        lastBlockedDemolitionMs = now;
        return false;
    }

    private IExecutionStep.Status tickAction(Minecraft mc, IExecutionStep step, String type) {
        liveAction = step;
        liveActionName = type;
        IExecutionStep.Status result;
        try {
            result = step.tick(mc);
        } catch (RuntimeException | LinkageError error) {
            liveAction = null;
            if (error instanceof ClickReceipts.Hold) throw error;
            reportProblem(type, FailureLog.describe(step::getStatusText), error.getMessage());
            FailureLog.record(mc, type, step.getClass().getSimpleName(), error.getMessage(), error);
            throw error;
        }
        if (result != IExecutionStep.Status.RUNNING)
            FailureLog.event(type + " " + result + " " + FailureLog.describe(step::diagnosticDetail));
        if (step == activeDemolitionStep)
            repeatedDemolitionRoute = result == IExecutionStep.Status.FAILED && repeatedDemolitionRoute(step);
        if (result == IExecutionStep.Status.FAILED && (step != activeDemolitionStep || !repeatedDemolitionRoute)) {
            BlockPos3 pos = step instanceof StorageFetchAction fetch ? fetch.getChestPos()
                    : step instanceof DirectFetchAction direct ? direct.getChestPos()
                    : step instanceof StorageDepositAction deposit ? deposit.getChestPos()
                    : step instanceof StructureLibAutoBuildAction build ? build.getControllerPos()
                    : step instanceof MineBlockAction mine ? mine.getPos() : getHighlightedTarget();
            reportProblem(type, TaskReport.join(FailureLog.describe(step::getStatusText), TaskReport.position(pos)),
                    step.getFailureReason());
            FailureLog.record(mc, type, step.getClass().getSimpleName() + (pos == null ? "" : " target=" + pos)
                    + " " + FailureLog.describe(step::getStatusText), step.getFailureReason());
        }
        if (result == IExecutionStep.Status.FAILED || result == IExecutionStep.Status.DONE) {
            liveAction = null;
            if (result == IExecutionStep.Status.DONE) stoppedReport.clearTemporary();
        }
        return result;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getMinecraft();
        HeadlessContainerHelper.tickPlayerHandoff(mc);
        OrderStorageReturns.observeInventory(mc);
        if (mc.thePlayer == null || mc.theWorld == null) {
            HeadlessContainerHelper.tickInventoryRequest(null);
            ManualDelivery.live().reset();
            ClickReceipts.live().reset();
            ProductionHotbar.forget();
            if (wasInWorld) {
                wasInWorld = false;
                tracedWorld = tracedPlayer = tracedAction = null;

                wasManualStorageOpen = false;
                manualWindow = null;
                manualMe.reset();
                lastLookedStoragePos = null;
                stopAll(false);
                MachinePower.unload();
                heldOrders.clear();
                pendingHarvests.clear();
                ProjectionManager.get().resetForWorldUnload();
                DemolitionManager.get().resetForWorldUnload();
                com.gtnhrts.building.topdown.client.controller.ClientRtsController.get().clearState();
                com.gtnhrts.building.topdown.client.rendering.animation.PlacementAnimationRenderer.clearAll();
                StationRegistry.get().onWorldUnloadOrDisconnect();
                ItemMovements.clear();
                WorkshopTiming.clear();
                FailureLog.resetSession();
            }
            return;
        }
        if (wasInWorld && tracedWorld != null && (tracedWorld != mc.theWorld
                || tracedDimension != mc.thePlayer.dimension || tracedPlayer != mc.thePlayer)) {
            // 同名存档原地重连或重生时也不能沿用上一角色的领地。
            ServerUtilitiesClaims.reset();
            ManualDelivery.live().reset();
            // 维度切换或死亡重建玩家时，旧窗口和在途订单都不能绑定到新世界的同坐标机器。
            if (hasActiveWorkspaceOperation())
                stopAll(false);
            heldOrders.clear();
            schedule.reset();
            pendingHarvests.clear();
            JobRecoveryManager.get().clearMemoryCache();
            ItemMovements.clear();
            WorkshopTiming.clear();
            ProductionHotbar.forget();
        }
        wasInWorld = true;
        traceSession(mc);
        FailureLog.showReceipt(mc);
        waitingForPlayer = false;
        var receipts = ClickReceipts.live();
        try {
            if (preparationPaused || activeJob != null && activeJob.isUserPaused() && !activeJobIsForProjection
                    && !hasNonProductionAutomationActive()) {
                // No dispatch context, receipt timeouts, power recovery, or queued cursor clicks while paused.
                observeDeliveries(mc);
                com.gtnhrts.production.execution.actions.MachineInputLoans.observeInventory(mc);
                ProductionHotbar.observeInventory(mc, HeadlessContainerHelper.isPersonalInventoryScreen(mc.currentScreen)
                        || HeadlessContainerHelper.isPlayerOwnedWindow(mc));
                if (activeJob != null) observePaused(mc);
                if (activeChestIndex == null) trackManualStorageOpen(mc);
                return;
            }
            var open = mc.thePlayer.openContainer;
            if (receipts.owns(mc.thePlayer.inventoryContainer) && (open == null || open.windowId == 0))
                open = mc.thePlayer.inventoryContainer;
            var status = receipts.poll(mc.getNetHandler(), open, open == null ? -1 : open.windowId);
            if (status == ClickReceipts.Outcome.PENDING) {
                NavigationEngine.get().input().stopAll(mc);
                return;
            }
            if (status == ClickReceipts.Outcome.REJECTED || status == ClickReceipts.Outcome.UNKNOWN) {
                boolean rejected = status == ClickReceipts.Outcome.REJECTED;
                IExecutionStep direct = directInteraction();
                boolean resumed = direct != null ? (rejected ? direct.reconcileRejected(mc) : direct.reopenLostOutput(mc))
                        : activeJob != null && activeJob.reconcileClick(mc, rejected);
                if (resumed) {
                    FailureLog.event("当前操作已接管核对 " + status + " " + receipts.reviewDetail());
                    receipts.reset();
                    return;
                }
                throw new ClickReceipts.Hold(receipts.failureReason(mc.getNetHandler(), open, open == null ? -1 : open.windowId));
            }
            receipts.reset();
            // 关屏动画期间仍接收回执、放下光标上的物品。光标一空就先交还画面，再启动下一次搬运。
            if (mc.currentScreen instanceof LiquidCommanderScreen screen && screen.closingCommander()
                    && isContainerAutomationActive() && mc.thePlayer.inventory.getItemStack() == null) {
                NavigationEngine.get().input().stopAll(mc);
                return;
            }
            ClickReceipts.enterDispatch();
            tickAutomation(mc);
        } catch (ClickReceipts.Hold hold) {
            ClickReceipts.leaveDispatch();
            if (!recoverAcceptedWindowLoss(mc, receipts, hold.getMessage())
                    && !recoverHeldItem(mc, receipts, hold.getMessage())) {
                holdForReview(mc, hold.getMessage());
            }
        } finally {
            ClickReceipts.leaveDispatch();
            // 暂停、等待收货、自动盘点和顺延时仍要用原来的工作范围。
            if (activeJob == null && pendingPlan == null && pendingResumeSnapshot == null
                    && !runningQueue) {
                StorageAccessConfig.get().endProductionRange();
            }
        }
    }

    private void applyLineEdits() {
        var store = com.gtnhrts.production.lines.ProductionLineStore.get();
        int expected = store.pendingCount();
        int applied = store.applyDeferred();
        if (expected > applied) setNotice(RtsI18n.zhEn("设备或配置已变化，请重新编辑产线 × ",
                "Changed devices or settings. Review lines × ") + (expected - applied));
        else if (applied > 0) setNotice(RtsI18n.zhEn("产线更改已生效 × ", "Line changes applied × ") + applied);
    }

    /**
     * 服务端已确认本批次全部点击（S32 accepted）、仅因窗口紧接着关闭/丢失而触发 UNKNOWN Hold 时，
     * 优先尝试按背包增量核验或标记已确认以衔接重开守恒对账，避免无谓中断自动化进度。
     */
    private boolean recoverAcceptedWindowLoss(Minecraft mc, ClickReceipts receipts, String reason) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        if (mc.thePlayer.inventory.getItemStack() != null) return false;
        if (!receipts.allAcceptedOnSameConnection(mc.getNetHandler())) return false;
        IExecutionStep direct = directInteraction();
        if (direct != null ? !direct.tryAcceptBeforeWindowLoss(mc)
                : activeJob == null || !activeJob.tryAcceptBeforeWindowLoss(mc)) return false;
        String notice = direct != null ? direct.getStatusText() : activeJob.getCurrentStepText();
        NavigationEngine.get().input().stopAll(mc);
        FailureLog.event("窗口变化但点击已获服务端确认，自动对账续跑 " + receipts.detail() + " " + reason);
        receipts.reset();
        if (notice != null && !notice.isEmpty()) setNotice(notice);
        return true;
    }

    private IExecutionStep directInteraction() {
        if (activeCleanupOrRecovery != null) return activeCleanupOrRecovery;
        if (activeDirectFetch != null) return activeDirectFetch;
        return activeDirectDeposit != null ? activeDirectDeposit : activeDirectPut;
    }

    private boolean recoverHeldItem(Minecraft mc, ClickReceipts receipts, String reason) {
        if (mc.thePlayer.inventory.getItemStack() == null) return false;
        var recovery = activeCleanupOrRecovery;
        if (recovery == null && activeJob == null) return false;
        var open = mc.thePlayer.openContainer;
        if (receipts.owns(mc.thePlayer.inventoryContainer) && (open == null || open.windowId == 0))
            open = mc.thePlayer.inventoryContainer;
        if (!receipts.canReturnCursor(mc.getNetHandler(), open, open == null ? -1 : open.windowId)) return false;
        try {
            if (recovery != null ? !recovery.recoverLineCursor(mc) : !activeJob.recoverCursor(mc)) return false;
        } catch (RuntimeException | LinkageError changed) {
            FailureLog.event("无法确认光标来源 " + receipts.detail() + " " + changed.getClass().getSimpleName());
            return false;
        }
        NavigationEngine.get().input().stopAll(mc);
        FailureLog.event("光标归位前保留当前工序 " + receipts.detail() + " " + reason);
        receipts.reset();
        setNotice(recovery != null ? recovery.getStatusText() : activeJob.getCurrentStepText());
        return true;
    }

    private void holdForReview(Minecraft mc, String reason) {
        if (activeDirectFetch != null) reason = activeDirectFetch.progress() + " · " + reason;
        NavigationEngine.get().input().stopAll(mc);
        HeadlessContainerHelper.requestPlayerHandoff(mc);
        FailureLog.record(mc, "物品操作待核对", ClickReceipts.live().reviewDetail(), reason);
        ClickReceipts.live().reset();
        if (activeJob != null && activeJob.getState() == ProductionJob.State.RUNNING) {
            activeJob.holdForReview(mc, reason);
            if (!activeJobIsForProjection) rememberOrder(mc, checkpointJob());
        } else {
            if (activeProjectionStep != null) ProjectionManager.get().setAutoBuildEnabled(false);
            if (activeDemolitionStep != null) DemolitionManager.get().setAutoDemolishEnabled(false);
            stopAll(false);
            reportProblem("物品操作", "已停止", reason);
        }
        setNotice(reason);
        MuoniumIslandBridge.publishNotice("请核对物品", reason, "warn");
    }

    private void tickAutomation(Minecraft mc) {

        PuzzleController.get().tick(mc);
        if (PuzzleController.get().running()) {
            NavigationEngine.get().onClientTick();
            return;
        }

        // 0. 干净地关闭停止/取消后刚被拦截的迟到自动化服务端容器窗口
        HeadlessContainerHelper.tickDeferredCleanup(mc);
        HeadlessContainerHelper.tickInventoryRequest(mc);
        observeDeliveries(mc);
        com.gtnhrts.production.execution.actions.MachineInputLoans.observeInventory(mc);
        if (activeJob != null && activeJob.observeManualOutput(mc) && activeOrder != null && !activeJobIsForProjection)
            rememberOrder(mc, checkpointJob());
        ProductionHotbar.observeInventory(mc, HeadlessContainerHelper.isPersonalInventoryScreen(mc.currentScreen)
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc));
        if (!isAutoControlActive() && !hasPausedOrSuspendedJob()) ProductionHotbar.finish(mc);

        // 1. 确保在进入世界或切换维度时立即加载本地持久化仓储磁盘缓存
        StationRegistry.get().ensureDiskCacheLoaded(mc);
        StationRegistry.get().flushStorageCacheIfNeeded(false);
        if (!hasWorkspaceOperations() && com.gtnhrts.production.lines.ProductionLineStore.get().pendingCount() > 0) {
            applyLineEdits();
        }

        if (activeJob != null && activeOrder != null && !activeJobIsForProjection
                && activeJob.canYieldBeforeDispatch() && !activeJob.isPausedOrSuspended()
                && !schedule.hasWorkers() && heldOrders.keySet().stream().allMatch(id -> id.equals(activeOrder.entryId))
                && com.gtnhrts.production.lines.ProductionLineStore.get().pendingCount() > 0) {
            // 不存在在途工序，可从已核实的背包增量继续；等待管道的工序也能改为搬运。
            applyLineEdits();
            retryFromInventory(mc);
            return;
        }

        // 1b. 推进轻量级客户端虚拟机器影子模拟器（复杂度 O(K)，每台活动代理机器仅耗时 ~200ns）
        VirtualMachineShadowManager.get().tickClient(mc);

        // 2. 每当玩家手动打开箱子或 AE2 无线终端时，被动记录并更新其库存缓存
        if (activeChestIndex == null) trackManualStorageOpen(mc);
        else lastLookedStoragePos = null;

        // 2b. 每 5 tick 将客户端虚影投影及精准拆除队列与实时世界方块状态对账同步
        projectionTickCounter++;
        if (projectionTickCounter % 20 == 0) {
            ProductionQueue.get().flushQueue();
            if (StorageAccessConfig.get().hasWhitelistBlocks())
                StationRegistry.get().reconcileWhitelist(mc.theWorld);
        }
        if (projectionTickCounter % 5 == 0) {
            ProjectionManager.get().reconcileWithWorld(mc.theWorld);
            DemolitionManager.get().reconcileWithWorld(mc.theWorld);
        }

        // 接管时只观察玩家打开的窗口。不能被下面的常规让行逻辑挡住，也不驱动寻路或关窗。
        if (manualInspection()) {
            activeChestIndex.tick(mc);
            setNotice(activeChestIndex.getStatusText());
            return;
        }
        if (isContainerAutomationActive() && HeadlessContainerHelper.shouldYieldContainerActions(mc)) {
            NavigationEngine.get().input().stopAll(mc);
            waitingForPlayer = true;
            setNotice(RtsI18n.zhEn("等待玩家完成容器交互", "Waiting for player container interaction"));
            return;
        }
        // A cancelled action will no longer be ticked. Only expose actions that are still running.
        liveAction = null;
        if (MachinePower.recoverNearby(mc, (pausedProduction() || activeJob == null && !schedule.hasWorkers() && !runningQueue)
                && pendingPlan == null && pendingResumeSnapshot == null && activeChestIndex == null
                && !hasNonProductionAutomationActive() && (MachinePower.visiting() || !isAutoControlActive()))) {
            NavigationEngine.get().onClientTick();
            return;
        }
        if (backpackTask != null) {
            var step = backpackTask;
            var state = tickAction(mc, step, "随身背包");
            setNotice(state == IExecutionStep.Status.FAILED ? step.getFailureReason() : step.getStatusText());
            if (state != IExecutionStep.Status.RUNNING) {
                if (state == IExecutionStep.Status.FAILED) step.cancel(mc);
                if (!step.mining()) sendChat(getLastNotice());
                else MiningManager.get().getMiner().packingFinished(step.packingResult());
                backpackTask = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (pendingResumeSnapshot != null && activeCleanupOrRecovery == null) {
            var resume = pendingResumeSnapshot;
            pendingResumeSnapshot = null;
            beginRecovery(mc, resume);
            return;
        }
        if (activeBlueprintRead != null) {
            IExecutionStep.Status state = tickAction(mc, activeBlueprintRead, "蓝图读取");
            setNotice(state == IExecutionStep.Status.FAILED
                    ? activeBlueprintRead.getFailureReason() : activeBlueprintRead.getStatusText());
            if (state == IExecutionStep.Status.FAILED) activeBlueprintRead.cancel(mc);
            if (state != IExecutionStep.Status.RUNNING) activeBlueprintRead = null;
            NavigationEngine.get().onClientTick();
            return;
        }
        if (pendingPlan != null && activeChestIndex == null && activeCleanupOrRecovery == null) {
            tickQueuePlanning(mc);
            return;
        }

        // 3. 若纯客户端自动箱子索引回退流程处于活动状态，推进其执行
        if (activeChestIndex != null) {
            activeChestIndex.tick(mc);
            setNotice(activeChestIndex.getStatusText());
            if (activeChestIndex.isDone()) {
                if (activeChestIndex.stockReport() != null) lastStockCheck = activeChestIndex.stockReport();
                if (pendingPlan != null) {
                    pendingPlan.checkedBoxes.addAll(activeChestIndex.checkedSources());
                    pendingPlan.checkedBoxes.addAll(activeChestIndex.unreadSources());
                    if (!pendingPlan.optionalSearch || !activeChestIndex.optionalOutput()) {
                        pendingPlan.unreadBoxes.addAll(activeChestIndex.unreadSources());
                        if (!activeChestIndex.unverified().isEmpty())
                            pendingPlan.unverified.putIfAbsent(pendingPlan.checking, activeChestIndex.unverified());
                    }
                    if (activeChestIndex.foundAlternative()) pendingPlan.checkedStock.remove(pendingPlan.checking);
                }
                activeChestIndex = null;
            }
            if (!manualInspection()) NavigationEngine.get().onClientTick();
            return;
        }

        // 3b. 推进中断任务机器产物回收 / 按需容器残留清理动作
        if (activeCleanupOrRecovery != null) {
            IExecutionStep.Status cst = tickAction(mc, activeCleanupOrRecovery, "回收");
            if (activeCleanupOrRecovery.findingMaterials()) {
                setNotice(activeCleanupOrRecovery.getStatusText());
                if (cst == IExecutionStep.Status.FAILED) {
                    String problem = activeCleanupOrRecovery.getFailureReason();
                    if (activeCleanupOrRecovery.unsettledMove()) {
                        holdForReview(mc, problem);
                        return;
                    }
                    if (pendingPlan != null && !pendingPlan.optionalSearch)
                        pendingPlan.unverified.put(pendingPlan.checking, problem);
                    activeCleanupOrRecovery.cancel(mc);
                }
                if (cst != IExecutionStep.Status.RUNNING) activeCleanupOrRecovery = null;
                NavigationEngine.get().onClientTick();
                return;
            }
            var balances = activeCleanupOrRecovery.takeBalanceUpdate();
            if (balances != null && pendingResumeSnapshot != null) {
                pendingResumeSnapshot = pendingResumeSnapshot.withFluidBalances(balances);
                if (!activeJobIsForProjection) rememberOrder(mc, pendingResumeSnapshot);
            }
            int received = activeCleanupOrRecovery.takeReceivedTarget();
            int prior = activeCleanupOrRecovery.takePreviousTarget();
            var recovered = activeCleanupOrRecovery.takeRecoveredOutputs();
            if (!recovered.isEmpty() && pendingResumeSnapshot != null) {
                var items = pendingResumeSnapshot.intermediates.received(recovered,
                        key -> JobRecoveryManager.countTargetInInventory(mc, key));
                pendingResumeSnapshot = pendingResumeSnapshot.withIntermediates(items);
            }
            if ((received > 0 || prior > 0 || !recovered.isEmpty()) && pendingResumeSnapshot != null && !activeJobIsForProjection) {
                pendingResumeSnapshot = pendingResumeSnapshot.withPreviousOutput(prior).receivedTarget(received);
                rememberOrder(mc, pendingResumeSnapshot);
            }
            setNotice(activeCleanupOrRecovery.getStatusText());
            if (cst == IExecutionStep.Status.DONE || cst == IExecutionStep.Status.FAILED) {
                JobRecoveryManager.RecoverySnapshot resumeSnap = pendingResumeSnapshot;
                pendingResumeSnapshot = null;
                boolean linePickup = activeCleanupOrRecovery.collectingLine();
                var skipped = activeCleanupOrRecovery.skippedMachines();
                if (!skipped.isEmpty()) sendChat(RtsI18n.zhEn("跳过已保护或已变更的机器，未收取其中的物品 ",
                        "Skipped protected or changed machines without collecting ") + skipped);
                String failure = activeCleanupOrRecovery.getFailureReason();
                if (cst == IExecutionStep.Status.FAILED) activeCleanupOrRecovery.cancel(mc);
                activeCleanupOrRecovery = null;
                if (resumeSnap != null && cst == IExecutionStep.Status.FAILED) {
                    String msg = RtsI18n.zhEn("回收未完成，暂停补料。", "Harvest incomplete. Refill paused. ") + failure;
                    if (activeJobIsForProjection) releaseCraftProjection(msg);
                    else {
                        rememberOrder(mc, resumeSnap);
                        holdOrder(ProductionQueue.get().findByEntryId(resumeSnap.entryId), msg, null);
                    }
                    activeQueueEntryId = null;
                    activeQueueEntryIndex = -1;
                    setNotice(msg);
                    if (!activeJobIsForProjection) lastOrderHud = ProductionHud.message(resumeSnap.target.displayName,
                            resumeSnap.confirmedOutput, resumeSnap.originalCount, ProductionHud.liquid(resumeSnap.target),
                            TaskReport.State.HELD, "", RtsI18n.zhEn("收货受阻，请核对原机", "Check output at the original machine"));
                    sendChat(msg);
                } else if (resumeSnap != null) {
                    if (linePickup) beginRecovery(mc, resumeSnap);
                    else {
                        for (var pos : resumeSnap.inFlightMachines)
                            if (!skipped.contains(pos)) StationRegistry.get().inspectedOutput(pos, null);
                        finishResumeAfterHarvest(mc, resumeSnap);
                    }
                } else {
                    setNotice(cst == IExecutionStep.Status.FAILED ? failure
                            : RtsI18n.tr("gtnhrts.cleanup.done", "Container residual cleanup complete"));
                }
            }
            NavigationEngine.get().onClientTick();
            return;
        }

        // 3c. 若直接取物（FETCH）或多余杂物卸货（DEPOSIT）动作处于活动状态，推进其执行
        if (activeDirectFetch != null) {
            var request = activeDirectFetch;
            IExecutionStep.Status fst = tickAction(mc, request, "取物");
            if (activeDirectFetch != request) return;
            if (fst == IExecutionStep.Status.RUNNING) {
                setNotice(activeDirectFetch.getStatusText());
            } else {
                setNotice(fst == IExecutionStep.Status.DONE
                        ? RtsI18n.zhEn("取料完成 · ", "Fetch complete · ") + activeDirectFetch.progress()
                        : (RtsI18n.zhEn("取料失败: ", "Fetch failed: ") + activeDirectFetch.getFailureReason()));
                if (fst == IExecutionStep.Status.FAILED) activeDirectFetch.cancel(mc);
                activeDirectFetch = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (activeDirectDeposit != null) {
            IExecutionStep.Status dst = tickAction(mc, activeDirectDeposit, "存仓");
            setNotice(activeDirectDeposit.getStatusText());
            if (dst == IExecutionStep.Status.DONE || dst == IExecutionStep.Status.FAILED) {
                if (dst == IExecutionStep.Status.FAILED) {
                    setNotice(RtsI18n.zhEn("存仓失败 · ", "Deposit failed · ") + activeDirectDeposit.getFailureReason());
                } else if (activeDirectDeposit.getDepositedCount() == 0) {
                    setNotice(activeDirectDeposit.getDepositAttempts() > 0
                            ? RtsI18n.zhEn("未确认存入，请检查容量与权限", "Deposit unconfirmed. Check capacity and permissions.")
                            : RtsI18n.zhEn("空位已足够或没有可整理物品", "Enough space or no eligible items"));
                } else {
                    setNotice(RtsI18n.zhEn("存仓整理完成", "Storage deposit complete"));
                }
                if (dst == IExecutionStep.Status.FAILED) activeDirectDeposit.cancel(mc);
                activeDirectDeposit = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (activeDirectPut != null) {
            IExecutionStep.Status pst = tickAction(mc, activeDirectPut, "装填");
            setNotice(activeDirectPut.getStatusText());
            if (pst == IExecutionStep.Status.DONE || pst == IExecutionStep.Status.FAILED) {
                finishDirectPut(mc, pst == IExecutionStep.Status.DONE);
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (activeDirectConnect != null) {
            IExecutionStep.Status wst = tickAction(mc, activeDirectConnect, "管道连接");
            setNotice(activeDirectConnect.getStatusText());
            if (wst == IExecutionStep.Status.DONE || wst == IExecutionStep.Status.FAILED) {
                setNotice(wst == IExecutionStep.Status.DONE
                        ? RtsI18n.zhEn("管道连接完成", "Pipe connection complete")
                        : (RtsI18n.zhEn("管道连接失败: ", "Pipe connection failed: ") + activeDirectConnect.getFailureReason()));
                activeDirectConnect = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (activeDirectMine != null) {
            IExecutionStep.Status mst = tickAction(mc, activeDirectMine, "拆除");
            setNotice(activeDirectMine.getStatusText());
            if (mst == IExecutionStep.Status.DONE || mst == IExecutionStep.Status.FAILED) {
                setNotice(mst == IExecutionStep.Status.DONE
                        ? RtsI18n.zhEn("拆除完成", "Demolition complete")
                        : (RtsI18n.zhEn("拆除失败: ", "Demolition failed: ") + activeDirectMine.getFailureReason()));
                activeDirectMine = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }
        if (activeDirectUse != null) {
            IExecutionStep.Status ust = tickAction(mc, activeDirectUse, "使用物品");
            setNotice(activeDirectUse.getStatusText());
            if (ust == IExecutionStep.Status.DONE || ust == IExecutionStep.Status.FAILED) {
                setNotice(ust == IExecutionStep.Status.DONE
                        ? RtsI18n.zhEn("物品使用完成", "Item use complete")
                        : (RtsI18n.zhEn("物品使用失败: ", "Item use failed: ") + activeDirectUse.getFailureReason()));
                activeDirectUse = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }

        // 4. 推进当前活动的生产任务（来自手动队列或由虚影投影自动触发）
        if (activeJob != null) {
            if (!dispatchQueue(mc)) return;
            if (activeJobIsForProjection && activeProjection != null && !activeJob.isPausedOrSuspended()
                    && activeJob.canYieldBeforeDispatch() && projectionTickCounter % 5 == 0
                    && (ProjectionManager.get().getProjection(activeProjection.dimensionId, activeProjection.pos) != activeProjection
                    || JobRecoveryManager.countTargetInInventory(mc, activeJob.getPlan().target) > 0
                    || !activeJob.getPlan().target.equals(activeProjection.nextMaterial()))) {
                activeJob.cancel(mc);
                activeJob = null;
                NavigationEngine.get().cancel();
                releaseCraftProjection(null);
                return;
            }
            var row = activeJobIsForProjection ? null : ProductionQueue.get().findByEntryId(activeQueueEntryId);
            boolean resized = row != null && activeOrder != null
                    && activeJob.needsNewTotal(row.getCount() != activeOrder.originalCount);
            if (resized && activeJob.readyForNewTotal() && !ClickReceipts.live().unsettled()) {
                resetOrderRetries();
                retryFromInventory(mc);
                return;
            }
            ProductionHotbar.beginStep(mc);
            try {
                ProductionInventory.protect(activeJob.heldInputs(), mc.thePlayer.inventory.mainInventory);
                activeJob.tickOrder(mc, resized);
                if (activeJob.canFinishDeferredPause()) pauseActiveJob();
                int previous = activeJob.takePreviousTargetGain();
                if (previous > 0 && !activeJobIsForProjection && activeOrder != null) {
                    activeOrder = activeOrder.withPreviousOutput(previous);
                    rememberOrder(mc, checkpointJob());
                }
            } catch (RuntimeException | LinkageError error) {
                if (error instanceof ClickReceipts.Hold) throw error;
                FailureLog.record(mc, "合成异常", FailureLog.describe(activeJob::diagnosticContext), error.getMessage(), error);
                throw error;
            } finally {
                ProductionInventory.protect(null, null);
                ProductionHotbar.endStep();
            }
            // 同一 tick 发出的点击还没有经过窗口和服务端回执校验，不能提前结束订单或重投。
            if (ClickReceipts.live().unsettled()) return;
            if (resized && (activeJob.readyForNewTotal() || activeJob.getState() == ProductionJob.State.COMPLETED)) {
                resetOrderRetries();
                retryFromInventory(mc);
                return;
            }
            if (activeJob.needsToolReplan()) {
                retryFromInventory(mc);
                return;
            }
            if (!activeJobIsForProjection && projectionTickCounter % 20 == 0
                    && activeJob.getState() == ProductionJob.State.RUNNING) {
                JobRecoveryManager.get().saveActiveProgress(mc, activeOrder, runningQueue, activeJob);
            }
            if (activeJobIsForProjection && activeProjection != null) {
                activeProjection.setStatus(GhostProjection.Status.CRAFTING, activeJob.getCurrentStepText());
            }
            ProductionJob.State st = activeJob.getState();
            if (st == ProductionJob.State.COMPLETED) {
                // A resumed plan may cover only the last few items. Report the whole order to the player.
                String doneMsg = activeJobIsForProjection || activeOrder == null ? activeJob.getCurrentStepText()
                        : activeJob.completionText(activeOrder.originalCount);
                FailureLog.event("合成完成 " + doneMsg);
                if (!activeJobIsForProjection) {
                    ProductionHotbar.orderCompleted();
                    Map<String, String> route = activeJob.getSuccessfulRoute();
                    if (!route.isEmpty() && activeJob.getPlan().stages.stream()
                            .noneMatch(s -> ToolReplacement.isReplacement(s.recipe.recipeId))) {
                        ProductionQueue.get().rememberSuccessfulRoute(activeJob.getPlan().target, route);
                    }
                    JobRecoveryManager.get().clearForOrder(mc, activeOrder.entryId, activeOrder.target);
                }
                setNotice(doneMsg);
                if (!activeJobIsForProjection && activeOrder != null) {
                    var card = productionHud();
                    if (card != null) lastOrderHud = card.completed();
                }
                sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + doneMsg);
                int finishedIdx = activeQueueEntryIndex;
                String finishedEntryId = activeQueueEntryId;
                boolean wasProj = activeJobIsForProjection;
                activeJob.heldInputs().releaseForNextOrder();
                activeJob = null;
                if (heldOrders.isEmpty() && !schedule.hasWorkers()) applyLineEdits();
                resetOrderRetries();
                activeQueueEntryIndex = -1;
                activeQueueEntryId = null;
                activeJobIsForProjection = false;

                if (wasProj && activeProjection != null) {
                    // 虚影投影所需的机器/方块已合成完毕 -> 立即走过去将其实际放置到位！
                    GhostProjection proj = activeProjection;
                    if (ProjectionManager.get().getProjection(proj.pos) != null) {
                        proj.setStatus(GhostProjection.Status.PLACING,
                                RtsI18n.tr("gtnhrts.projection.status.placing", "Placing"));
                        resumeProjectionAfterSupply(mc, proj);
                    } else {
                        activeProjection = null;
                        ProjectionManager.get().setActiveTargetPos(null);
                        pendingStructureCheckPos = null;
                        pendingStructureCheckTicks = 0;
                    }
                } else {
                    heldOrders.remove(finishedEntryId);
                    schedule.remove(finishedEntryId);
                    finishQueueEntry(finishedEntryId, finishedIdx, ProductionHistory.Result.COMPLETED);
                    if (QueueDispatchLogic.shouldAutoAdvanceAfterCompletion(runningQueue, ProductionQueue.get().size())) {
                        advanceQueue(finishedIdx);
                    } else {
                        runningQueue = false;
                    }
                }
            } else if (st == ProductionJob.State.FAILED) {
                if (activeJob.refreshBlockedMachine(mc, activeJobAutoReplanCount)) {
                    replanningReport = activeJob.taskReport().retry(++activeJobAutoReplanCount);
                    retryFromInventory(mc);
                    return;
                }
                String failMsg = activeJob.getCurrentStepText();
                String rawFailReason = activeJob.getFailureReason();
                String issue = rawFailReason == null || rawFailReason.isBlank() ? failMsg : rawFailReason;
                // Bug #107：针对概率产出因随机数（RNG）欠产的自动差额重规划（最多重试 10 轮）
                // 以及 Bug #83/#9：当 GT 工具损坏或部件加工台/合成材料变化时自动重规划恢复！
                // 证实缺排液容器时先回收在途机器，再复核库存，不能直接重放投料动作。
                boolean isChancedShortfall = StopAndRecoveryPolicy.isChancedShortfall(failMsg, rawFailReason);
                boolean retryGui = StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                        rawFailReason, activeJobGuiClosedReplanCount, activeJob.hasCompletedProductionStage());
                boolean isToolOrMissShortfall = (failMsg != null
                        && (failMsg.contains("Missing crafting ingredient")
                                || failMsg.contains("Missing Part Builder material")
                                || StopAndRecoveryPolicy.shouldReplanMissingCraftPreview(rawFailReason)
                                || failMsg.contains("Missing Chisel tool")
                                || failMsg.contains("Missing fluid in inventory")
                                || failMsg.contains("MISS_TOOL[")
                                || failMsg.contains("MISS[")))
                        || StopAndRecoveryPolicy.shouldRecoverDrainCells(activeJob, activeJobAutoReplanCount)
                        || StopAndRecoveryPolicy.shouldAutoReplanMissingWaterContainer(rawFailReason, activeJobAutoReplanCount);
                // 长单取料期间库存可能改变。沿用 F6 的剩余量计算，保留已完成的产物和手动钉选。
                boolean retryInputs = activeJob.shouldReplanInputStall(activeJobAutoReplanCount, reviewedShortfalls);
                if ((isChancedShortfall && activeJobChancedReplanCount < 10)
                        || retryGui
                        || retryInputs
                        || (isToolOrMissShortfall && activeJobAutoReplanCount < StopAndRecoveryPolicy.MAX_MATERIAL_REPLANS)) {
                    if (isChancedShortfall) activeJobChancedReplanCount++;
                    else if (retryGui) activeJobGuiClosedReplanCount++;
                    else activeJobAutoReplanCount++;
                    GtnhRtsMod.LOG.info("[CraftPlan] Rechecking {} after failure: {}", activeOrder.target, rawFailReason);
                    replanningReport = activeJob.taskReport().retry(activeJobAutoReplanCount
                            + activeJobChancedReplanCount + activeJobGuiClosedReplanCount);
                    FailureLog.event("自动复核 物料=" + activeJobAutoReplanCount + " 开窗=" + activeJobGuiClosedReplanCount
                            + " 概率=" + activeJobChancedReplanCount + " " + issue);
                    retryFromInventory(mc, isChancedShortfall ? activeJob.chancedShortfallOutput() : null);
                    if (retryInputs && pendingPlan != null) pendingPlan.previousInputStall = rawFailReason;
                    return;
                }
                if (!activeJobIsForProjection && !schedule.hasWorkers() && ProductionQueue.get().size() <= 1
                        && activeJob.pauseForMissingInputs(mc)) {
                    rememberPause(mc);
                    setNotice(issue);
                    return;
                }
                FailureLog.record(mc, "合成执行", FailureLog.describe(activeJob::diagnosticContext), issue
                        + "\n最终暂停 已完成=" + activeJob.getCompletedStageCount() + "/" + activeJob.getPlan().stages.size()
                        + " 在途=" + activeJob.getRunningMachineCount() + " 重试次数="
                        + (activeJobGuiClosedReplanCount + activeJobAutoReplanCount + activeJobChancedReplanCount));
                if (!activeJobIsForProjection && !schedule.hasWorkers() && ProductionQueue.get().size() <= 1
                        && activeJob.pauseForLoadedMachine(mc)) {
                    rememberPause(mc);
                    setNotice(issue);
                    sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + issue);
                    return;
                }
                stoppedReport.remember(activeJob.taskReport(), activeJobIsForProjection ? null : activeQueueEntryId,
                        System.currentTimeMillis(), activeJob.stoppedMachine(), activeJob.stoppedGuidance());
                GtnhRtsMod.LOG.warn("[CraftPlan] Holding order {} (completed={}/{}, running={}, GUI retries={}, "
                                + "material retries={}, chance retries={}): {}", activeOrder.target,
                        activeJob.getCompletedStageCount(), activeJob.getPlan().stages.size(),
                        activeJob.getRunningMachineCount(), activeJobGuiClosedReplanCount,
                        activeJobAutoReplanCount, activeJobChancedReplanCount, rawFailReason);
                // 普通生产失败只暂停，保留订单和在途机器。投影失败仍由投影队列负责重试。
                if (activeJobIsForProjection) {
                    JobRecoveryManager.RecoverySnapshot snap = checkpointJob();
                    if (activeProjection != null && snap.needsHarvest()) pendingHarvests.put(activeProjection, snap);
                    releaseCraftProjection(failMsg);
                } else {
                    rememberOrder(mc, checkpointJob());
                    if (runningQueue && activeQueueEntryId != null)
                        schedule.hold(activeQueueEntryId, failMsg, activeJob.outstanding(), activeJob.recoveryRuns());
                    ProductionQueue queue = ProductionQueue.get();
                    queue.history().record(queue.findByEntryId(activeQueueEntryId), ProductionHistory.Result.FAILED);
                    int failedIndex = queue.indexOfEntryId(activeQueueEntryId);
                    if (failedIndex >= 0) queue.setSelectedIndex(failedIndex);
                    failMsg = RtsI18n.zhEn("合成已暂停。解决问题后，点“继续合成”。", "Order retained. Fix the issue and resume. ") + failMsg;
                }
                setNotice(failMsg);
                sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + failMsg);
                activeJob = null;
                resetOrderRetries();
                activeQueueEntryIndex = -1;
                activeQueueEntryId = null;
                if (runningQueue && mc.thePlayer.inventory.getItemStack() == null && !ClickReceipts.live().unsettled())
                    advanceQueue(-1);
                else runningQueue = false;
            }
            // 生产任务处于挂起、暂停或后台等机器完工的空闲期时，同样允许触发夜间自动找床睡眠。
            AutoSleepController.get().tick(mc, isBusyForAutoSleep());
            NavigationEngine.get().onClientTick();
            return;
        }

        if (activeDirectStructureBuild != null) {
            IExecutionStep.Status sbs = tickAction(mc, activeDirectStructureBuild, "多方块建造");
            setNotice(activeDirectStructureBuild.getStatusText());
            if (sbs == IExecutionStep.Status.DONE || sbs == IExecutionStep.Status.FAILED) {
                String msg = (sbs == IExecutionStep.Status.DONE)
                        ? (RtsI18n.zhEn("全息投影仪 AE2 自动建造完成 @", "Hologram Projector AE2 auto-build complete @")
                                + activeDirectStructureBuild.getControllerPos())
                        : (RtsI18n.zhEn("全息投影仪自动建造结束: ", "Hologram Projector auto-build finished: ")
                                + activeDirectStructureBuild.getFailureReason());
                setNotice(msg);
                sendChat((sbs == IExecutionStep.Status.DONE ? EnumChatFormatting.GREEN : EnumChatFormatting.YELLOW)
                        + "[GTNH-RTS] " + msg);
                activeDirectStructureBuild = null;
            }
            NavigationEngine.get().onClientTick();
            return;
        }

        // 5. 推进当前活动的虚影投影取物 / 放置步骤
        if (activeProjectionStep != null) {
            int curDim = ProjectionManager.dimensionOf(mc.theWorld);
            // 若用户在执行中途删除了该投影或切换了维度，干净地取消动作
            if (activeProjection != null
                    && (activeProjection.dimensionId != curDim
                            || ProjectionManager.get().getProjection(activeProjection.dimensionId, activeProjection.pos) != activeProjection)) {
                activeProjectionStep.cancel(mc);
                activeProjectionStep = null;
                if (activeProjection.dimensionId != curDim
                        && activeProjection.getStatus() != GhostProjection.Status.DONE) {
                    activeProjection.setStatus(GhostProjection.Status.PENDING, "");
                }
                activeProjection = null;
                ProjectionManager.get().setActiveTargetPos(null);
                pendingStructureCheckPos = null;
                pendingStructureCheckTicks = 0;
                NavigationEngine.get().onClientTick();
                return;
            }
            IExecutionStep.Status st = tickAction(mc, activeProjectionStep, "投影建造");
            setNotice(activeProjectionStep.getStatusText());
            if (activeProjection != null) {
                activeProjection.setStatus(
                        activeProjectionStep instanceof BlockPlaceAction
                                || activeProjectionStep instanceof BlueprintAssemblyAction
                                || activeProjectionStep instanceof WrenchConnectAction
                                ? GhostProjection.Status.PLACING
                                : GhostProjection.Status.FETCHING,
                        activeProjectionStep.getStatusText());
            }
            if (st == IExecutionStep.Status.DONE) {
                IExecutionStep finished = activeProjectionStep;
                activeProjectionStep = null;
                if ((finished instanceof StorageFetchAction
                        || finished instanceof Ae2PickBlockFetchAction)
                        && activeProjection != null) {
                    // Bug #6：在一路跑回施工现场之前，先串联访问同一仓储区内相邻的箱子/抽屉，
                    // 跑一趟就把多方块结构或多组建造所需的剩余材料尽可能一次性拿齐！
                    StorageFetchAction nextChained = tryChainNearbyProjectionFetch(mc, activeProjection);
                    if (nextChained != null) {
                        activeProjection.setStatus(GhostProjection.Status.FETCHING,
                                RtsI18n.tr("gtnhrts.projection.status.fetching", "Fetching from storage"));
                        activeProjectionStep = nextChained;
                    } else {
                        projectionChainFetchCount = 0;
                        projectionVisitedChestsThisTrip.clear();
                        activeProjection.setStatus(GhostProjection.Status.PLACING,
                                RtsI18n.tr("gtnhrts.projection.status.placing", "Placing"));
                        resumeProjectionAfterSupply(mc, activeProjection);
                    }
                } else if (activeProjection != null) {
                    GhostProjection doneProj = activeProjection;
                    if (doneProj.setup != null && (finished instanceof BlockPlaceAction
                            || finished instanceof BlueprintAssemblyAction && !doneProj.setupComplete())) {
                        doneProj.setStatus(GhostProjection.Status.PENDING, "等待蓝图配置");
                        activeProjection = null;
                        ProjectionManager.get().setActiveTargetPos(null);
                        return;
                    }
                    ProjectionManager.get().removeProjection(doneProj.dimensionId, doneProj.pos);
                    doneProj.setStatus(GhostProjection.Status.DONE, "");
                    activeProjection = null;
                    ProjectionManager.get().setActiveTargetPos(null);
                    pendingStructureCheckPos = null;
                    pendingStructureCheckTicks = 0;
                    String msg = RtsI18n.trf("chat.gtnhrts.projection.placed",
                            "[GTNH-RTS] Placed %s @(%d, %d, %d)",
                            doneProj.itemKey.displayName, doneProj.pos.x, doneProj.pos.y, doneProj.pos.z);
                    setNotice(msg);
                    sendChat(EnumChatFormatting.GREEN + msg);
                    // IV 阶段后 AE2 + StructureLib 原生多方块自动搭建交接：
                    // 最多等待 12 tick 让 GT5u 的 BaseMetaTileEntity 同步包填好客户端 mMetaTileEntity，
                    // 确保 StructureLibBridge 能够可靠识别出 ISurvivalConstructable 多方块控制器！
                    if (ProjectionManager.get().isUseStructureLibAutoBuild()
                            && StructureLibBridge.isAvailable()
                            && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
                        pendingStructureCheckPos = doneProj.pos;
                        pendingStructureCheckTicks = 12;
                    }
                }
            } else if (st == IExecutionStep.Status.FAILED) {
                IExecutionStep failedStep = activeProjectionStep;
                String reason = failedStep.getFailureReason();
                failedStep.cancel(mc);
                activeProjectionStep = null;
                if (failedStep instanceof Ae2PickBlockFetchAction && activeProjection != null) {
                    // AE2 直接拉取未命中（例如 ME 网络中已断货）-> 记录短暂冷却，并在下一 tick 立即回退至
                    // 实体箱子提取或多级自动合成，且不对该虚影投影施加失败惩罚！
                    recentAe2PickBlockMissMs.put(((Ae2PickBlockFetchAction) failedStep).getTarget().canonicalKey(), System.currentTimeMillis());
                    activeProjection.setStatus(GhostProjection.Status.PENDING, "");
                    activeProjection = null;
                    ProjectionManager.get().setActiveTargetPos(null);
                    pendingStructureCheckPos = null;
                    pendingStructureCheckTicks = 0;
                    GtnhRtsMod.LOG.info("[Projection] AE2 direct pull missed ({}) -> falling back to chests/crafting", reason);
                } else if (activeProjection != null) {
                    activeProjection.recordFailure(reason, 12000L);
                    sendChat(EnumChatFormatting.RED + RtsI18n.trf("chat.gtnhrts.projection.failed",
                            "[GTNH-RTS] Projection %s @(%d,%d,%d) failed: %s",
                            activeProjection.itemKey.displayName,
                            activeProjection.pos.x, activeProjection.pos.y, activeProjection.pos.z,
                            reason));
                    activeProjection = null;
                    ProjectionManager.get().setActiveTargetPos(null);
                    pendingStructureCheckPos = null;
                    pendingStructureCheckTicks = 0;
                }
                setNotice(reason);
            }
            NavigationEngine.get().onClientTick();
            return;
        }

        // 5b. 推进当前活动的 RTS 精准拆除步骤（必要时先自动提取安全的 1x1 工具，随后执行 MineBlockAction）
        if (activeDemolitionStep != null) {
            int curDim = DemolitionManager.dimensionOf(mc.theWorld);
            var demolition = DemolitionManager.get();
            if (!demolition.isAutoDemolishEnabled() || activeDemolition == null
                    || activeDemolition.dimensionId != curDim
                    || demolition.getTarget(curDim, activeDemolition.pos) != activeDemolition
                    || (!(activeDemolitionStep instanceof MineBlockAction) && !activeDemolition.validIn(mc.theWorld))) {
                pauseDemolition();
                NavigationEngine.get().onClientTick();
                return;
            }
            IExecutionStep.Status dst = tickAction(mc, activeDemolitionStep, "区域拆除");
            setNotice(activeDemolitionStep.getStatusText());
            if (activeDemolition != null) {
                activeDemolition.setStatus(
                        activeDemolitionStep instanceof MineBlockAction
                                ? DemolitionManager.Status.DEMOLISHING
                                : DemolitionManager.Status.FETCHING_TOOL,
                        activeDemolitionStep.getStatusText());
            }
            if (dst == IExecutionStep.Status.DONE) {
                IExecutionStep finished = activeDemolitionStep;
                activeDemolitionStep = null;
                if ((finished instanceof StorageFetchAction
                        || finished instanceof Ae2PickBlockFetchAction)
                        && activeDemolition != null) {
                    activeDemolition.setStatus(DemolitionManager.Status.DEMOLISHING,
                            RtsI18n.zhEn("精准安全拆除: ", "Surgical safe demolition: ") + activeDemolition.label);
                    activeDemolitionStep = new MineBlockAction(
                            activeDemolition, true, RtsConfig.avoidAoEToolsForDemolition);
                } else if (activeDemolition != null) {
                    DemolitionManager.DemolitionTarget doneDem = activeDemolition;
                    DemolitionManager.get().removeTarget(doneDem.dimensionId, doneDem.pos);
                    doneDem.setStatus(com.gtnhrts.building.projection.DemolitionManager.Status.DONE, "");
                    activeDemolition = null;
                    DemolitionManager.get().setActiveTargetPos(null);
                    String msg = RtsI18n.zhEn("[GTNH-RTS] 安全拆除完成: ", "[GTNH-RTS] Safe demolition complete: ")
                            + doneDem.label + " @" + doneDem.pos;
                    setNotice(msg);
                    GtnhRtsMod.LOG.info("[Demolition] Safely demolished {} @{}", doneDem.label, doneDem.pos);
                }
            } else if (dst == IExecutionStep.Status.FAILED) {
                IExecutionStep failedStep = activeDemolitionStep;
                String reason = failedStep.getFailureReason();
                failedStep.cancel(mc);
                activeDemolitionStep = null;
                if (failedStep instanceof Ae2PickBlockFetchAction && activeDemolition != null) {
                    ItemKey mk = ((Ae2PickBlockFetchAction) failedStep).getTarget();
                    if (mk != null) recentToolFetchMissMs.put(mk.canonicalKey(), System.currentTimeMillis());
                    activeDemolition.setStatus(com.gtnhrts.building.projection.DemolitionManager.Status.PENDING, "");
                    activeDemolition = null;
                    DemolitionManager.get().setActiveTargetPos(null);
                } else if (activeDemolition != null) {
                    activeDemolition.recordFailure(reason, 12000L);
                    if (!repeatedDemolitionRoute) sendChat(EnumChatFormatting.RED + RtsI18n.zhEn("[GTNH-RTS] 拆除失败 @", "[GTNH-RTS] Demolition failed @")
                            + activeDemolition.pos + ": " + reason);
                    activeDemolition = null;
                    DemolitionManager.get().setActiveTargetPos(null);
                }
                setNotice(reason);
            }
            NavigationEngine.get().onClientTick();
            return;
        }

        // 5c. 在 GT5u TileEntity 同步包到达后，检查延迟的 StructureLib 多方块控制器自动搭建检测
        if (pendingStructureCheckPos != null) {
            BlockPos3 checkPos = pendingStructureCheckPos;
            boolean triggered = tryAutoTriggerStructureLibBuild(mc, checkPos);
            if (triggered || --pendingStructureCheckTicks <= 0) {
                pendingStructureCheckPos = null;
                pendingStructureCheckTicks = 0;
            }
            if (activeDirectStructureBuild != null) {
                NavigationEngine.get().onClientTick();
                return;
            }
        }

        // 6. 当处于空闲状态且已开启“自动建造投影”或“自动拆除”时，派发下一个目标！
        if (!MiningManager.get().getMiner().isActive()
                && !CropsNhAutoController.get().isActive()
                && !BeeBreedingAutoController.get().isActive()
                && !BotaniaAutoController.get().isActive()
                && !BloodMagicAutoController.get().isActive()
                && !Tc4CrucibleAutoController.get().isActive()
                && !Tc4InfusionAutoController.get().isActive()
                && projectionTickCounter % 5 == 0) {
            int activeDim = ProjectionManager.dimensionOf(mc.theWorld);
            if (ProjectionManager.get().isAutoBuildEnabled() && !ProjectionManager.get().isEmpty(activeDim)) {
                long addMs = ProjectionManager.get().getLastAddedTimeMs();
                if (addMs > 0L && addMs != lastObservedProjectionAddMs) {
                    lastObservedProjectionAddMs = addMs;
                    projectionBatchWaitTicks = 0;
                }
                long sinceAddMs = addMs > 0L ? (System.currentTimeMillis() - addMs) : 9999L;
                // Bug #17：当用户正在 BuilderScreen 内连续摆放投影时，留出 1.8 秒的攒批缓冲窗口，
                // 让连续铺设的多根管道/多个方块自然聚合成同一批次，避免刚放第 1 格就立刻跑去合成！
                boolean inBuilderScreen = mc.currentScreen instanceof com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
                long waitMs = inBuilderScreen ? 1800L : 500L;
                if (activeProjection != null || sinceAddMs >= waitMs || (!inBuilderScreen && projectionBatchWaitTicks >= 5)) {
                    tryDispatchNextProjection(mc, activeDim);
                } else {
                    projectionBatchWaitTicks++;
                }
            }
            if (activeProjectionStep == null && activeJob == null && activeDirectStructureBuild == null
                    && activeDemolitionStep == null
                    && DemolitionManager.get().isAutoDemolishEnabled()
                    && !DemolitionManager.get().isEmpty(activeDim)) {
                tryDispatchNextDemolition(mc, activeDim);
            }
        }

        // 6b. 推进农业与魔法专项自动化。
        if (CropsNhAutoController.get().isActive()) {
            CropsNhAutoController.get().tick(mc);
        }
        if (BeeBreedingAutoController.get().isActive()) {
            BeeBreedingAutoController.get().tick(mc);
        }
        if (BotaniaAutoController.get().isActive()) {
            BotaniaAutoController.get().tick(mc);
        }
        if (BloodMagicAutoController.get().isActive()) {
            BloodMagicAutoController.get().tick(mc);
        }
        if (Tc4CrucibleAutoController.get().isActive()) {
            Tc4CrucibleAutoController.get().tick(mc);
        }
        Tc4InfusionAutoController infusion = Tc4InfusionAutoController.get();
        if (infusion.isActive() || (infusion.isWaitingForOrder() && activeJob == null
                && !isAutoControlActive() && !hasPausedOrSuspendedJob())) {
            infusion.tick(mc);
        }

        // 6c. [FIX-030]：当投影放置 / 拆除 / 直接动作刚结束归于空闲，且排队队列（runningQueue）已有待启动订单时，立即自动唤醒生产！
        if (QueueDispatchLogic.shouldAutoLaunchIdleRunningQueue(
                runningQueue || !requestedOrders.isEmpty(),
                activeJob != null,
                pendingPlan != null,
                activeChestIndex != null,
                isAutoControlActive(),
                hasPendingReadyProjectionOrDemolition(),
                ProductionQueue.get().size())) {
            advanceQueue(-1);
        }

        // 6d. 夜间自动找床睡眠（仅在开启选项、主世界入夜/雷暴且无其他自动化冲突时触发）
        AutoSleepController.get().tick(mc, isBusyForAutoSleep());

        // 7. 每 tick 推进自动寻路与移动控制
        NavigationEngine.get().onClientTick();
    }

    /**
     * FIX-030：检查当前维度内是否存在开启了自动建造且材料已备齐的待放置虚影投影，或开启了自动拆除且存在待挖掘目标的拆除队列。
     */
    private boolean hasPendingReadyProjectionOrDemolition() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        int activeDim = ProjectionManager.dimensionOf(mc.theWorld);
        ProjectionManager pm = ProjectionManager.get();
        if (pm.isAutoBuildEnabled() && !pm.isEmpty(activeDim)) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            Map<ItemKey, Integer> invStock = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
            GhostProjection ready = pm.pickNextReadyProjection(activeDim, mc.theWorld, feet, invStock);
            if (ready != null) {
                return true;
            }
        }
        DemolitionManager dm = DemolitionManager.get();
        return dm.isAutoDemolishEnabled() && !dm.isEmpty(activeDim)
                && dm.pickNextTarget(mc.theWorld, InputOverrideHandler.getPlayerFeet(mc.thePlayer)) != null;
    }

    private void resumeProjectionAfterSupply(Minecraft mc, GhostProjection target) {
        // 取回来的是板时不能再摆一次机器。重新对账后交给调度器选面，兼容中途手动贴板。
        if (target.setup != null && ProjectionManager.matchesWorldBlock(mc.theWorld, target.pos, target.prototype)) {
            target.setStatus(GhostProjection.Status.PENDING, "等待蓝图配置");
            activeProjection = null;
            ProjectionManager.get().setActiveTargetPos(null);
        } else {
            activeProjectionStep = new BlockPlaceAction(target);
        }
    }

    private void tryDispatchNextProjection(Minecraft mc, int activeDim) {
        ProjectionManager pm = ProjectionManager.get();
        pm.reconcileWithWorld(mc.theWorld);
        if (pm.isEmpty(activeDim)) return;

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> invStock = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        GhostProjection next = pm.pickNextReadyProjection(activeDim, mc.theWorld, feet, invStock);
        if (next == null) return;

        boolean assembly = next.setup != null && ProjectionManager.matchesWorldBlock(mc.theWorld, next.pos, next.prototype);
        if (next.setup == null && ProjectionManager.matchesWorldBlock(mc.theWorld, next.pos, next.prototype)) {
            activeProjection = next;
            pm.setActiveTargetPos(next.pos);
            next.setStatus(GhostProjection.Status.PLACING, "核对机器朝向");
            activeProjectionStep = new BlockPlaceAction(next);
            return;
        }
        ItemKey required = next.nextMaterial();
        if (assembly && (required == null || countMatchingStock(invStock, required) > 0)) {
            activeProjection = next;
            pm.setActiveTargetPos(next.pos);
            next.setStatus(GhostProjection.Status.PLACING, "应用蓝图配置");
            activeProjectionStep = new BlueprintAssemblyAction(next);
            return;
        }
        if (!assembly && !ProjectionManager.hasAdjacentSupport(mc.theWorld, next.pos)) {
            // Bug #17：若目标周围无实体方块依附但紧邻另一处虚影投影，静默推迟直至相邻投影先放置完成！
            if (pm.hasAdjacentPendingProjection(activeDim, next.pos)) {
                return;
            }
            next.recordFailure(RtsI18n.tr("gtnhrts.place.no_support_short", "No adjacent support block"), 10000L);
            return;
        }

        // 上次投影补料若中断于投料后，先核实这些机器，不能再次整批投料。
        JobRecoveryManager.RecoverySnapshot harvest = pendingHarvests.get(next);
        if (harvest != null) {
            activeProjection = next;
            pm.setActiveTargetPos(next.pos);
            activeJobIsForProjection = true;
            beginRecovery(mc, harvest);
            return;
        }

        // 情形 1：方块已在玩家背包中 -> 立即走过去放置！
        if (countMatchingStock(invStock, required) > 0) {
            activeProjection = next;
            pm.setActiveTargetPos(next.pos);
            next.setStatus(GhostProjection.Status.PLACING,
                    RtsI18n.tr("gtnhrts.projection.status.placing", "Placing"));
            activeProjectionStep = new BlockPlaceAction(next);
            return;
        }

        long now = System.currentTimeMillis();
        if (ClientWarmupManager.get().isStationScanPending()) return;
        if (now - lastProjectionScanMs > 2000L) {
            lastProjectionScanMs = now;
            if (!StationRegistry.get().hasRecentStationScan(feet)) {
                ClientWarmupManager.get().requestStationScan(mc);
                return;
            }
        }

        List<WorldStation> stations = StationRegistry.get().getStationsSortedByDistance(feet);
        Map<BlockPos3, Map<ItemKey, Integer>> storageSnap = StationRegistry.get().getStorageContentsSnapshot();
        int totalQueuedSame = Math.max(1, pm.countQueuedFor(activeDim, required));

        Map<ItemKey, Integer> extraNeedAll = collectAllPendingProjectionNeeds(pm, activeDim, required);
        boolean isMultiItemOrMultiStack = totalQueuedSame > 64 || !extraNeedAll.isEmpty();

        // 情形 1b（IV 后 AE2 极速通道）：单组单一物品直接发 1 个 PacketPickBlock 瞬间拉取；
        // 若为 >64 的多组建造或多组件多方块结构，则转入情形 2 的批量 StorageFetchAction（Bug #6 与 #13）！
        if (!isMultiItemOrMultiStack
                && pm.isUseAe2DirectPickBlock()
                && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                && UnifiedStorageBridge.isAe2PickBlockSupported()
                && StorageAccessConfig.get().isStorageReadable(StationRegistry.AE2_WIRELESS_POS, feet)) {
            Long lastMiss = recentAe2PickBlockMissMs.get(required.canonicalKey());
            boolean missCooldownActive = (lastMiss != null && (now - lastMiss) < 10000L);
            Map<ItemKey, Integer> ae2Snap = storageSnap.get(WorldStation.AE2_WIRELESS_POS);
            boolean ae2HasCached = ae2Snap != null && countMatchingStock(ae2Snap, required) > 0;
            boolean ae2Uncached = (ae2Snap == null);
            if (!missCooldownActive && (ae2HasCached || ae2Uncached)) {
                activeProjection = next;
                pm.setActiveTargetPos(next.pos);
                next.setStatus(GhostProjection.Status.FETCHING,
                        RtsI18n.zhEn("AE2 无线直拉: ", "AE2 Wireless Direct Pull: ") + required.displayName);
                activeProjectionStep = new Ae2PickBlockFetchAction(
                        required, assembly ? next.nextCover().stack : next.prototype);
                GtnhRtsMod.LOG.info("[Projection] AE2 Wireless direct pick-block pull for {} @{}",
                        required.displayName, next.pos);
                return;
            }
        }

        // 情形 2（Bug #6 与 #13）：按多物品批次重合度与总储量挑选最佳存储容器，
        // 塞满所有可用背包槽位（解除 64 个上限！），并在跑回工地前顺路串联邻近箱子！
        Map<ItemKey, Integer> primaryReqMap = Collections.singletonMap(required, totalQueuedSame);
        BlockPos3 bestStoragePos = StationRegistry.get().findBestStorageForBatch(
                primaryReqMap, extraNeedAll.keySet(), feet);
        WorldStation bestChest = bestStoragePos != null ? StationRegistry.get().getStationAt(bestStoragePos) : null;
        if (bestChest == null) {
            bestChest = findNearestChestWith(stations, storageSnap, required, feet);
        }
        if (bestChest != null) {
            Map<ItemKey, Integer> chestMap = storageSnap.get(bestChest.pos);
            int freeSlots = ProductionInventory.freeSlots(mc);
            int primaryAlreadyInInv = countMatchingStock(invStock, required);
            Map<ItemKey, Integer> batchFetch = ProjectionFetchPlanner.planBatchForContainer(
                    required, totalQueuedSame, primaryAlreadyInInv,
                    extraNeedAll, invStock, chestMap, freeSlots);
            if (batchFetch.isEmpty()) {
                int inChest = countMatchingStock(chestMap, required);
                batchFetch.put(required, Math.max(1, Math.min(inChest, totalQueuedSame)));
            }
            int fetchCount = batchFetch.getOrDefault(required, 1);

            projectionChainFetchCount = 1;
            projectionVisitedChestsThisTrip.clear();
            projectionVisitedChestsThisTrip.add(bestChest.pos);
            BlockPos3 nextHint = peekNextNearbyProjectionChestHint(
                    bestChest.pos, batchFetch, invStock, storageSnap,
                    collectAllPendingProjectionNeeds(pm, activeDim, null),
                    projectionChainFetchCount, projectionVisitedChestsThisTrip);
            if (nextHint == null) {
                nextHint = next.pos;
            }
            activeProjection = next;
            pm.setActiveTargetPos(next.pos);
            next.setStatus(GhostProjection.Status.FETCHING,
                    RtsI18n.tr("gtnhrts.projection.status.fetching", "Fetching from storage"));
            activeProjectionStep = new StorageFetchAction(bestChest.pos, batchFetch, nextHint);
            sendChat(EnumChatFormatting.AQUA + RtsI18n.trf("chat.gtnhrts.projection.fetching",
                    "[GTNH-RTS] Fetching %dx %s (+%d extra types) from storage for projection @(%d,%d,%d)",
                    fetchCount, required.displayName, Math.max(0, batchFetch.size() - 1),
                    next.pos.x, next.pos.y, next.pos.z));
            return;
        }

        // 情形 3：背包与箱子均无现成方块 -> 启动完整的合法生存 GTNH 多级自动合成！
        int freeSlotsCraft = ProductionInventory.freeSlots(mc);
        boolean isMultiblockProj = next.groupLabel != null
                && (next.groupLabel.startsWith("多方块:") || next.groupLabel.startsWith("Multiblock:"));
        int batchCap = isMultiblockProj
                ? Math.min(256, Math.max(64, freeSlotsCraft * 32))
                : Math.min(128, Math.max(32, freeSlotsCraft * 16));
        activeProjection = next;
        pm.setActiveTargetPos(next.pos);
        activeJobIsForProjection = true;
        resetOrderRetries();
        next.setStatus(GhostProjection.Status.CRAFTING, RtsI18n.zhEn("正在核对投影缺口", "Checking projection demand"));
        StorageAccessConfig.get().beginProductionRange(InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        pendingPlan = new PendingQueuePlan(mc, null, next, null, batchCap);
        setNotice(next.getStatusDetail());
    }

    private void applyProjectionPlan(Minecraft mc, PendingQueuePlan request, ProductionPlan plan) {
        GhostProjection next = request.projection;
        if (!plan.success) {
            String notice = plan.availabilitySummary();
            planningFailed(request, RtsI18n.trf("chat.gtnhrts.projection.craft_failed",
                    "[GTNH-RTS] Cannot craft %s for projection: %s", request.target.displayName, notice), null, plan);
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("当前无法生产", "Cannot craft"), notice, "warn");
            Builder3DHud.postGlobalToast(notice);
            return;
        }
        var branches = JobRecoveryManager.planBranches(plan, request.pins);
        Map<String, String> committed = branches.committed();
        if (request.recovery != null) {
            committed = JobRecoveryManager.mergeCommittedRecipes(
                    request.recovery.committedRecipes, committed, request.pins, Collections.emptySet());
        }
        activeOrder = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, plan.target, plan.targetCount, false,
                request.recovery == null ? request.pins : request.recovery.recipePins, committed);
        replanningReport = null;
        stoppedReport.clear();
        if (request.recovery != null) activeOrder = activeOrder.withReturns(request.recovery.returns);
        activeJob = new ProductionJob(plan, request.recovery == null ? Collections.emptyMap() : request.recovery.confirmedRecipes,
                activeOrder.returns, branches.mixed());
        activeJob.setPlanSource(planSource(request));
        activeJob.recordProduction(mc, activeOrder.entryId, activeOrder.originalCount, request.plannedStations,
                request.recovery != null, request.projection != null);
        next.setStatus(GhostProjection.Status.CRAFTING, RtsI18n.tr("gtnhrts.projection.status.crafting", "Auto-crafting"));
        setNotice(plan.summary);
        sendChat(EnumChatFormatting.GREEN + RtsI18n.trf("chat.gtnhrts.projection.crafting",
                "[GTNH-RTS] Auto-crafting %dx %s (%d stage(s)) for projection @(%d,%d,%d)",
                plan.targetCount, request.target.displayName, plan.stages.size(), next.pos.x, next.pos.y, next.pos.z));
    }

    private static Map<ItemKey, Integer> collectAllPendingProjectionNeeds(ProjectionManager pm, int dimensionId, ItemKey excludePrimary) {
        Map<ItemKey, Integer> needs = new LinkedHashMap<>();
        for (GhostProjection gp : pm.getAllProjections(dimensionId)) {
            if (gp == null || gp.itemKey == null) continue;
            if (gp.getStatus() == GhostProjection.Status.DONE || gp.getStatus() == GhostProjection.Status.FAILED) continue;
            gp.addMaterials(needs);
        }
        if (excludePrimary != null) needs.remove(excludePrimary);
        return needs;
    }

    private static BlockPos3 peekNextNearbyProjectionChestHint(BlockPos3 referencePos,
                                                               Map<ItemKey, Integer> plannedCurrentFetch,
                                                               Map<ItemKey, Integer> invStock,
                                                               Map<BlockPos3, Map<ItemKey, Integer>> storageSnap,
                                                               Map<ItemKey, Integer> allNeeds,
                                                               int currentStops,
                                                               java.util.Set<BlockPos3> visitedChests) {
        if (referencePos == null || storageSnap == null || allNeeds == null || allNeeds.isEmpty()) return null;
        if (currentStops >= ProjectionFetchPlanner.MAX_CHAINED_STOPS) return null;
        Map<ItemKey, Integer> remDeficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : allNeeds.entrySet()) {
            int have = countMatchingStock(invStock, e.getKey()) + countMatchingStock(plannedCurrentFetch, e.getKey());
            int rem = e.getValue() - have;
            if (rem > 0) {
                remDeficits.put(e.getKey(), rem);
            }
        }
        if (remDeficits.isEmpty()) return null;
        BlockPos3 bestPos = null;
        int bestMatches = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : storageSnap.entrySet()) {
            BlockPos3 pos = se.getKey();
            if (pos == null || visitedChests.contains(pos)) continue;
            if (StationRegistry.AE2_WIRELESS_POS.equals(pos)
                    || BackpackStorageBridge.isVirtualBackpackPos(pos)) {
                continue;
            }
            if (!StorageAccessConfig.get().isStorageReadable(pos, referencePos)) continue;
            double dSq = pos.distSq(referencePos);
            if (!ProjectionFetchPlanner.canChainNearbyStorageStop(currentStops, dSq, false)) continue;
            int matches = 0;
            for (ItemKey dk : remDeficits.keySet()) {
                if (countMatchingStock(se.getValue(), dk) > 0) matches++;
            }
            if (matches > 0 && (matches > bestMatches || (matches == bestMatches && dSq < bestDistSq))) {
                bestMatches = matches;
                bestDistSq = dSq;
                bestPos = pos;
            }
        }
        return bestPos;
    }

    /**
     * Bug #6：完成多方块/投影材料的 StorageFetchAction 后，检查邻近箱子/抽屉
     * （距玩家 14 格以内，或随身背负的虚拟背包！）是否存有其他待建投影方块，
     * 在跑回施工现场前最多串联提取 8 站！
     */
    private StorageFetchAction tryChainNearbyProjectionFetch(Minecraft mc, GhostProjection primaryProj) {
        if (mc == null || mc.thePlayer == null || primaryProj == null) return null;
        if (projectionChainFetchCount >= ProjectionFetchPlanner.MAX_CHAINED_STOPS) return null;
        int freeSlots = ProductionInventory.freeSlots(mc);
        if (freeSlots < 3) return null;

        ProjectionManager pm = ProjectionManager.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> invStock = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> storageSnap = StationRegistry.get().getStorageContentsSnapshot();
        Map<ItemKey, Integer> allNeeds = collectAllPendingProjectionNeeds(pm, primaryProj.dimensionId, null);

        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : allNeeds.entrySet()) {
            int have = countMatchingStock(invStock, e.getKey());
            int deficit = e.getValue() - have;
            if (deficit > 0) {
                deficits.put(e.getKey(), deficit);
            }
        }
        if (deficits.isEmpty()) return null;

        // 查找附近尚未访问的存储容器（<= 14 格内，或随身背包 / AE2 无线终端）
        BlockPos3 bestPos = null;
        int bestMatches = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : storageSnap.entrySet()) {
            BlockPos3 pos = se.getKey();
            if (pos == null || projectionVisitedChestsThisTrip.contains(pos)) continue;
            if (!StorageAccessConfig.get().isStorageReadable(pos, feet)) continue;
            boolean isVirtual = StationRegistry.AE2_WIRELESS_POS.equals(pos)
                    || BackpackStorageBridge.isVirtualBackpackPos(pos);
            double dSq = isVirtual ? 0.0 : pos.distSq(feet);
            if (!ProjectionFetchPlanner.canChainNearbyStorageStop(projectionChainFetchCount, dSq, isVirtual)) continue;
            int matches = 0;
            for (ItemKey dk : deficits.keySet()) {
                if (countMatchingStock(se.getValue(), dk) > 0) matches++;
            }
            if (matches > 0 && (matches > bestMatches || (matches == bestMatches && dSq < bestDistSq))) {
                bestMatches = matches;
                bestDistSq = dSq;
                bestPos = pos;
            }
        }
        if (bestPos == null) return null;

        Map<ItemKey, Integer> chestMap = storageSnap.get(bestPos);
        ItemKey anchorKey = deficits.keySet().iterator().next();
        for (ItemKey dk : deficits.keySet()) {
            if (countMatchingStock(chestMap, dk) > 0) { anchorKey = dk; break; }
        }
        Map<ItemKey, Integer> extra = new LinkedHashMap<>(allNeeds);
        extra.remove(anchorKey);
        Map<ItemKey, Integer> batch = ProjectionFetchPlanner.planBatchForContainer(
                anchorKey, allNeeds.getOrDefault(anchorKey, 1), countMatchingStock(invStock, anchorKey),
                extra, invStock, chestMap, freeSlots);
        if (batch.isEmpty()) return null;

        projectionChainFetchCount++;
        projectionVisitedChestsThisTrip.add(bestPos);
        BlockPos3 nextHint = peekNextNearbyProjectionChestHint(
                bestPos, batch, invStock, storageSnap, allNeeds,
                projectionChainFetchCount, projectionVisitedChestsThisTrip);
        if (nextHint == null) {
            nextHint = primaryProj.pos;
        }
        GtnhRtsMod.LOG.info("[Projection] Chaining nearby storage stop #{}/{} @{} (freeSlots={}, items={})",
                projectionChainFetchCount, ProjectionFetchPlanner.MAX_CHAINED_STOPS, bestPos, freeSlots, batch.size());
        return new StorageFetchAction(bestPos, batch, nextHint);
    }

    public void pauseDemolition() {
        Minecraft mc = Minecraft.getMinecraft();
        if (activeDemolitionStep != null) activeDemolitionStep.cancel(mc);
        if (activeDemolition != null && activeDemolition.getStatus() != DemolitionManager.Status.DONE)
            activeDemolition.setStatus(DemolitionManager.Status.PENDING, "");
        activeDemolitionStep = null;
        activeDemolition = null;
        DemolitionManager.get().setActiveTargetPos(null);
        if (activeDirectMine != null) {
            activeDirectMine.cancel(mc);
            activeDirectMine = null;
        }
    }

    private void tryDispatchNextDemolition(Minecraft mc, int activeDim) {
        DemolitionManager dm = DemolitionManager.get();
        dm.reconcileWithWorld(mc.theWorld);
        if (dm.isEmpty(activeDim)) return;

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        double radius = (mc.playerController == null ? 4.5 : mc.playerController.getBlockReachDistance()) + 2.5;
        DemolitionManager.DemolitionTarget next = dm.pickNextTarget(mc.theWorld, feet,
                p -> p.distSq(feet) <= radius * radius && InputOverrideHandler.findReachableBlockHit(mc, p) != null);
        if (next == null) return;

        boolean avoidAoE = RtsConfig.avoidAoEToolsForDemolition;
        GtnhToolMatcher.MatchResult match = GtnhToolMatcher.selectBestToolFromInventory(
                mc.thePlayer, mc.theWorld, next.pos, avoidAoE);
        if (match.slot == GtnhToolMatcher.SLOT_UNBREAKABLE) {
            dm.removeTarget(activeDim, next.pos);
            return;
        }
        if (match.matchedExactToolAndLevel) {
            activeDemolition = next;
            dm.setActiveTargetPos(next.pos);
            next.setStatus(DemolitionManager.Status.DEMOLISHING, match.diagnostic);
            activeDemolitionStep = new MineBlockAction(next, true, avoidAoE);
            GtnhRtsMod.LOG.info("[Demolition] Dispatching surgical mine @{} ({})", next.pos, match.diagnostic);
            return;
        }

        // 缺少精确匹配的 1x1 单格工具（或身上只有 3x3 AoE 工具）-> 自动从 AE2 或可读箱子拉取安全的 1x1 工具！
        long now = System.currentTimeMillis();
        if (now - lastProjectionScanMs > 2000L || StationRegistry.get().getStations().isEmpty()) {
            StationRegistry.get().scanAroundPlayer();
            lastProjectionScanMs = now;
        }
        Map<BlockPos3, Map<ItemKey, Integer>> storageSnap = StationRegistry.get().getStorageContentsSnapshot();

        // 1. 优先尝试通过 AE2 无线终端发送 PacketPickBlock 直接拉取（零 GUI 弹窗！）
        if (ProjectionManager.get().isUseAe2DirectPickBlock()
                && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                && UnifiedStorageBridge.isAe2PickBlockSupported()
                && StorageAccessConfig.get().isStorageReadable(StationRegistry.AE2_WIRELESS_POS, feet)) {
            Map<ItemKey, Integer> ae2Snap = storageSnap.get(StationRegistry.AE2_WIRELESS_POS);
            ItemKey ae2Tool = GtnhToolMatcher.findMatchingSafeToolInStock(match.requirement, ae2Snap);
            if (ae2Tool != null) {
                Long lastMiss = recentToolFetchMissMs.get(ae2Tool.canonicalKey());
                if (lastMiss == null || (now - lastMiss) >= 10000L) {
                    activeDemolition = next;
                    dm.setActiveTargetPos(next.pos);
                    next.setStatus(DemolitionManager.Status.FETCHING_TOOL,
                            RtsI18n.zhEn("AE2 直拉匹配工具: ", "AE2 Direct Pull matching tool: ") + ae2Tool.displayName);
                    activeDemolitionStep = new Ae2PickBlockFetchAction(
                            ae2Tool, ItemKeyAdapter.toStack(ae2Tool));
                    GtnhRtsMod.LOG.info("[Demolition] Pulling matching 1x1 tool {} from AE2 for @{}", ae2Tool.displayName, next.pos);
                    return;
                }
            }
        }

        // 2. 尝试从 StationRegistry 中的任意可读箱子 / 抽屉 / 终端提取
        Map<ItemKey, Integer> mergedStorage = new LinkedHashMap<>();
        for (Map<ItemKey, Integer> m : storageSnap.values()) {
            if (m == null) continue;
            for (Map.Entry<ItemKey, Integer> e : m.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0) {
                    mergedStorage.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        ItemKey chestTool = GtnhToolMatcher.findMatchingSafeToolInStock(match.requirement, mergedStorage);
        if (chestTool != null) {
            List<WorldStation> stations = StationRegistry.get().getStationsSortedByDistance(feet);
            WorldStation chest = findNearestChestWith(stations, storageSnap, chestTool, feet);
            if (chest != null) {
                activeDemolition = next;
                dm.setActiveTargetPos(next.pos);
                next.setStatus(DemolitionManager.Status.FETCHING_TOOL,
                        RtsI18n.zhEn("从箱子取匹配工具: ", "Fetching matching tool from chest: ") + chestTool.displayName);
                activeDemolitionStep = new StorageFetchAction(
                        chest.pos, Collections.singletonMap(chestTool, 1), next.pos);
                GtnhRtsMod.LOG.info("[Demolition] Fetching matching 1x1 tool {} from @{} for @{}",
                        chestTool.displayName, chest.pos, next.pos);
                return;
            }
        }

        // 3. 对于非特殊且挖掘等级 <= 0 的软方块，只要不是为了规避 AoE 工具而拦截，安全回退至徒手挖掘
        if (!match.onlyAoEAvailable && match.requirement != null
                && !match.requirement.specialGtOrModTool && match.requirement.requiredHarvestLevel <= 0) {
            activeDemolition = next;
            dm.setActiveTargetPos(next.pos);
            next.setStatus(DemolitionManager.Status.DEMOLISHING,
                    RtsI18n.zhEn("徒手安全拆除", "Safe bare-hand demolition"));
            activeDemolitionStep = new MineBlockAction(next, true, avoidAoE);
            return;
        }

        next.recordFailure(match.diagnostic, 12000L);
        setNotice(match.diagnostic);
        sendChat(EnumChatFormatting.RED + RtsI18n.zhEn("[GTNH-RTS] 拆除暂停 @", "[GTNH-RTS] Demolition paused @")
                + next.pos + ": " + match.diagnostic);
    }

    private static int countMatchingStock(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(target)) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    private static WorldStation findNearestChestWith(List<WorldStation> sortedStations,
                                                     Map<BlockPos3, Map<ItemKey, Integer>> storageSnap,
                                                     ItemKey target,
                                                     BlockPos3 feet) {
        if (sortedStations == null || storageSnap == null || target == null) return null;
        WorldStation best = null;
        double bestScore = Double.MAX_VALUE;
        for (WorldStation ws : sortedStations) {
            if (ws.type != StationType.STORAGE) continue;
            if (countMatchingStock(storageSnap.get(ws.pos), target) > 0) {
                double score = ChestIndexAction.Routing.travelScore(feet, ws.pos);
                if (score < bestScore) {
                    bestScore = score;
                    best = ws;
                }
            }
        }
        return best;
    }

    public boolean startStorageIndex(boolean forceRefreshWireless) {
        return checkStorage(forceRefreshWireless) == StockCheck.STARTED;
    }

    public enum StockCheck { STARTED, SYNCED, UNAVAILABLE }

    public StockCheck checkStorage(boolean forceRefreshWireless) {
        return checkStorage(forceRefreshWireless, null);
    }

    public StockCheck checkStorage(BlockPos3 pos) {
        return pos == null ? StockCheck.UNAVAILABLE : checkStorage(false, pos);
    }

    private StockCheck checkStorage(boolean forceRefreshWireless, BlockPos3 selected) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return StockCheck.UNAVAILABLE;
        if (terminalBusy()) {
            setNotice(RtsI18n.zhEn("请等当前任务结束再检查库存", "Finish the current task before checking stock"));
            return StockCheck.UNAVAILABLE;
        }
        String blocked = ServerUtilitiesClaims.blockedReason();
        if (!blocked.isEmpty()) {
            setNotice(blocked);
            return StockCheck.UNAVAILABLE;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (selected != null) return inspectStorageAt(mc, selected, feet);
        StationRegistry.get().scanAroundPlayer();
        var inspection = StationRegistry.get().planStorageInspection(mc.theWorld, feet);
        List<WorldStation> targets = inspection.targets();
        if (forceRefreshWireless && StorageAccessConfig.get().isStorageReadable(StationRegistry.AE2_WIRELESS_POS, feet)
                && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                && targets.stream().noneMatch(ws -> StationRegistry.AE2_WIRELESS_POS.equals(ws.pos))) {
            targets.add(0, WorldStation.storage(StationRegistry.AE2_WIRELESS_POS,
                    RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal")));
        }
        if (targets.isEmpty()) {
            if (inspection.hasSyncedStorage()) {
                lastStockCheck = new StockCheckReport(mc);
                inspection.current().forEach(lastStockCheck::currentStock);
                setNotice(lastStockCheck.summary());
                return StockCheck.SYNCED;
            }
            setNotice(RtsI18n.zhEn("附近没有需要开箱检查的容器", "No nearby containers need opening"));
            return StockCheck.UNAVAILABLE;
        }
        activeChestIndex = ChestIndexAction.inspect(mc, targets);
        inspection.current().forEach(activeChestIndex.stockReport()::currentStock);
        setNotice(activeChestIndex.getStatusText());
        return StockCheck.STARTED;
    }

    private StockCheck inspectStorageAt(Minecraft mc, BlockPos3 pos, BlockPos3 feet) {
        var registry = StationRegistry.get();
        var target = registry.discoveredAt(pos);
        var access = StorageAccessConfig.get();
        var partner = access.chestPartner(pos);
        if (target == null || target.type != StationType.STORAGE || target.naturalWater
                || !access.inStorageRange(pos, feet) || !access.isStorageReadable(pos, feet)
                || partner != null && !access.isStorageReadable(partner, feet)
                || registry.skipChestInspection(mc.theWorld, pos)
                || StationRegistry.AE2_WIRELESS_POS.equals(pos) && !UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
            setNotice(RtsI18n.zhEn("无法检查所选仓储，请核对范围和权限 ", "Check storage range and access at ") + pos);
            return StockCheck.UNAVAILABLE;
        }
        if (!WorldStation.isZeroWalkVirtualStorage(pos)
                && !UnifiedStorageBridge.isGtDigitalChest(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))
                && StorageDrawerBridge.isClientSyncedStorage(
                mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) {
            registry.refreshClientSyncedStorageAt(mc.theWorld, pos);
            lastStockCheck = new StockCheckReport(mc);
            lastStockCheck.currentStock(target);
            setNotice(lastStockCheck.summary() + " · " + target.displayName);
            return StockCheck.SYNCED;
        }
        activeChestIndex = ChestIndexAction.inspect(mc, List.of(target));
        setNotice(RtsI18n.zhEn("正在检查 ", "Checking ") + target.displayName);
        return StockCheck.STARTED;
    }

    public void notifyStorageRightClicked(BlockPos3 pos) {
        if (pos == null) {
            lastLookedStoragePos = null;
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        boolean isStorage = mc != null && mc.theWorld != null
                && StationRegistry.get().ensureStorageRegisteredAt(mc.theWorld, pos);
        lastLookedStoragePos = isStorage ? pos : null;
    }

    private void trackManualStorageOpen(Minecraft mc) {
        if (manualWindow != null && manualWindow != mc.thePlayer.openContainer) {
            manualWindow = null;
            manualMe.reset();
        }
        if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
            if (wasManualStorageOpen) {
                wasManualStorageOpen = false;
                StationRegistry.get().flushStorageCacheIfNeeded(true);
            }
            MovingObjectPosition mop = mc.objectMouseOver;
            if (mop != null && mop.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
                BlockPos3 pos = new BlockPos3(mop.blockX, mop.blockY, mop.blockZ);
                boolean isStorage = StationRegistry.get().ensureStorageRegisteredAt(mc.theWorld, pos);
                lastLookedStoragePos = isStorage ? pos : null;
            } else {
                lastLookedStoragePos = null;
            }
        } else if ((activeJob == null || activeJob.isUserPaused() && HeadlessContainerHelper.isPlayerOwnedWindow(mc))
                && activeChestIndex == null && activeCleanupOrRecovery == null
                && activeProjectionStep == null && activeDemolitionStep == null
                && activeDirectFetch == null && activeDirectDeposit == null && activeDirectPut == null && backpackTask == null
                && mc.thePlayer.openContainer.windowId != 0) {
            net.minecraft.inventory.Container open = mc.thePlayer.openContainer;
            if (StationRegistry.get().recordOpenItemHolder(open)) return;
            // 分级储罐等到打开界面后才可能同步液量。只缓存罐内实际流体，不把展示格当成库存。
            net.minecraft.tileentity.TileEntity tank = GtStorageTank.openedTank(open);
            if (tank != null) {
                if (!wasManualStorageOpen || mc.thePlayer.ticksExisted % 5 == 0) {
                    BlockPos3 pos = new BlockPos3(tank.xCoord, tank.yCoord, tank.zCoord);
                    StationRegistry.get().recordOpenStorageContainer(pos, open);
                    wasManualStorageOpen = true;
                }
                return;
            }
            // 纯客户端被动缓存：记录玩家手动打开的 AE2 无线终端或有线终端内容
            if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                BlockPos3 targetPos = UnifiedStorageBridge.openedTerminal(mc, open, lastLookedStoragePos);
                if (targetPos != null) {
                    manualWindow = open;
                    manualMe.observeManual(mc, open, targetPos);
                    wasManualStorageOpen = true;
                }
            } else {
                // Bug #14：同步被动缓存玩家手动打开的随身/穿戴背包（Eydamos Backpack、末影袋、金袋等）！
                BlockPos3 backpackPos = BackpackStorageBridge.identifyOpenBackpackContainer(mc, open);
                if (backpackPos != null) {
                    if (manualWindow != open) {
                        manualWindow = open;
                        StationRegistry.get().refreshVirtualCarriedBackpacks(mc.thePlayer);
                    }
                    StationRegistry.get().recordOpenStorageContainer(backpackPos, open);
                    wasManualStorageOpen = true;
                } else if (lastLookedStoragePos != null) {
                    String cls = open.getClass().getName();
                    boolean looksLikeStorage = !cls.contains("Workbench") && !cls.contains("Furnace")
                            && !cls.contains("ModularContainer") && !cls.contains("CraftingStation");
                    if (looksLikeStorage) {
                        StationRegistry.get().recordOpenStorageContainer(lastLookedStoragePos, open);
                        wasManualStorageOpen = true;
                    }
                }
            }
        }
    }

    private boolean tryAutoTriggerStructureLibBuild(Minecraft mc, BlockPos3 placedPos) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || placedPos == null) return false;
        if (!ProjectionManager.get().isUseStructureLibAutoBuild()) return false;
        if (!StructureLibBridge.isAvailable()) return false;
        if (!UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) return false;
        net.minecraft.tileentity.TileEntity te = mc.theWorld.getTileEntity(placedPos.x, placedPos.y, placedPos.z);
        if (!StructureLibBridge.isSurvivalConstructableController(te)) return false;

        boolean hasProjectorInInv = StructureLibBridge.findHologramProjectorSlot(mc.thePlayer) >= 0;
        boolean hasProjectorInAe2 = StationRegistry.get().getStoredCountIn(
                StationRegistry.AE2_WIRELESS_POS,
                StructureLibBridge.getHologramProjectorKey()) > 0;
        boolean canTryAe2Pick = !StationRegistry.get().hasCachedStorage(StationRegistry.AE2_WIRELESS_POS)
                && UnifiedStorageBridge.isAe2PickBlockSupported();
        if (!hasProjectorInInv && !hasProjectorInAe2 && !canTryAe2Pick) {
            GtnhRtsMod.LOG.info("[Projection] Multiblock controller @{} detected, but no StructureLib Hologram Projector in inventory or AE2", placedPos);
            return true; // 控制器已完成同步；停止轮询
        }

        activeDirectStructureBuild = new StructureLibAutoBuildAction(placedPos, 40);
        String msg = RtsI18n.zhEn(
                "[GTNH-RTS] 检测到多方块控制器 @" + placedPos + "，自动调用 GTNH 全息投影仪从 AE2 无线直建！",
                "[GTNH-RTS] Multiblock controller detected @" + placedPos + " — auto-building from AE2 via GTNH Hologram Projector!");
        setNotice(msg);
        sendChat(EnumChatFormatting.AQUA + msg);
        GtnhRtsMod.LOG.info("[Projection] Auto-triggered StructureLib AE2 multiblock build @{} (projInInv={}, projInAe2={})",
                placedPos, hasProjectorInInv, hasProjectorInAe2);
        return true;
    }

    /**
     * 将状态通知干净地路由至 3D HUD 吐司提示（Toast）与灵动岛，避免刷屏原版聊天栏。
     */
    public static void sendChat(String msg) {
        if (msg == null || msg.isEmpty()) return;
        String tone = StopAndRecoveryPolicy.classifyChatTone(msg);
        String clean = stripFormattingAndPrefix(msg);
        if (clean.isEmpty()) return;
        GtnhRtsMod.LOG.info("[GTNH-RTS] {}", clean);
        try {
            Builder3DHud.GlobalToastBus.postWithMeta(clean, tone, true);
        } catch (Throwable ignored) {}
        try {
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice("GTNH-RTS", clean, tone);
        } catch (Throwable ignored) {}
    }

    private static String stripFormattingAndPrefix(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00a7' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            sb.append(c);
        }
        String s = sb.toString().trim();
        if (s.startsWith("[GTNH-RTS]")) {
            s = s.substring("[GTNH-RTS]".length()).trim();
        }
        return s;
    }
}
