package com.gtnhrts.features.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * CropsNH 育种入口和单个杂交位的执行器。入口把计划交给 {@link CropRotation}，
 * 每个执行器只在分配的种植位补种，巡田时也会清草和收取批量目标。只有背包确实收到目标种子才算完成。
 */
public final class CropsNhAutoController {
    private static final CropsNhAutoController INSTANCE = new CropsNhAutoController();

    /** 路线预览和本轮种植条件。 */
    public static final class MutationPlanSummary {
        public final String targetCrop;
        public final boolean reachable;
        public final boolean alreadyOwned;
        public final List<CropsNhPlanner.CropMutationEdge> chain;
        public final Set<String> ownedCrops;
        public final List<ItemKey> requiredSubSoils;
        public final CropsNhRegistryBridge.CrossSlotSnipePlan step0SnipePlan;
        public final String summaryText;
        public final List<String> details;
        public final List<String> warnings;

        public MutationPlanSummary(String targetCrop,
                                   boolean reachable,
                                   boolean alreadyOwned,
                                   List<CropsNhPlanner.CropMutationEdge> chain,
                                   Set<String> ownedCrops,
                                   List<ItemKey> requiredSubSoils,
                                   String summaryText) {
            this(targetCrop, reachable, alreadyOwned, chain, ownedCrops, requiredSubSoils, null, summaryText);
        }

        public MutationPlanSummary(String targetCrop,
                                   boolean reachable,
                                   boolean alreadyOwned,
                                   List<CropsNhPlanner.CropMutationEdge> chain,
                                   Set<String> ownedCrops,
                                   List<ItemKey> requiredSubSoils,
                                   CropsNhRegistryBridge.CrossSlotSnipePlan step0SnipePlan,
                                   String summaryText) {
            this(targetCrop, reachable, alreadyOwned, chain, ownedCrops, requiredSubSoils,
                    step0SnipePlan, summaryText, List.of(), List.of());
        }

        MutationPlanSummary(String targetCrop, boolean reachable, boolean alreadyOwned,
                            List<CropsNhPlanner.CropMutationEdge> chain, Set<String> ownedCrops,
                            List<ItemKey> requiredSubSoils, CropsNhRegistryBridge.CrossSlotSnipePlan step0SnipePlan,
                            String summaryText, List<String> details, List<String> warnings) {
            this.details = List.copyOf(details);
            this.warnings = List.copyOf(warnings);
            this.targetCrop = targetCrop;
            this.reachable = reachable;
            this.alreadyOwned = alreadyOwned;
            this.chain = Collections.unmodifiableList(new ArrayList<>(chain));
            this.ownedCrops = Collections.unmodifiableSet(new LinkedHashSet<>(ownedCrops));
            this.requiredSubSoils = Collections.unmodifiableList(new ArrayList<>(requiredSubSoils));
            this.step0SnipePlan = step0SnipePlan;
            this.summaryText = summaryText;
        }
    }

    private CropsNhPlanner.Mode mode = CropsNhPlanner.Mode.IDLE;
    private BlockPos3 farmAnchor;
    private CropsFarmZone activeZone;
    private CropsFarmBuilderAction activeBuilder;
    private final CrossStickPlacement crossSticks = new CrossStickPlacement();
    private final CropPlanting planting = new CropPlanting();
    private final CropLens lens;
    private BlockPos3 confirmedCross;
    private final CropCare care = new CropCare();
    private int optionalFetchTicks;
    private final Map<BlockPos3, Long> recentTileActionMs = new java.util.HashMap<>();
    private BlockPos3 approachingPlant;
    private StorageFetchAction activeRestockFetch;
    private StorageDepositAction activeDeposit;

    private String targetCropId = "";
    private String targetName = "";
    private CropBreeding.StatGoal statGoal = new CropBreeding.StatGoal(21,31,1);

    private List<CropsNhPlanner.CropMutationEdge> activeMutationChain = Collections.emptyList();
    private String currentStageLabel = "";
    private int tickCounter;
    private int actionCooldown;
    private final CropPickup pickup = new CropPickup();
    private long lastRestockAttemptMs;
    private String statusText = "__IDLE__";

    CropsNhAutoController() { this(new CropLens()); }
    CropsNhAutoController(CropLens lens) { this.lens = lens; }

    // 单例只负责轮巡。每个种植位有独立的操作冷却、补料、拾取和建田状态。
    private CropRotation rotation;
    CropsNhPlanner.CropMutationEdge assigned;
    boolean completed, yieldField;
    final Map<String,Integer> reserved = new LinkedHashMap<>();
    private CropsFarmBuilderAction suspendedBuilder;
    private World startedWorld;
    private int requestedSeeds = 1;
    private boolean improve;
    private CropsFarmBuilderPlanner.FarmLayout workArea;
    private CropSchedule.Work work;
    private CropsNhRegistryBridge.CrossSlotSnipePlan setup;

    final Set<String> propagate = new LinkedHashSet<>();

    boolean waitingForSupply() { return activeBuilder != null && activeBuilder.waitingForSupply(); }

    void advanceSupplyWait() {
        if (activeBuilder != null) activeBuilder.advanceSupplyWait();
    }

    public List<String> fieldProgress() {
        return rotation == null ? List.of() : rotation.progress();
    }

    boolean canYield() {
        return !care.active() && !planting.pending() && !crossSticks.pending() && (activeBuilder == null || activeBuilder.waitingForSupply())
                && activeRestockFetch == null && activeDeposit == null
                && !pickup.active() && actionCooldown == 0;
    }

    public boolean startParallel(List<CropsFarmZone> fields, String target, boolean improve, int gr, int ga, int re) {
        CropPageState.Mode action = improve ? CropPageState.Mode.IMPROVE : CropPageState.Mode.SEED;
        return startRotation(fields,target,action,1,gr,ga,re,List.of());
    }

    public boolean startOrder(List<CropsFarmZone> fields, CropPageState selected) {
        return selected != null && startRotation(fields,selected.target,selected.selectedMode(),selected.amount,
                selected.growth,selected.gain,selected.resistance,List.of());
    }

    private boolean attach(CropRotation next, boolean started) {
        if (started) rotation = next;
        else {
            next.cancel();
            statusText = next.error;
        }
        return started;
    }

    public boolean hasCheckpoint() { return CropRotation.hasSave(); }
    public boolean resumeBreeding() {
        if (isActive()) return false;
        CropRotation next = new CropRotation();
        return attach(next,next.resume());
    }

    private boolean startRotation(List<CropsFarmZone> fields, String goal, CropPageState.Mode action, int amount,
                                  int gr, int ga, int re, List<String> parents) {
        if (isActive()) return false;
        CropRotation next = new CropRotation();
        return attach(next,next.begin(fields,goal,action,amount,gr,ga,re,parents));
    }

    public void pauseBreeding() {
        if (rotation != null) {
            rotation.cancel();
            rotation = null;
            NavigationEngine.get().cancel();
            statusText = "已暂停，保留育种进度";
        }
    }


    public static CropsNhAutoController get() {
        return INSTANCE;
    }

    public static boolean isAvailable() {
        return CropsNhRegistryBridge.isAvailable();
    }

    public static boolean isCropStickTile(TileEntity te) {
        return CropsNhRegistryBridge.isCropStickTile(te);
    }

    public static boolean tileHasPlantedCrop(TileEntity te) {
        return CropsNhRegistryBridge.tileHasCrop(te);
    }

    public boolean isActive() {
        if (rotation != null) return true;
        return mode != CropsNhPlanner.Mode.IDLE || activeBuilder != null || activeRestockFetch != null || activeDeposit != null;
    }

    public boolean isBuildingFarm() {
        if (rotation != null && rotation.worker() != null) return rotation.worker().isBuildingFarm();
        return activeBuilder != null;
    }

    public CropsFarmZone getActiveZone() {
        if (rotation != null && rotation.worker() != null) return rotation.worker().getActiveZone();
        return activeZone;
    }

    public CropsNhPlanner.Mode getMode() {
        if (rotation != null && rotation.worker() != null) return rotation.worker().getMode();
        return mode;
    }

    public List<CropsNhPlanner.CropMutationEdge> getActiveMutationChain() {
        if (rotation != null && rotation.worker() != null) return rotation.worker().getActiveMutationChain();
        return activeMutationChain;
    }

    public String getCurrentStageLabel() {
        if (rotation != null && rotation.worker() != null) return rotation.worker().getCurrentStageLabel();
        return currentStageLabel;
    }

    public boolean isAlsoStatLevelAfter() {
        return rotation != null && rotation.improve();
    }

    public String diagnosticContext() {
        return "目标=" + targetName + " [" + targetCropId + "] farm=" + farmAnchor + " mode=" + mode
                + " stage=" + currentStageLabel + " tick=" + tickCounter + " " + statusText;
    }

    private void logFailure(Minecraft mc, String reason, IExecutionStep step) {
        com.gtnhrts.production.execution.TaskManager.get().reportProblem(
                com.gtnhrts.client.RtsI18n.zhEn("作物杂交 ", "Breeding ") + targetName,
                currentStageLabel + (farmAnchor == null ? "" : " " + farmAnchor), reason);
        com.gtnhrts.FailureLog.record(mc, "作物杂交", "target=" + targetCropId + " farm=" + farmAnchor,
                reason, null, () -> diagnosticContext() + (step == null ? "" : " " + step.diagnosticDetail()));
    }

    public String getStatusText() {
        if (rotation != null) return rotation.status();
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn("未启动", "Not started");
        if ("__STOPPED__".equals(statusText)) return RtsI18n.zhEn("已停止", "Stopped");
        return statusText;
    }

    /** 供后台线程规划预览使用的世界地块 + 已拥有作物 + 可用库存的客户端线程不可变快照。 */
    public static final class PreviewInputs {
        public final String canonicalTarget;
        public final boolean available;
        public final boolean alreadyOwned;
        public final Set<String> owned;
        public final Map<ItemKey, Integer> availStock;

        private final CropSurvey survey;
        private final CropPageState.Mode mode;
        private final int amount;

        private PreviewInputs(String canonicalTarget, CropSurvey survey, CropPageState.Mode mode, int amount) {
            this.canonicalTarget = canonicalTarget;
            this.available = survey != null;
            this.owned = available ? Collections.unmodifiableSet(survey.owned()) : Set.of();
            this.alreadyOwned = containsNormalized(owned,canonicalTarget);
            this.availStock = available ? survey.stock() : Map.of();
            this.survey = survey;
            this.mode = mode;
            this.amount = amount;
        }
    }

    /** 旧接口允许只预览附近农田。正式任务只使用玩家亲自指定的区域。 */
    public PreviewInputs capturePreviewInputsOnClientThread(String targetCrop, CropsFarmZone optionalZone) {
        List<CropsFarmZone> fields = new ArrayList<>();
        Minecraft mc = Minecraft.getMinecraft();
        if (optionalZone != null && optionalZone.isValid()) fields.add(optionalZone);
        else if (mc != null && mc.thePlayer != null) fields.add(CropsFarmZone.centeredSquare(
                "preview","附近",InputOverrideHandler.getPlayerFeet(mc.thePlayer),10,null));
        return captureOrder(targetCrop,fields,CropPageState.Mode.SEED,1);
    }

    public PreviewInputs captureOrder(String target, List<CropsFarmZone> fields, CropPageState.Mode mode, int amount) {
        return captureOrder(target,fields,mode,amount,21,31,1);
    }

    public PreviewInputs captureOrder(String target, List<CropsFarmZone> fields, CropPageState.Mode mode, int amount,
                                       int gr, int ga, int re) {
        Minecraft mc = Minecraft.getMinecraft();
        String canonical = CropsNhRegistryBridge.resolveCanonicalCropId(target);
        CropSurvey survey = !isAvailable() || mc == null || mc.thePlayer == null || mc.theWorld == null
                ? null : CropSurvey.capture(mc,fields,new CropBreeding.StatGoal(gr,ga,re));
        return new PreviewInputs(canonical,survey,mode,amount);
    }

    /** 后台线程只访问快照和注册表，不访问世界。 */
    public MutationPlanSummary computePreviewFromSnapshot(PreviewInputs inputs) {
        if (inputs == null || !inputs.available) {
            return new MutationPlanSummary(inputs != null ? inputs.canonicalTarget : "", false, false,
                    List.of(), Set.of(), List.of(), RtsI18n.zhEn("CropsNH 未就绪", "CropsNH not ready"));
        }
        long t0 = System.nanoTime();
        MutationPlanSummary plan = new CropPreview(inputs.survey,inputs.canonicalTarget,inputs.mode,inputs.amount).describe();
        long elapsedMs = Math.max(0L, (System.nanoTime() - t0) / 1_000_000L);
        if (elapsedMs >= 5L) {
            com.gtnhrts.client.lifecycle.ClientWarmupManager.logPerf("crops_preview_plan", elapsedMs,
                    "target=" + inputs.canonicalTarget + " chainSteps=" + plan.chain.size());
        }
        return plan;
    }

    /** 后台得出品种链后，主线程按实际方块补上本轮的布局和物料提示。 */
    public MutationPlanSummary inspectOrder(MutationPlanSummary plan, List<CropsFarmZone> fields,
                                            CropPageState.Mode mode, int amount) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || fields.isEmpty()
                || !plan.reachable && plan.chain.isEmpty()) return plan;
        CropSurvey survey = CropSurvey.capture(mc,fields);
        var dispatch = CropDispatch.check(mc,survey,new CropRoute(plan.chain,Set.of(),mode == CropPageState.Mode.IMPROVE && !plan.chain.isEmpty()),plan.targetCrop,mode,amount);
        return dispatch.describe(mc,plan);
    }

    public MutationPlanSummary previewMutationPlan(String targetCrop, CropsFarmZone optionalZone) {
        return computePreviewFromSnapshot(capturePreviewInputsOnClientThread(targetCrop, optionalZone));
    }

    private CropsFarmZone zoneAtFeet() {
        Minecraft mc = Minecraft.getMinecraft();
        CropsFarmZone zone = mc == null || mc.thePlayer == null ? null
                : CropsFarmZoneStore.get().findZoneContaining(InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        if (zone == null) statusText = "请先选择已登记的农田，或站在该农田内";
        return zone;
    }

    public boolean startStatLeveling(String cropId, int minGr, int minGa, int minRe) {
        CropsFarmZone z = zoneAtFeet();
        return z != null && startAutoStatLevelInZone(z, cropId, minGr, minGa, minRe);
    }

    public boolean startAutoMutation(String targetCrop) {
        CropsFarmZone z = zoneAtFeet();
        return z != null && startAutoMutationInZone(z, targetCrop, false, 21, 31, 1);
    }

    /** 在指定田内获取目标种子，可在收到种子后继续提属性。 */
    public boolean startAutoMutationInZone(CropsFarmZone zone,
                                           String targetCrop,
                                           boolean alsoStatLevelAfter,
                                           int minGr,
                                           int minGa,
                                           int minRe) {
        if (this != INSTANCE || isActive() || zone == null || !zone.isValid() || !isAvailable()) return false;
        CropsFarmZoneStore.get().putZone(zone);
        return startParallel(List.of(zone),targetCrop,alsoStatLevelAfter,minGr,minGa,minRe);
    }

    /** 公共 API：在玩家指定的 {@code zone} 内自动建田，并对 {@code cropId} 执行三维属性提纯升级。 */
    public boolean startAutoStatLevelInZone(CropsFarmZone zone, String cropId, int minGr, int minGa, int minRe) {
        return startAutoFarmInZone(zone, CropsNhPlanner.Mode.STAT_LEVEL, cropId,
                Collections.singletonList(cropId), minGr, minGa, minRe);
    }

    /** 兼容旧的单田调用。传入的亲本需要符合当前版本的田间配方。 */
    public boolean startAutoFarmInZone(CropsFarmZone zone,
                                       CropsNhPlanner.Mode targetMode,
                                       String targetCrop,
                                       List<String> parentSeedCropIds,
                                       int minGr,
                                       int minGa,
                                       int minRe) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!isAvailable() || mc == null || mc.thePlayer == null || zone == null || !zone.isValid()) {
            return false;
        }
        if (this != INSTANCE || isActive()) return false;
        CropsFarmZoneStore.get().putZone(zone);
        boolean level = targetMode == CropsNhPlanner.Mode.STAT_LEVEL;
        CropPageState.Mode action = level ? CropPageState.Mode.LEVEL : CropPageState.Mode.SEED;
        return startRotation(List.of(zone),targetCrop,action,1,minGr,minGa,minRe,parentSeedCropIds);
    }

    /** 每个执行器只负责排给它的一个步骤，不能自行另选亲本或换到其他田。 */
    void beginStep(Minecraft mc, CropSchedule.Step step, CropsFarmBuilderPlanner.FarmLayout area,
                   Map<ItemKey,Integer> stock, CropBreeding.StatGoal goal, boolean preferStats) {
        startedWorld = mc.theWorld;
        workArea = area;
        activeZone = step.field().zone();
        farmAnchor = activeZone.centerPos();
        targetCropId = step.target();
        targetName = CropsNhRegistryBridge.cropName(targetCropId);
        requestedSeeds = step.quantity();
        statGoal = goal;
        improve = preferStats || step.work() == CropSchedule.Work.LEVEL;
        if (preferStats && step.work() == CropSchedule.Work.CROSS)
            requestedSeeds += CropSeedBank.bags(mc,targetCropId,null);
        work = step.work();
        assigned = step.recipe();
        mode = work == CropSchedule.Work.LEVEL ? CropsNhPlanner.Mode.STAT_LEVEL : CropsNhPlanner.Mode.AUTO_MUTATE;
        activeMutationChain = assigned == null ? List.of() : List.of(assigned);
        currentStageLabel = switch (work) {
            case CROSS -> (assigned.poolMutation ? "突变池 · " : "固定杂交 · ") + targetName;
            case MULTIPLY -> "扩种 " + targetName + " ×" + requestedSeeds;
            case COLLECT -> "取种 " + targetName;
            case LEVEL -> "提属性 " + targetName + " " + statGoal.growth() + "/" + statGoal.gain() + "/" + statGoal.resistance();
        };
        statusText = currentStageLabel;
        if (heldGoal(mc,work == CropSchedule.Work.LEVEL) || work == CropSchedule.Work.COLLECT) return;
        if (work == CropSchedule.Work.MULTIPLY && step.field().count(targetCropId)>0) return;
        if (assigned != null) setup = CropsNhRegistryBridge.computeOptimalCrossSlotPlan(
                targetCropId,assigned.parents,assigned.poolMutation,assigned.poolName,stock);
        activeBuilder = builder();
    }

    private CropsFarmBuilderAction builder() {
        List<String> parents = assigned != null ? assigned.parents : work == CropSchedule.Work.LEVEL
                ? List.of(targetCropId,targetCropId) : List.of(targetCropId);
        return new CropsFarmBuilderAction(activeZone,parents,targetCropId,setup)
                .inArea(workArea, improve ? statGoal : null);
    }

    public boolean startAutoFarmInZone(String zoneId,
                                       CropsNhPlanner.Mode targetMode,
                                       String targetCrop,
                                       List<String> parentSeedCropIds,
                                       int minGr,
                                       int minGa,
                                       int minRe) {
        CropsFarmZone zone = CropsFarmZoneStore.get().getZone(zoneId);
        return zone != null && startAutoFarmInZone(zone, targetMode, targetCrop, parentSeedCropIds, minGr, minGa, minRe);
    }

    public void stop() {
        if (this == INSTANCE) {
            pauseBreeding();
            CropRotation.discard();
        }
        Minecraft mc = Minecraft.getMinecraft();
        boolean wasActive = isActive();
        if (suspendedBuilder != null) {
            suspendedBuilder.cancel(mc);
            suspendedBuilder = null;
        }
        if (activeBuilder != null) {
            activeBuilder.cancel(mc);
            activeBuilder = null;
        }
        if (activeRestockFetch != null) {
            activeRestockFetch.cancel(mc);
            activeRestockFetch = null;
        }
        if (activeDeposit != null) {
            activeDeposit.cancel(mc);
            activeDeposit = null;
        }
        activeZone = null;
        activeMutationChain = Collections.emptyList();
        currentStageLabel = "";
        pickup.reset();
        crossSticks.reset();
        planting.reset();
        if (this == INSTANCE) lens.reset();
        optionalFetchTicks = 0;
        confirmedCross = null;
        care.stop(mc);
        recentTileActionMs.clear();
        approachingPlant = null;
        mode = CropsNhPlanner.Mode.IDLE;
        statusText = "__STOPPED__";
        if (wasActive) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    private boolean heldGoal(Minecraft mc, boolean statsRequired) {
        return CropSeedBank.bags(mc, targetCropId, statsRequired ? statGoal : null) >= requestedSeeds;
    }

    public void tick(Minecraft mc) {
        if (rotation != null) {
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) { pauseBreeding(); return; }
            if (!rotation.tick(mc)) {
                statusText = rotation.error;
                rotation.cancel();
                rotation = null;
                NavigationEngine.get().cancel();
            }
            return;
        }
        tickSite(mc,List.of());
    }

    void tickSite(Minecraft mc, List<CropsNhPlanner.CropPlotState> fieldWork) {
        yieldField = false;
        if ((mode == CropsNhPlanner.Mode.IDLE && activeBuilder == null && activeRestockFetch == null && activeDeposit == null)
                || mc == null || mc.thePlayer == null || mc.theWorld == null) return;

        if (mc.theWorld != startedWorld || activeZone == null) {
            stop();
            statusText = "世界已切换，已暂停";
            return;
        }
        boolean siteLoaded = mc.theWorld.checkChunksExist(activeZone.minX, activeZone.y - 2, activeZone.minZ,
                activeZone.maxX, activeZone.y + 1, activeZone.maxZ);
        if (!siteLoaded && (activeBuilder != null || care.active() || planting.pending() || crossSticks.pending())) {
            // 不在未加载的地块上建田。暂停后按真实世界恢复，防止把未知方块当空气。
            if (!canYield()) {
                stop();
                statusText = "农田区块卸载，已暂停，请靠近后恢复";
                return;
            }
            statusText = "等待农田区块加载";
            yieldField = true;
            return;
        }
        if (care.active()) { care.tick(mc); return; }
        // 阶段 A：在玩家指定的 CropsFarmZone 内以满速 20 TPS 执行自动农田建造
        if (activeBuilder != null) {
            activeBuilder.reserved = reserved;
            IExecutionStep.Status bst = activeBuilder.tick(mc);
            if (activeBuilder.needsSeedBackup != null) {
                suspendedBuilder = activeBuilder;
                activeBuilder = null;
                return;
            }
            statusText = activeBuilder.getStatusText();
            if (activeBuilder.waitingForSupply()) yieldField = true;
            if (bst == IExecutionStep.Status.DONE) {
                activeBuilder = null;
                statusText = "农田已就绪 · " + currentStageLabel;
                GtnhRtsMod.LOG.info("[CropsNH] Farm build complete in {} -> handing off to {} ({})",
                        activeZone, mode, targetCropId);
                TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
                actionCooldown = 4;
            } else if (bst == IExecutionStep.Status.FAILED) {
                String err = activeBuilder.getFailureReason();
                logFailure(mc, err, activeBuilder);
                activeBuilder.cancel(mc);
                activeBuilder = null;
                mode = CropsNhPlanner.Mode.IDLE;
                statusText = RtsI18n.zhEn("自动建田失败: ", "Auto-farm build failed: ") + err;
                GtnhRtsMod.LOG.error("[CropsNH] Auto-farm build failed: {}", err);
                TaskManager.sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + statusText);
            }
            return;
        }

        // 阶段 B0：收获或补货前若玩家背包已满，以 20 TPS 自动将杂物存入仓储
        if (activeDeposit != null) {
            statusText = RtsI18n.zhEn("杂交整理背包: ", "Breeding inventory offload: ") + activeDeposit.getStatusText();
            IExecutionStep.Status dst = activeDeposit.tick(mc);
            if (dst == IExecutionStep.Status.DONE || dst == IExecutionStep.Status.FAILED) {
                if (dst == IExecutionStep.Status.FAILED) {
                    logFailure(mc, activeDeposit.getFailureReason(), activeDeposit);
                    GtnhRtsMod.LOG.warn("[CropsNH] Auto-deposit failed: {}", activeDeposit.getFailureReason());
                }
                activeDeposit = null;
                actionCooldown = 4;
            }
            return;
        }

        // 阶段 B：以 20 TPS 自动补货（提取下一阶段突变亲本种子或备用作物架）
        if (activeRestockFetch != null) {
            statusText = RtsI18n.zhEn("杂交补料: ", "Breeding restock: ") + activeRestockFetch.getStatusText();
            if (optionalFetchTicks > 0 && --optionalFetchTicks == 0) {
                activeRestockFetch.cancel(mc);
                activeRestockFetch = null;
                NavigationEngine.get().cancel();
                statusText = "辅助物资暂时取不到，继续杂交";
                return;
            }
            IExecutionStep.Status fst = activeRestockFetch.tick(mc);
            if (fst == IExecutionStep.Status.DONE || fst == IExecutionStep.Status.FAILED) {
                if (fst == IExecutionStep.Status.FAILED) {
                    logFailure(mc, activeRestockFetch.getFailureReason(), activeRestockFetch);
                    GtnhRtsMod.LOG.warn("[CropsNH] Restock fetch failed: {}", activeRestockFetch.getFailureReason());
                }
                activeRestockFetch = null;
                optionalFetchTicks = 0;
                actionCooldown = 4;
            }
            return;
        }

        if (pickup.active()) {
            pickup.tick(mc);
            return;
        }

        tickCounter++;
        if (planting.pending()) {
            BlockPos3 pos = planting.target();
            var live = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
            switch (planting.check(live,tickCounter)) {
                case WAIT -> { return; }
                case FAILED -> {
                    logFailure(mc, "连续 3 次未确认播种 @" + pos, null);
                    stop();
                    statusText = "连续 3 次未确认播种 @" + pos + "，请检查种子、土壤和权限";
                    TaskManager.sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + statusText);
                    return;
                }
                case CONFIRMED -> statusText = "亲本已种下 @" + pos;
                case CHANGED, RETRY -> { /* 重新扫描并按当前地块决定下一步。 */ }
            }
        }
        if (crossSticks.pending()) {
            BlockPos3 pos = crossSticks.target();
            String layer = crossSticks.base() ? "第一根作物架" : "双层杂交架";
            CropsNhPlanner.CropPlotState plot = CropsNhRegistryBridge.readPlotState(pos,
                    mc.theWorld.getTileEntity(pos.x, pos.y, pos.z));
            boolean second = !crossSticks.base();
            CrossStickPlacement.Result result = crossSticks.check(plot, tickCounter);
            if (second && (result == CrossStickPlacement.Result.CONFIRMED
                    || result == CrossStickPlacement.Result.OCCUPIED)) confirmedCross = pos;
            if (result == CrossStickPlacement.Result.WAIT) return;
            if (result == CrossStickPlacement.Result.FAILED) {
                logFailure(mc, "连续 3 次未确认" + layer + " @" + pos, null);
                stop();
                statusText = "连续 3 次未确认" + layer + " @" + pos + "，已暂停。请检查放置权限和地块";
                TaskManager.sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + statusText);
                return;
            }
            if (result == CrossStickPlacement.Result.CONFIRMED) {
                statusText = "已确认" + layer + " @" + pos;
                GtnhRtsMod.LOG.info("[CropsNH] Confirmed {} @{}", layer, pos);
            } else if (result == CrossStickPlacement.Result.RETRY) {
                GtnhRtsMod.LOG.warn("[CropsNH] No confirmation for {} @{}, rechecking plot", layer, pos);
            }
        }
        if (actionCooldown > 0) {
            actionCooldown--;
            return;
        }
        if (tickCounter % 6 != 0) return;
        CropSeedBank.observe(mc);
        if (mode == CropsNhPlanner.Mode.STAT_LEVEL && heldGoal(mc,true)) {
            statusText = "已收到达标种子 " + targetName + "，提属性完成";
            completed = true;
            mode = CropsNhPlanner.Mode.IDLE;
            TaskManager.sendChat(EnumChatFormatting.GREEN + statusText);
            return;
        }

        // 扫描玩家实时背包中持有的作物种子种类及其最高三维属性评分
        Set<String> invCrops = collectPlayerInventoryCrops(mc);
        boolean targetInInventory = heldGoal(mc,false);
        int bestHeldStatScore = findBestHeldStatScore(mc, targetCropId);

        // 提属性只能使用未被其它位置订走的袋子换代，不能先拔掉弱株再发现无种可换。
        if (mode == CropsNhPlanner.Mode.STAT_LEVEL
                && CropSeedBank.held(mc,targetCropId) <= reserved.getOrDefault(CropsNhPlanner.normalizeId(targetCropId),0))
            bestHeldStatScore = 0;

        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE && targetInInventory) {
            statusText = "已收到种子 · " + targetName + " ×" + requestedSeeds;
            completed = true;
            GtnhRtsMod.LOG.info("[CropsNH] AUTO_MUTATE GOAL COMPLETED: {} in player inventory!", targetCropId);
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            mode = CropsNhPlanner.Mode.IDLE;
            return;
        }

        // 整片已选农田都要除草。批量繁殖还可顺路收其他成熟的同种植株，不改动原来的补种位。
        if (!fieldWork.isEmpty()) {
            long now = System.currentTimeMillis();
            if (approachingPlant != null && NavigationEngine.get().failedToFindPath()) {
                recentTileActionMs.put(approachingPlant,now);
                approachingPlant = null;
            }
            var plant = CropSites.nextPlant(fieldWork,InputOverrideHandler.getPlayerFeet(mc.thePlayer),
                    recentTileActionMs,now);
            if (plant != null && !PassiveBlacklistStore.get().isBlacklisted(plant.pos)
                    && mc.theWorld.blockExists(plant.pos.x,plant.pos.y,plant.pos.z)) {
                var type = plant.weed ? CropsNhPlanner.ActionType.REMOVE_WEED
                        : CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION;
                statusText = plant.weed ? "清除杂草 @" + plant.pos : "收取 " + targetName + " 的种子 @" + plant.pos;
                clickPlot(mc,new CropsNhPlanner.FarmAction(type,plant.pos,plant.cropId,statusText),false);
                // 鉴定还没同步时先轮到别株，背包里的种子数不变。
                if (yieldField) recentTileActionMs.put(plant.pos,now);
                return;
            }
        }

        if (!siteLoaded) {
            statusText = "等待农田区块加载";
            yieldField = true;
            return;
        }
        List<CropsNhPlanner.CropPlotState> plots = workArea == null || suspendedBuilder != null
                ? scanFarmPlotsInZone(mc.theWorld,activeZone) : scanSite(mc.theWorld,workArea);
        CropsNhPlanner.CropPlotState backup = null;
        if (suspendedBuilder != null) {
            BlockPos3 pos = suspendedBuilder.needsSeedBackup;
            for (CropsNhPlanner.CropPlotState p : plots) if (p.pos.equals(pos)) backup = p;
            if (!CropSeedBank.lastPlant(mc,plots,backup)) {
                activeBuilder = suspendedBuilder;
                suspendedBuilder = null;
                activeBuilder.needsSeedBackup = null;
                return;
            }
        }
        // 只做已分配工作位上的收种、除草和换种。其余田格可以继续生长。
        if (confirmedCross != null) {
            for (var plot : plots) {
                if (confirmedCross.equals(plot.pos) && plot.isEmpty() && !plot.crossCrop) {
                    confirmedCross = null;
                    break;
                }
            }
        }
        if (work == CropSchedule.Work.COLLECT && plots.stream().noneMatch(
                p -> !p.weed && CropsNhPlanner.cropIdMatches(p.cropId,targetCropId))) {
            if (!tryStartSeedRestock(targetCropId)) {
                statusText = "等待取种 " + targetCropId;
                yieldField = true;
            }
            return;
        }
        // 扩种只允许恢复自己的座位。已有空架时走补种逻辑，避免反复启动建田。
        boolean replant = backup == null && work == CropSchedule.Work.MULTIPLY && !CropSeedBank.hasPlant(plots,targetCropId);
        if (replant && (workArea == null || plots.stream().anyMatch(p -> !p.weed && !p.isEmpty()))) {
            statusText = "扩种位被占用，已保留原株，请重新排田";
            yieldField = true;
            return;
        }
        if (plots.isEmpty() && workArea != null && workArea.crossCropPositions.isEmpty()) {
            activeBuilder = builder();
            statusText = "正在补建作物架 · " + targetCropId;
            return;
        }

        Map<ItemKey, Integer> stockNow = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Set<String> plantableSeedsNow = new LinkedHashSet<>(invCrops);
        plantableSeedsNow.addAll(CropsNhRegistryBridge.findObtainableCropIdsFromStock(stockNow));
        String stepTarget = targetCropId;
        List<String> stepParents = replant ? List.of(targetCropId) : Collections.emptyList();
        CropsFarmBuilderPlanner.FarmLayout zoneLayout = workArea;
        int lockedParity = zoneLayout == null ? -1 : zoneLayout.parentParity;
        if (backup == null && assigned != null) {
            stepParents = assigned.parents;
        }
        if (work == CropSchedule.Work.MULTIPLY) {
            currentStageLabel = "扩种 " + targetName + " · 种子袋 " + CropSeedBank.bags(mc,targetCropId,null) + "/" + requestedSeeds;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // 已在田里生根的品种，保留一袋种子作备份。提属性换代可直接用优质袋换弱株。
        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE) {
            for (String id : invCrops) {
                int others = reserved.getOrDefault(CropsNhPlanner.normalizeId(id),0);
                if (CropBreeding.reserveForCross(CropSeedBank.held(mc, id), others, plots, id, stepParents))
                    plantableSeedsNow.removeIf(seed -> CropsNhPlanner.cropIdMatches(seed,id));
            }
        }

        // 只为已分配的杂交位补空记录。亲本位缺记录表示需先放单层架，不能直接播种。
        String blockedCross = "";
        if (zoneLayout != null) {
            for (BlockPos3 pos : zoneLayout.crossCropPositions) {
                if (plots.stream().anyMatch(p -> p.pos.equals(pos))) continue;
                if (canRestoreStick(mc,pos)) {
                    plots.add(new CropsNhPlanner.CropPlotState(pos, null, 1, 1, 1, false, false, false));
                } else {
                    blockedCross = "杂交位受保护或被占用，无法补架 @" + pos;
                }
            }
        }
        CropsNhPlanner.FarmAction act = CropsNhPlanner.computeNextAction(
                mode, plots, stepTarget, stepParents, statGoal.growth(), statGoal.gain(), statGoal.resistance(),
                bestHeldStatScore, targetInInventory, plantableSeedsNow, lockedParity,
                zoneLayout != null ? zoneLayout.parentCropPositions : null,
                zoneLayout != null ? zoneLayout.crossCropPositions : null,
                feet);
        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE && stepParents.isEmpty()
                && act.type != CropsNhPlanner.ActionType.REMOVE_WEED) {
            act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.WAIT_GROWTH,null,stepTarget,"等待目标成熟取种");
        }
        // 先完成本站的补种和放架，再用成熟亲本扩种。绝不把杂交位上的子代当成备用亲本。
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH && zoneLayout != null && backup == null) {
            for (var p : plots) {
                if (!zoneLayout.parentCropPositions.contains(p.pos) || !p.usablePlant() || !p.mature) continue;
                String key = CropsNhPlanner.normalizeId(p.cropId);
                if (propagate.contains(key)) {
                    act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,
                            p.pos,p.cropId,"为并行杂交位扩种 " + CropsNhRegistryBridge.cropName(p.cropId));
                    break;
                }
            }
        }
        String missingSeed = "";
        // 手上只剩保种袋时，从成熟亲本补种，避免只剩一株无法自交。
        if (zoneLayout != null && act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
            List<String> roles = mode == CropsNhPlanner.Mode.STAT_LEVEL ? Collections.singletonList(targetCropId) : stepParents;
            Map<BlockPos3,String> required = CropsNhPlanner.assignParentRoles(zoneLayout.parentCropPositions,zoneLayout.crossCropPositions,roles);
            for (CropsNhPlanner.CropPlotState empty : plots) {
                String need = required.get(empty.pos);
                if (need == null || !empty.isEmpty() || containsNormalized(plantableSeedsNow,need)) continue;
                missingSeed = CropSeedBank.hasPlant(plots,need)
                        ? "等待 " + CropsNhRegistryBridge.cropName(need) + " 成熟留种 @" + empty.pos
                        : "缺亲本种子 " + CropsNhRegistryBridge.cropName(need) + "，等待补种 @" + empty.pos;
                for (CropsNhPlanner.CropPlotState p : plots) {
                    if (p.weed || !p.mature || !CropsNhPlanner.cropIdMatches(need,p.cropId)) continue;
                    act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,p.pos,p.cropId,"补充亲本种子 " + need);
                    break;
                }
                if (act.type != CropsNhPlanner.ActionType.WAIT_GROWTH) break;
            }
        }
        // 优先采收达标植株（包括亲本），拿到真正的种子袋才算完成。
        for (CropsNhPlanner.CropPlotState p : plots) {
            if (p.weed || !p.mature || !CropsNhPlanner.cropIdMatches(p.cropId, stepTarget)) continue;
            boolean goal = mode == CropsNhPlanner.Mode.STAT_LEVEL
                    ? statGoal.accepts(p.growth,p.gain,p.resistance)
                    : stepParents.isEmpty();
            if (goal && act.type != CropsNhPlanner.ActionType.REMOVE_WEED) {
                act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,
                        p.pos,p.cropId,"采集目标种子 " + p.cropId);
                break;
            }
        }
        // 在拔掉最后一株前先用园艺铲取种。替换亲本时 cropHint 是新品种，必须核对原位置的实际作物。
        if (backup == null && (act.type == CropsNhPlanner.ActionType.CLEAR_WRONG_PARENT
                || act.type == CropsNhPlanner.ActionType.CLEAR_UNWANTED_CROP
                || act.type == CropsNhPlanner.ActionType.REPLACE_WEAKEST_PARENT)) {
            for (CropsNhPlanner.CropPlotState p : plots) {
                if (!p.pos.equals(act.targetPos)) continue;
                if (CropSeedBank.isUnwantedOffspring(confirmedCross,p,targetCropId,act.type)) continue;
                if (!CropSeedBank.lastPlant(mc,plots,p)) continue;
                if (!p.mature || p.sick) {
                    statusText = "保留最后一株 " + p.cropId + (p.sick ? "，需治疗剂" : "，等待成熟取种");
                    if (maintainCrops(mc,plots)) return;
                    yieldField = true;
                    return;
                }
                act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,
                        p.pos,p.cropId,"先留种 " + p.cropId);
                break;
            }
        }
        if (backup != null) {
            if (!backup.mature || backup.sick) {
                statusText = "改土前保留独苗 " + backup.cropId + (backup.sick ? "，需治疗剂" : "，等待成熟");
                if (!maintainCrops(mc,plots)) yieldField = true;
                return;
            }
            act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,
                    backup.pos,backup.cropId,"改土前留种 " + backup.cropId);
        }
        if (act.targetPos != null && (!activeZone.containsCropPos(act.targetPos)
                || PassiveBlacklistStore.get().isBlacklisted(act.targetPos))) {
            statusText = "拒绝越界或受保护的农田操作";
            yieldField = true;
            return;
        }
        statusText = currentStageLabel.isEmpty() ? act.detail : "[" + currentStageLabel + "] " + act.detail;
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH && assigned != null) {
            statusText = currentStageLabel + " · 等待亲本生长或杂交";
        }

        if (act.type == CropsNhPlanner.ActionType.GOAL_COMPLETED) {
            completed = true;
            mode = CropsNhPlanner.Mode.IDLE;
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            return;
        }
        boolean restoreParent = act.type == CropsNhPlanner.ActionType.RESTORE_PARENT_STICK;
        boolean placeBase = restoreParent || (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS
                && mc.theWorld.isAirBlock(act.targetPos.x, act.targetPos.y, act.targetPos.z));
        if (placeBase && !canRestoreStick(mc,act.targetPos)) {
            statusText = "原位受保护或被占用，无法补架 @" + act.targetPos;
            yieldField = true;
            return;
        }
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH
                || (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS && !placeBase)) {
            if (maintainCrops(mc,plots)) {
                return;
            }
            if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
                if (inspectNearbyPlants(mc, plots)) return;
                if (!missingSeed.isEmpty()) statusText = missingSeed;
                if (!blockedCross.isEmpty()) statusText = blockedCross;
                for (var plot : plots) {
                    if (plot.sick && !plot.readyParent()) {
                        statusText = CropsNhRegistryBridge.cropName(plot.cropId) + " 生病，等待清理病架 @" + plot.pos;
                        break;
                    }
                }
                yieldField = true;
                return;
            }
        }
        if (act.targetPos == null) {
            return;
        }

        // 播种和放第二根架前再次核对位置。突变池只检查作物本身，固定配方还要满足杂交条件。
        boolean placingCross = act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS;
        if (placingCross || restoreParent || act.type == CropsNhPlanner.ActionType.PLANT_PARENT_SEED) {
            String crop = placingCross ? stepTarget : act.cropHint;
            BlockPos3 pos = act.targetPos;
            String light = CropBed.lightProblem(mc.theWorld,pos,crop);
            if (!light.isEmpty()) {
                statusText = light;
                yieldField = true;
                return;
            }
            List<String> recipe = placingCross && assigned != null && !assigned.poolMutation ? stepParents : List.of();
            if (!CropBed.layersReady(mc.theWorld,pos,crop,recipe)) {
                activeBuilder = builder();
                statusText = "重新核对 " + CropsNhRegistryBridge.cropName(crop) + " 的土壤和关键方块";
                return;
            }
        }
        // 检查是否需要前往基地仓储补充物资！
        if (act.type == CropsNhPlanner.ActionType.PLANT_PARENT_SEED
                && findBestSeedHotbarOrBackpackSlot(mc, act.cropHint, false) < 0) {
            if (tryStartSeedRestock(act.cropHint)) {
                return;
            }
            yieldField = true;
            statusText = RtsI18n.zhEn(
                    "缺少亲本种子: " + act.cropHint + "（背包与储物均未找到）",
                    "Missing parent seed: " + act.cropHint + " (not found in inventory or storage)");
            return;
        }
        if ((restoreParent || placingCross) && findCropStickSlot(mc, false) < 0) {
            if (tryStartCropStickRestock()) {
                return;
            }
            statusText = (restoreParent ? "缺少作物架，等待补亲本架 @" : "缺少作物架，等待补杂交架 @") + act.targetPos;
            yieldField = true;
            return;
        }

        clickPlot(mc,act,placeBase);
    }

    private void clickPlot(Minecraft mc, CropsNhPlanner.FarmAction act, boolean placeBase) {
        BlockPos3 clickPos = placeBase ? act.targetPos.offset(0, -1, 0) : act.targetPos;
        InputOverrideHandler.AimHit aim = placeBase
                ? InputOverrideHandler.findReachableBlockSideHit(mc, clickPos, net.minecraftforge.common.util.ForgeDirection.UP, false)
                : InputOverrideHandler.findReachableBlockHit(mc, clickPos);
        if (aim == null) {
            if (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS)
                statusText = "寻找能点到杂交位的站位 @" + act.targetPos;
            if (!NavigationEngine.get().isBusy()) approachingPlant = clickPos;
            pathToReachablePlotStand(mc, clickPos, placeBase);
            return;
        }
        approachingPlant = null;
        NavigationEngine.get().cancel();
        InputOverrideHandler input = NavigationEngine.get().input();

        switch (act.type) {
            case REMOVE_WEED: {
                long nowMs = System.currentTimeMillis();
                Long lastAct = recentTileActionMs.get(act.targetPos);
                if (lastAct != null && (nowMs - lastAct) < 1500L) {
                    actionCooldown = 6;
                    break;
                }
                var pos = act.targetPos;
                var live = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
                if (live == null || !live.weed || !useSpade(mc, input, aim, "除草")) return;
                recentTileActionMs.put(act.targetPos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Requested weed removal @{}", act.targetPos);
                actionCooldown = 6;
                break;
            }
            case CLEAR_UNWANTED_CROP:
            case CLEAR_WRONG_PARENT:
            case REPLACE_WEAKEST_PARENT:
            case HARVEST_UPGRADE_PARENT:
            case HARVEST_TARGET_MUTATION: {
                long nowMs = System.currentTimeMillis();
                Long lastAct = recentTileActionMs.get(act.targetPos);
                if (lastAct != null && (nowMs - lastAct) < 2000L) {
                    actionCooldown = 6;
                    break;
                }
                boolean isTargetSeedHarvest = (act.type == CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION
                        || act.type == CropsNhPlanner.ActionType.HARVEST_UPGRADE_PARENT);
                BlockPos3 pos = act.targetPos;
                var live = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
                if (live == null || live.weed || live.sick) return;
                if (isTargetSeedHarvest && (!live.mature || !CropsNhPlanner.cropIdMatches(live.cropId,act.cropHint))) return;
                int heldBefore = isTargetSeedHarvest ? CropSeedBank.bags(mc,live.cropId,null) : 0;
                // 在收获珍贵的种子袋前，确保背包至少留有 2 个空闲槽位！
                if (isTargetSeedHarvest) {
                    String chance = live.resistance < 10 ? " · 低抗性可能需要多次收种" : "";
                    statusText = currentStageLabel + " · 收取 " + CropsNhRegistryBridge.cropName(live.cropId) + chance;
                }
                if (isTargetSeedHarvest && countEmptyMainSlots(mc) < 2) {
                    if (!tryStartOverflowDeposit(mc)) {
                        statusText = "请为收种腾出两个背包空格";
                        yieldField = true;
                    }
                    break;
                }
                if (isTargetSeedHarvest) {
                    if (mc.thePlayer.isSneaking()) {
                        statusText = "等待松开潜行，再鉴定和收种";
                        yieldField = true;
                        return;
                    }
                    if (inspectPlant(mc, act.targetPos, aim, true)) return;
                    if (!useSpade(mc, input, aim, "留种")) return;
                } else {
                    // CropsNH 2.0.140 关键机制：ItemSpadeNH 的 BLOCKS_AFFECTED 列表包含 BlockCropSticks！
                    // 手持园艺铲或斧头时执行【左键点击】会瞬间连同作物架方块本体一起敲碎！
                    // 因此必须先切到空手或非工具槽位再左键，使 onLeftClick 仅拔除杂交劣种而完好保留作物架！
                    selectSafeCropClearHotbarSlot(mc);
                    if (isCropStickBreaker(mc.thePlayer.getHeldItem())) {
                        statusText = "请留一个空快捷栏格，避免拆掉作物架";
                        yieldField = true;
                        return;
                    }
                    syncLookAndClickBlock(mc, input, aim);
                }
                recentTileActionMs.put(act.targetPos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Executed {} @{} ({})", act.type, act.targetPos, act.detail);
                if (isTargetSeedHarvest) pickup.start(act.targetPos, live.cropId, heldBefore);
                actionCooldown = 6;
                break;
            }
            case RESTORE_PARENT_STICK:
            case PLACE_CROSS_STICKS: {
                BlockPos3 pos = act.targetPos;
                if (!placeBase) {
                    CropsNhPlanner.CropPlotState live = CropsNhRegistryBridge.readPlotState(pos,
                            mc.theWorld.getTileEntity(pos.x, pos.y, pos.z));
                    if (live == null || live.crossCrop || !live.isEmpty() || live.weed) return;
                    if (mc.thePlayer.isSneaking()) {
                        statusText = "等待松开潜行，再给作物架加第二根 @" + pos;
                        return;
                    }
                }
                int stickSlot = findCropStickSlot(mc, true);
                if (stickSlot < 0) return;
                mc.thePlayer.inventory.currentItem = stickSlot;
                mc.playerController.updateController();
                if (!CropsFarmBuilderAction.isCropStickStack(mc.thePlayer.getCurrentEquippedItem())) return;
                input.setLookTarget(aim.rotation, false);
                boolean accepted = input.rightClickBlockNow(mc, aim);
                crossSticks.sent(pos, placeBase, tickCounter);
                if (act.type == CropsNhPlanner.ActionType.RESTORE_PARENT_STICK)
                    GtnhRtsMod.LOG.info("[CropsNH] Restoring parent stick {} @{}",act.cropHint,pos);
                statusText = "等待确认" + (placeBase ? "第一根作物架" : "双层杂交架") + " @" + pos;
                GtnhRtsMod.LOG.info("[CropsNH] Requested stick layer {} @{}, local={}", placeBase ? 1 : 2, pos, accepted);
                break;
            }
            case PLANT_PARENT_SEED: {
                BlockPos3 pos = act.targetPos;
                var live = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
                if (live == null || live.weed || live.crossCrop || !live.isEmpty()) return;
                if (mc.thePlayer.isSneaking()) {
                    statusText = "等待松开潜行后播种";
                    yieldField = true;
                    return;
                }
                int seedSlot = findBestSeedHotbarOrBackpackSlot(mc, act.cropHint, true);
                if (seedSlot < 0) return;
                mc.thePlayer.inventory.currentItem = seedSlot;
                mc.playerController.updateController();
                if (!CropsFarmBuilderAction.isSeedForCrop(mc.thePlayer.getHeldItem(),act.cropHint)) return;
                input.setLookTarget(aim.rotation, false);
                input.rightClickBlockNow(mc, aim);
                planting.sent(pos,act.cropHint,tickCounter);
                statusText = "等待确认播种 " + CropsNhRegistryBridge.cropName(act.cropHint) + " @" + pos;
                break;
            }
            default:
                break;
        }
    }

    private boolean canRestoreStick(Minecraft mc, BlockPos3 pos) {
        return activeZone.containsCropPos(pos) && mc.theWorld.isAirBlock(pos.x,pos.y,pos.z)
                && !PassiveBlacklistStore.get().isBlacklisted(pos)
                && !PassiveBlacklistStore.get().isBlacklisted(pos.offset(0,-1,0));
    }

    private static List<CropsNhPlanner.CropPlotState> scanSite(World world, CropsFarmBuilderPlanner.FarmLayout area) {
        List<CropsNhPlanner.CropPlotState> plots = new ArrayList<>();
        for (var soil : area.farmlandSoilPositions) {
            var pos = soil.up();
            if (PassiveBlacklistStore.get().isBlacklisted(pos)) continue;
            var plot = CropsNhRegistryBridge.readPlotState(pos,world.getTileEntity(pos.x,pos.y,pos.z));
            if (plot != null) plots.add(plot);
        }
        return plots;
    }

    /** 严格在玩家指定的 {@link CropsFarmZone} 边界内扫描实时 CropsNH 作物架 TileEntity。 */
    public static List<CropsNhPlanner.CropPlotState> scanFarmPlotsInZone(World world, CropsFarmZone zone) {
        if (!isAvailable() || world == null || zone == null || !zone.isValid()) return Collections.emptyList();
        List<CropsNhPlanner.CropPlotState> out = new ArrayList<>();
        for (int x = zone.minX; x <= zone.maxX; x++) {
            for (int z = zone.minZ; z <= zone.maxZ; z++) {
                BlockPos3 p = new BlockPos3(x, zone.y, z);
                if (PassiveBlacklistStore.get().isBlacklisted(p)) continue;
                TileEntity te = world.getTileEntity(p.x, p.y, p.z);
                CropsNhPlanner.CropPlotState st = CropsNhRegistryBridge.readPlotState(p, te);
                if (st != null) out.add(st);
            }
        }
        return out;
    }

    /** 通过已加载区块的 TE 映射表，在 {@code center} 周围指定半径内扫描实时 CropsNH 作物架 TileEntity。 */
    public static List<CropsNhPlanner.CropPlotState> scanFarmPlots(World world, BlockPos3 center, int radius) {
        if (!isAvailable() || world == null || center == null || world.getChunkProvider() == null) {
            return Collections.emptyList();
        }
        List<CropsNhPlanner.CropPlotState> out = new ArrayList<>();
        int minCx = (center.x - radius) >> 4;
        int maxCx = (center.x + radius) >> 4;
        int minCz = (center.z - radius) >> 4;
        int maxCz = (center.z + radius) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded || chunk.chunkTileEntityMap == null) continue;
                @SuppressWarnings("unchecked")
                java.util.Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    if (Math.abs(te.xCoord - center.x) > radius
                            || Math.abs(te.yCoord - center.y) > 2
                            || Math.abs(te.zCoord - center.z) > radius) {
                        continue;
                    }
                    BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (PassiveBlacklistStore.get().isBlacklisted(p)) continue;
                    CropsNhPlanner.CropPlotState st = CropsNhRegistryBridge.readPlotState(p, te);
                    if (st != null) out.add(st);
                }
            }
        }
        return out;
    }

    public static List<CropsNhPlanner.CropMutationEdge> loadLiveMutations() {
        return CropsNhRegistryBridge.loadDeterministicMutations();
    }

    Set<String> collectPlayerInventoryCrops(Minecraft mc) {
        Set<String> out = new LinkedHashSet<>();
        if (mc == null || mc.thePlayer == null) return out;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            String cid = CropsNhRegistryBridge.identifySeedCropId(st);
            if (cid != null && !cid.isEmpty()) out.add(cid);
        }
        return out;
    }

    private boolean tryStartSeedRestock(String cropId) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 4000L) return false;
        lastRestockAttemptMs = now;
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sorted = sortStoragesByDistance(snap);
        ItemKey seedKey = CropsFarmBuilderAction.resolveBestAvailableSeedKey(cropId, sorted,
                improve ? statGoal : null, work == CropSchedule.Work.COLLECT);
        if (seedKey == null) return false;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sorted) {
            int avail = countMatchingInMap(e.getValue(), seedKey);
            if (avail > 0) {
                int want = Math.min(avail, work == CropSchedule.Work.COLLECT ? 1 : 2);
                activeRestockFetch = new StorageFetchAction(e.getKey(), Collections.singletonMap(seedKey, want));
                GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking {}x {} for mutation parent '{}' from @{}",
                        want, seedKey.displayName, cropId, e.getKey());
                return true;
            }
        }
        return false;
    }

    private boolean tryStartCropStickRestock() {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 4000L) return false;
        lastRestockAttemptMs = now;
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sorted = sortStoragesByDistance(snap);
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sorted) {
            if (e.getValue() == null) continue;
            for (Map.Entry<ItemKey, Integer> item : e.getValue().entrySet()) {
                if (item.getKey() == null || item.getValue() == null || item.getValue() <= 0) continue;
                String reg = item.getKey().registryId.toLowerCase(Locale.ROOT);
                if (reg.equals("cropsnh:cropsticks")) {
                    int want = Math.min(item.getValue(), 16);
                    activeRestockFetch = new StorageFetchAction(e.getKey(), Collections.singletonMap(item.getKey(), want));
                    GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking {}x Crop Sticks from @{}", want, e.getKey());
                    return true;
                }
            }
        }
        return false;
    }

    // 等待生长时只检查负责的种植位，优先子代，不为鉴定打断其他田的轮换。
    private boolean inspectNearbyPlants(Minecraft mc, List<CropsNhPlanner.CropPlotState> plots) {
        if (workArea == null || mc.thePlayer.isSneaking() || NavigationEngine.get().isBusy()) return false;
        for (var positions : List.of(workArea.crossCropPositions, workArea.parentCropPositions)) {
            for (var plot : plots) {
                BlockPos3 pos = plot.pos;
                if (!positions.contains(pos) || !plot.usablePlant() || !activeZone.containsCropPos(pos)
                        || PassiveBlacklistStore.get().isBlacklisted(pos)) continue;
                if (inspectPlant(mc, pos, null, false)) return true;
            }
        }
        return false;
    }

    /** 返回 true 表示本轮已安排取镜、换手或鉴定，禁止同一轮再用铲子。 */
    private boolean inspectPlant(Minecraft mc, BlockPos3 pos, InputOverrideHandler.AimHit aim, boolean harvesting) {
        if (!CropsNhRegistryBridge.needsLens(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) {
            lens.clear(pos);
            return false;
        }
        if (aim == null) aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null) return false;
        long now = System.currentTimeMillis();
        ItemStack[] inventory = mc.thePlayer.inventory.mainInventory;
        int slot = 0;
        while (slot < inventory.length && !CropsNhRegistryBridge.isPlantLens(inventory[slot])) slot++;
        if (slot == inventory.length) {
            if (countEmptyMainSlots(mc) >= 3 && lens.canFetch(now)) {
                var stores = sortStoragesByDistance(StationRegistry.get().getStorageContentsSnapshot());
                for (var store : stores) {
                    if (store.getValue() == null) continue;
                    for (var entry : store.getValue().entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0
                                || !"cropsnh:plantLens".equalsIgnoreCase(entry.getKey().registryId)) continue;
                        activeRestockFetch = new StorageFetchAction(store.getKey(), Collections.singletonMap(entry.getKey(), 1));
                        optionalFetchTicks = 240;
                        statusText = "领取植物透镜";
                        return true;
                    }
                }
            }
            if (harvesting && lens.shouldWarn()) {
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] 缺少植物透镜，继续收种，种子袋可能未鉴定");
            }
            return false;
        }
        if (slot >= 9) {
            if (HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, 6)) {
                actionCooldown = 3;
                statusText = "准备植物透镜";
                return true;
            }
            if (!harvesting) return false;
            statusText = "请将植物透镜移到快捷栏";
            yieldField = true;
            return true;
        }
        if (!lens.tryInspect(pos, now)) {
            if (!harvesting) return false;
            statusText = "等待作物鉴定，暂缓收种 @" + pos;
            yieldField = true;
            return true;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        InputOverrideHandler input = NavigationEngine.get().input();
        input.setLookTarget(aim.rotation, false);
        boolean clicked = CropsNhRegistryBridge.isPlantLens(mc.thePlayer.getCurrentEquippedItem())
                && input.rightClickBlockNow(mc, aim);
        statusText = (clicked ? "正在鉴定作物 @" : "透镜未生效，稍后重试 @") + pos;
        // 使用正常方块交互，等下一轮读取作物状态，不直接修改种子 NBT。
        actionCooldown = 10;
        return true;
    }

    private boolean tryStartSpadeRestock() {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 5000L) return false;
        lastRestockAttemptMs = now;
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sorted = sortStoragesByDistance(snap);
        BlockPos3 fallbackPos = null;
        ItemKey fallbackKey = null;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sorted) {
            if (e.getValue() == null) continue;
            for (Map.Entry<ItemKey, Integer> item : e.getValue().entrySet()) {
                if (item.getKey() == null || item.getValue() == null || item.getValue() <= 0) continue;
                String reg = item.getKey().registryId.toLowerCase(Locale.ROOT);
                if (reg.equals("cropsnh:reinforcedspade")) {
                    lastRestockAttemptMs = now;
                    activeRestockFetch = new StorageFetchAction(e.getKey(), Collections.singletonMap(item.getKey(), 1));
                    GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking Reinforced Spade from @{}", e.getKey());
                    return true;
                }
                if (fallbackKey == null && reg.equals("cropsnh:spade")) {
                    fallbackPos = e.getKey();
                    fallbackKey = item.getKey();
                }
            }
        }
        if (fallbackKey != null && fallbackPos != null) {
            lastRestockAttemptMs = now;
            activeRestockFetch = new StorageFetchAction(fallbackPos, Collections.singletonMap(fallbackKey, 1));
            GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking ordinary Spade from @{}", fallbackPos);
            return true;
        }
        return false;
    }

    private boolean maintainCrops(Minecraft mc, List<CropsNhPlanner.CropPlotState> plots) {
        if (workArea == null || plots.isEmpty()) return false;
        long now = System.currentTimeMillis();
        int slot = findFertilizerHotbarSlot(mc);
        int cap = slot < 0 ? 100 : CropsNhRegistryBridge.getFertilizerMaxStorage(mc.thePlayer.inventory.mainInventory[slot]);
        var hungry = care.hungryPlot(plots,workArea.parentCropPositions,improve,
                CropsNhRegistryBridge.getCropTier(targetCropId) >= 4,cap,now);
        boolean dry = improve && care.wantWater(plots,now);
        int can = dry ? CropCare.canSlot(mc) : -1;
        if (care.canFetch(now) && (hungry != null && slot < 0 || dry && can < 0) && countEmptyMainSlots(mc) >= 3) {
            var stores = sortStoragesByDistance(StationRegistry.get().getStorageContentsSnapshot());
            activeRestockFetch = care.supply(stores,hungry != null && slot < 0,dry && can < 0,now);
            if (activeRestockFetch != null) {
                optionalFetchTicks = 240;
                statusText = "领取可用肥料和浇水壶";
                return true;
            }
        }
        var center = workArea.crossCropPositions.isEmpty() ? null : workArea.crossCropPositions.get(0);
        if (hungry != null && slot >= 0 && care.feed(mc,hungry,slot,now)
                || dry && can >= 0 && care.startWater(mc,plots,center,can,now)) {
            statusText = care.status == null ? "准备水肥" : care.status;
            actionCooldown = 4;
            return true;
        }
        return false;
    }

    static void pathToReachablePlotStand(Minecraft mc, BlockPos3 targetPos, boolean soilTop) {
        if (NavigationEngine.get().isBusy()) return;
        BlockPos3 losStand = InputOverrideHandler.findBestLineOfSightStandPosForSide(mc, targetPos,
                soilTop ? net.minecraftforge.common.util.ForgeDirection.UP : null, false, true);
        Goal goal = (losStand != null)
                ? Goals.block(losStand)
                : Goals.near(targetPos.x, targetPos.y, targetPos.z, 1);
        NavigationEngine.get().setGoalAndPath(goal, false, false);
    }

    static void syncLookAndClickBlock(Minecraft mc,
                                              InputOverrideHandler input,
                                              InputOverrideHandler.AimHit aim) {
        input.faceInteraction(mc.thePlayer, aim.rotation);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    aim.rotation.yaw, aim.rotation.pitch, mc.thePlayer.onGround));
        }
        input.setLookTarget(aim.rotation, false);
        mc.playerController.clickBlock(aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ, aim.hit.sideHit);
        mc.thePlayer.swingItem();
    }

    /** 在玩家背包中查找肥效最高的 CropsNH 肥料（cropsnh:fertilizer 100 > 林业堆肥 50/25 > 骨粉 5）。 */
    private static int findFertilizerHotbarSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int bestSlot = -1;
        int bestPot = 0;
        for (int i = 0; i < 36; i++) {
            int pot = CropsNhRegistryBridge.getFertilizerPotency(inv[i]);
            if (pot > bestPot || (pot == bestPot && pot > 0 && bestSlot >= 9 && i < 9)) {
                bestPot = pot;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortStoragesByDistance(
            Map<BlockPos3, Map<ItemKey, Integer>> snap) {
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> list = new ArrayList<>(snap.entrySet());
        BlockPos3 ref = activeZone != null ? activeZone.centerPos() : farmAnchor;
        if (ref == null) return list;
        list.sort((a, b) -> {
            double da = WorldStation.AE2_WIRELESS_POS.equals(a.getKey()) ? 25.0D : a.getKey().distSq(ref);
            double db = WorldStation.AE2_WIRELESS_POS.equals(b.getKey()) ? 25.0D : b.getKey().distSq(ref);
            return Double.compare(da, db);
        });
        return list;
    }

    private int findBestHeldStatScore(Minecraft mc, String cropId) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int slot = CropSeedBank.bestSlot(inv,cropId,statGoal);
        return slot < 0 ? Integer.MIN_VALUE : statGoal.score(CropsNhRegistryBridge.readSeedStatsFromStack(inv[slot]));
    }

    private int findBestSeedHotbarOrBackpackSlot(Minecraft mc, String cropId, boolean swapToHotbar) {
        int bestSlot = CropSeedBank.bestSlot(mc.thePlayer.inventory.mainInventory, cropId, improve ? statGoal : null);
        if (bestSlot < 0) return -1;
        if (bestSlot >= 9) {
            if (swapToHotbar) {
                if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, bestSlot, 6)) {
                    yieldField = true;
                    statusText = "请把亲本种子移到快捷栏";
                } else actionCooldown = 3;
                return -1; // 等待下一 tick 让交换进快捷栏的物品栈稳定同步
            }
            return bestSlot;
        }
        return bestSlot;
    }

    private static int findCropStickSlot(Minecraft mc, boolean swapToHotbar) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (CropsFarmBuilderAction.isCropStickStack(inv[i])) return i;
        }
        for (int i = 9; i < 36; i++) {
            if (CropsFarmBuilderAction.isCropStickStack(inv[i])) {
                if (swapToHotbar) {
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 7);
                    return -1;
                }
                return i;
            }
        }
        return -1;
    }

    /** 只右键除草或收种。缺铲时不允许退化为破坏作物架。 */
    private boolean useSpade(Minecraft mc, InputOverrideHandler input, InputOverrideHandler.AimHit aim, String action) {
        int slot = findSpadeHotbarSlot(mc, true);
        if (slot == -2) {
            actionCooldown = 3;
            return false;
        }
        if (slot < 0) {
            if (slot == -1 && tryStartSpadeRestock()) return false;
            statusText = slot == -1 ? action + "需要园艺铲，已保留作物架" : "请将园艺铲移到快捷栏";
            yieldField = true;
            return false;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        input.setLookTarget(aim.rotation, false);
        if (CropsNhRegistryBridge.isSpade(mc.thePlayer.getCurrentEquippedItem())
                && input.rightClickBlockNow(mc, aim)) return true;
        statusText = "园艺铲未生效，稍后重试";
        actionCooldown = 12;
        return false;
    }

    /** -1 缺铲，-2 正在换手，-3 暂时无法换手。 */
    static int findSpadeHotbarSlot(Minecraft mc, boolean swapToHotbar) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int normal = -1;
        for (int i = 0; i < (swapToHotbar ? inv.length : 9); i++) {
            if (CropsNhRegistryBridge.isReinforcedSpade(inv[i])) {
                if (i < 9) return i;
                if (HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 5)) return -2;
                return normal >= 0 && normal < 9 ? normal : -3;
            }
            if (normal < 0 && CropsNhRegistryBridge.isSpade(inv[i])) normal = i;
        }
        if (normal < 9) return normal;
        return HeadlessContainerHelper.swapMainInventoryToHotbar(mc, normal, 5) ? -2 : -3;
    }

    /**
     * 在左键拔除 CropsNH 作物架上的杂种前，将快捷栏切换至非园艺铲且非斧头/破木工具的槽位，
     * 确保 {@code TileEntityCropSticks.onLeftClick} 仅拔掉不需要的植株而完好保留作物架！
     */
    static void selectSafeCropClearHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int cur = mc.thePlayer.inventory.currentItem;
        if (cur >= 0 && cur < 9 && !isCropStickBreaker(inv[cur])) {
            return;
        }
        // 优先切换到空快捷栏槽位，其次选择任意非破坏类物品（如种子袋或作物架）
        for (int i = 0; i < 9; i++) {
            if (inv[i] == null || inv[i].stackSize <= 0) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return;
            }
        }
        for (int i = 0; i < 9; i++) {
            if (!isCropStickBreaker(inv[i])) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return;
            }
        }
    }

    static boolean isCropStickBreaker(ItemStack st) {
        if (st == null || st.getItem() == null) return false;
        if (CropsNhRegistryBridge.isSpade(st)) return true;
        if (st.getItem() instanceof net.minecraft.item.ItemAxe) return true;
        try {
            if (st.getItem().getHarvestLevel(st, "axe") >= 0) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static int countEmptyMainSlots(Minecraft mc) {
        int empty = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.stackSize <= 0) empty++;
        }
        return empty;
    }

    private boolean keepWorkingSeed(ItemStack st) {
        String crop = CropsNhRegistryBridge.identifySeedCropId(st);
        if (crop == null) return false;
        if (CropsNhPlanner.cropIdMatches(crop,targetCropId)) return true;
        for (CropsNhPlanner.CropMutationEdge edge : activeMutationChain)
            for (String parent : edge.parents) if (CropsNhPlanner.cropIdMatches(parent,crop)) return true;
        return false; // 非本阶段的种子袋可进仓，按品种和属性取回。
    }

    private boolean tryStartOverflowDeposit(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 5000L) return false;
        BlockPos3 target = null;
        if (UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
            target = WorldStation.AE2_WIRELESS_POS;
        } else {
            StationRegistry.get().scanAroundPlayer();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sortStoragesByDistance(
                    StationRegistry.get().getStorageContentsSnapshot())) {
                if (WorldStation.AE2_WIRELESS_POS.equals(e.getKey())) continue;
                if (!StationRegistry.get().acceptsTerminalDeposit(e.getKey(), InputOverrideHandler.getPlayerFeet(mc.thePlayer))) continue;
                target = e.getKey();
                break;
            }
        }
        if (target == null) return false;
        Set<ItemKey> keep = new java.util.HashSet<>();
        keep.add(CropsFarmBuilderPlanner.KEY_DIRT);
        keep.add(CropsFarmBuilderPlanner.KEY_EMPTY_BUCKET);
        keep.add(CropsFarmBuilderPlanner.KEY_WATER_BUCKET);
        keep.add(CropsFarmBuilderPlanner.KEY_CROP_STICKS);
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.getItem() == null) continue;
            if (CropsFarmBuilderAction.isCropStickStack(st)
                    || CropsFarmBuilderAction.isPickaxeOrDrillStack(st)
                    || CropsFarmBuilderAction.isHoeStack(st)
                    || CropsNhRegistryBridge.isSpade(st) || CropsNhRegistryBridge.isPlantLens(st)
                    || CropCare.can(st) || CropsNhRegistryBridge.isFertilizer(st)
                    || CropsNhRegistryBridge.isPlantCure(st)
                    || keepWorkingSeed(st)) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null) keep.add(k);
            }
        }
        lastRestockAttemptMs = now;
        activeDeposit = new StorageDepositAction(target, keep, 4);
        GtnhRtsMod.LOG.info("[CropsNH] Backpack nearly full before harvest -> auto-offloading surplus into @{}", target);
        return true;
    }

    private static boolean containsNormalized(Set<String> set, String target) {
        if (set == null || target == null || target.isEmpty()) return false;
        String tn = CropsNhPlanner.normalizeId(target);
        for (String s : set) {
            if (CropsNhPlanner.normalizeId(s).equals(tn)) return true;
        }
        return false;
    }

    private static int countMatchingInMap(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target)) sum += Math.max(0, e.getValue());
        }
        return sum;
    }
}
