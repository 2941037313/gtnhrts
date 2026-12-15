package com.gtnhrts.features.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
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
 * GTNH 2.9.0 实时 CropsNH 自动建田、多步自动杂交突变、自动育种与三维属性升级总控制器。
 *
 * <p>100% 纯客户端实现：通过 {@link CropsNhRegistryBridge} 实时读取客户端 {@code ICropStickTile}、
 * {@code CropRegistry} 与 {@code MutationRegistry}（同时涵盖 2/3/4 亲本确定性突变与 {@code IMutationPool} 突变池）。
 * 在玩家指定的 {@link CropsFarmZone} 内全自动托管完整生命周期：
 * <ol>
 *   <li>计算从现有/可获取种子到目标作物 {@code targetCrop} 的最短多步突变链；</li>
 *   <li>在指定区域内自动建造农田（自动提取/合成建材与第 0 阶段亲本、自动铺设所需底块、
 *       由内向外防踩踏锄地、按图着色规则播种亲本）；</li>
 *   <li>实时监控育种状态、安全除草、仅在相邻亲本可繁育时插上双层杂交架、
 *       无损收获目标突变作物并上前拾取掉落的种子袋；</li>
 *   <li>自动推进多步突变阶段（从基地仓储提取下一阶段亲本种子、清理旧亲本、
 *       换种下一阶段图着色亲本），直至成功获得 {@code targetCrop}；</li>
 *   <li>可选无缝衔接到安全三维属性升级阶段（最高至 Gr21/Ga31/Re0），用收获的高属性种子袋
 *       持续替换场上的最弱亲本。</li>
 * </ol>
 * </p>
 */
public final class CropsNhAutoController {
    private static final CropsNhAutoController INSTANCE = new CropsNhAutoController();

    /** 供 UI 展示的多步突变路线 + 双层杂交位环境狙击方案预览摘要。 */
    public static final class MutationPlanSummary {
        public final String targetCrop;
        public final boolean reachable;
        public final boolean alreadyOwned;
        public final List<CropsNhPlanner.CropMutationEdge> chain;
        public final Set<String> ownedCrops;
        public final List<ItemKey> requiredSubSoils;
        public final CropsNhRegistryBridge.CrossSlotSnipePlan step0SnipePlan;
        public final String summaryText;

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
    private final Map<BlockPos3, Long> recentFertilizeMs = new java.util.HashMap<>();
    private final Map<BlockPos3, Long> recentTileActionMs = new java.util.HashMap<>();
    private StorageFetchAction activeRestockFetch;
    private StorageDepositAction activeDeposit;

    private String targetCropId = "";
    private boolean alsoStatLevelAfter;
    private int targetGrowth = 21;
    private int targetGain = 31;
    private int maxResistance = 0;

    private List<CropsNhPlanner.CropMutationEdge> activeMutationChain = Collections.emptyList();
    private String currentStageLabel = "";
    private int tickCounter;
    private int actionCooldown;
    private int pickupTicks;
    private BlockPos3 pickupOrigin;
    private boolean pickupWalkStarted;
    private int weedBreakWaitTicks;
    private long lastRestockAttemptMs;
    private String statusText = "__IDLE__";

    CropsNhAutoController() {}

    // 单例只负责轮巡。每块田有独立的操作冷却、补料、拾取和建田状态。
    private CropRotation rotation;
    CropsNhPlanner.CropMutationEdge assigned;
    boolean completed, yieldField;
    final Map<String,Integer> reserved = new LinkedHashMap<>();
    private CropsFarmBuilderAction suspendedBuilder;
    private World startedWorld;
    private Set<String> lastParents;
    private Map<ItemKey,Integer> lastStock;
    private String lastGoal;

    void setImprove(boolean value) { alsoStatLevelAfter = value; }
    boolean canYield() {
        return !crossSticks.pending() && activeBuilder == null && activeRestockFetch == null && activeDeposit == null
                && pickupTicks <= 0 && actionCooldown == 0 && weedBreakWaitTicks <= 0;
    }

    public boolean startParallel(List<CropsFarmZone> fields, String target, boolean improve, int gr, int ga, int re) {
        return startRotation(fields, target, false, improve, gr, ga, re, false);
    }

    public boolean hasCheckpoint() { return CropRotation.hasSave(); }
    public boolean resumeBreeding() { return startRotation(null, "", false, false, 0, 0, 0, true); }

    private boolean startRotation(List<CropsFarmZone> fields, String goal, boolean stat, boolean improve,
                                  int gr, int ga, int re, boolean resume) {
        if (isActive()) return false;
        CropRotation next = new CropRotation();
        if (!(resume ? next.resume() : next.begin(fields, goal, stat, improve, gr, ga, re))) {
            next.cancel();
            statusText = next.error;
            return false;
        }
        rotation = next;
        return true;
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
        if (rotation != null) return rotation.worker().isActive();
        return mode != CropsNhPlanner.Mode.IDLE || activeBuilder != null || activeRestockFetch != null || activeDeposit != null;
    }

    public boolean isBuildingFarm() {
        if (rotation != null) return rotation.worker().isBuildingFarm();
        return activeBuilder != null;
    }

    public CropsFarmZone getActiveZone() {
        if (rotation != null) return rotation.worker().getActiveZone();
        return activeZone;
    }

    public CropsNhPlanner.Mode getMode() {
        if (rotation != null) return rotation.worker().getMode();
        return mode;
    }

    public List<CropsNhPlanner.CropMutationEdge> getActiveMutationChain() {
        if (rotation != null) return rotation.worker().getActiveMutationChain();
        return activeMutationChain;
    }

    public String getCurrentStageLabel() {
        if (rotation != null) return rotation.worker().getCurrentStageLabel();
        return currentStageLabel;
    }

    public boolean isAlsoStatLevelAfter() {
        if (rotation != null) return rotation.worker().isAlsoStatLevelAfter();
        return alsoStatLevelAfter;
    }

    public String getStatusText() {
        if (rotation != null) return rotation.label() + rotation.worker().getStatusText();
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

        PreviewInputs(String canonicalTarget, boolean available, boolean alreadyOwned,
                      Set<String> owned, Map<ItemKey, Integer> availStock) {
            this.canonicalTarget = canonicalTarget;
            this.available = available;
            this.alreadyOwned = alreadyOwned;
            this.owned = owned;
            this.availStock = availStock;
        }
    }

    /**
     * 严格在 Minecraft 客户端线程上快速采集实时地块与库存快照（耗时 &lt;0.2ms），
     * 以便 {@link #computePreviewFromSnapshot(PreviewInputs)} 中的重度 BFS 与底块狙击计算可安全放到后台线程执行。
     */
    public PreviewInputs capturePreviewInputsOnClientThread(String targetCrop, CropsFarmZone optionalZone) {
        Minecraft mc = Minecraft.getMinecraft();
        String canonical = CropsNhRegistryBridge.resolveCanonicalCropId(targetCrop);
        if (!isAvailable() || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return new PreviewInputs(canonical, false, false, Collections.emptySet(), Collections.emptyMap());
        }
        List<CropsNhPlanner.CropPlotState> plots = (optionalZone != null && optionalZone.isValid())
                ? scanFarmPlotsInZone(mc.theWorld, optionalZone)
                : scanFarmPlots(mc.theWorld, InputOverrideHandler.getPlayerFeet(mc.thePlayer), 10);
        Set<String> owned = Collections.unmodifiableSet(new LinkedHashSet<>(collectOwnedAndObtainableCrops(mc, plots, true)));
        boolean already = containsNormalized(owned, canonical);
        Map<ItemKey, Integer> availStock = already
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(StationRegistry.get().collectAvailableStock(mc.thePlayer)));
        return new PreviewInputs(canonical, true, already, owned, availStock);
    }

    /**
     * 纯只读的突变链 + 双层杂交位环境狙击规划器，仅操作不可变的 {@link PreviewInputs}
     * 与已缓存的只读 {@link CropsNhRegistryBridge} 注册表数据（零 MC World / OpenGL 访问）。
     */
    public MutationPlanSummary computePreviewFromSnapshot(PreviewInputs inputs) {
        if (inputs == null || !inputs.available) {
            return new MutationPlanSummary(inputs != null ? inputs.canonicalTarget : "", false, false,
                    Collections.emptyList(), Collections.emptySet(), Collections.emptyList(),
                    RtsI18n.zhEn("CropsNH 未就绪", "CropsNH not ready"));
        }
        long t0 = System.nanoTime();
        String canonical = inputs.canonicalTarget;
        Set<String> owned = inputs.owned;
        if (inputs.alreadyOwned) {
            return new MutationPlanSummary(canonical, true, true, Collections.emptyList(),
                    owned, CropsNhRegistryBridge.getRequiredSubSoilsForCrop(canonical),
                    RtsI18n.zhEn("已持有目标作物种子: ", "Already own target crop seed: ") + canonical);
        }
        List<CropsNhPlanner.CropMutationEdge> dets = CropsNhRegistryBridge.loadDeterministicMutations();
        List<CropsNhPlanner.MutationPoolDef> pools = CropsNhRegistryBridge.loadMutationPools();
        Map<ItemKey, Integer> availStock = inputs.availStock;
        // 过滤掉库存中缺少所需 y-1 土壤或 y-2 底块的已拥有作物（例如没有水银块时排除银光叶 Shimmerleaf！）
        Set<String> growableOwned = new LinkedHashSet<>();
        for (String c : owned) {
            if (CropsNhRegistryBridge.canGrowCropWithStock(c, availStock)) {
                growableOwned.add(c);
            }
        }
        CropsNhPlanner.PoolPairSelector pairSelector = (outCrop, pool, knownMembers, detList) ->
                CropsNhRegistryBridge.chooseBestPoolParents(outCrop, pool, knownMembers, detList, availStock);
        List<CropsNhPlanner.CropMutationEdge> chain = CropsNhPlanner.planMutationChain(
                growableOwned, canonical, dets, pools, pairSelector,
                c -> CropsNhRegistryBridge.canGrowCropWithStock(c, availStock));
        List<ItemKey> subSoils = new ArrayList<>(CropsNhRegistryBridge.getRequiredSubSoilsForCrop(canonical));
        for (CropsNhPlanner.CropMutationEdge e : chain) {
            for (ItemKey ss : e.requiredSubSoils) {
                if (!subSoils.contains(ss)) subSoils.add(ss);
            }
        }
        long elapsedMs = Math.max(0L, (System.nanoTime() - t0) / 1_000_000L);
        if (elapsedMs >= 5L) {
            com.gtnhrts.client.lifecycle.ClientWarmupManager.logPerf("crops_preview_plan", elapsedMs,
                    "target=" + canonical + " chainSteps=" + chain.size());
        }
        List<String> missing = new ArrayList<>();
        if (chain.isEmpty()) {
            // 不考虑环境再算一次，仅用于解释失败，不会把不可种植的路线交给执行器。
            chain = CropsNhPlanner.planMutationChain(owned, canonical, dets, pools);
            if (chain.isEmpty()) missing.addAll(CropBreeding.missing(canonical, owned, dets, pools));
        }
        Set<String> needed = new LinkedHashSet<>();
        needed.add(canonical);
        for (CropsNhPlanner.CropMutationEdge edge : chain) {
            needed.addAll(edge.parents);
            needed.add(edge.outputCrop);
        }
        for (String id : needed) {
            if (CropsNhRegistryBridge.canGrowCropWithStock(id, availStock)) continue;
            List<ItemKey> subs = CropsNhRegistryBridge.getRequiredSubSoilsForCrop(id);
            String hint = subs.isEmpty() ? "" : "，底块候选 " + subs.get(0).displayName;
            for (CropsFarmBuilderPlanner.SoilSpec spec : CropsNhRegistryBridge.getAllCandidateSoilsForCrop(id)) {
                if (spec.soilBlock != null) { hint += "，土壤候选 " + spec.soilBlock.displayName; break; }
            }
            missing.add(id + " 缺种植条件" + hint);
        }
        if (!missing.isEmpty()) {
            return new MutationPlanSummary(canonical, false, false, chain, owned, subSoils, null,
                    String.join("；", missing));
        }
        CropsNhPlanner.CropMutationEdge step0 = chain.get(0);
        CropsNhRegistryBridge.CrossSlotSnipePlan snipe = CropsNhRegistryBridge.computeOptimalCrossSlotPlan(
                step0.outputCrop, step0.parents, step0.poolMutation, step0.poolName, availStock);
        StringBuilder sb = new StringBuilder(
                RtsI18n.zhEn("突变链路(" + chain.size() + "步): ", "Mutation chain (" + chain.size() + " step(s)): "));
        for (int i = 0; i < chain.size(); i++) {
            if (i > 0) sb.append(" => ");
            sb.append(chain.get(i));
        }
        sb.append(RtsI18n.zhEn(" | 杂交位配置: ", " | Cross-slot setup: ")).append(snipe.summary);
        return new MutationPlanSummary(canonical, true, false, chain, owned, subSoils, snipe, sb.toString());
    }

    /**
     * 基于当前已拥有种子（{@code optionalZone} 内已种作物 + 玩家背包 + 基地容器/AE2）
     * 生成通往 {@code targetCrop} 的纯客户端多步突变链预览，非常适合自定义 UI 展示！
     */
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

    public boolean startStatLeveling(String cropId, int maxGr, int maxGa, int maxRe) {
        CropsFarmZone z = zoneAtFeet();
        return z != null && startAutoStatLevelInZone(z, cropId, maxGr, maxGa, maxRe);
    }

    public boolean startAutoMutation(String targetCrop) {
        CropsFarmZone z = zoneAtFeet();
        return z != null && startAutoMutationInZone(z, targetCrop, false, 21, 31, 1);
    }

    /**
     * 公共 API：在玩家指定的 {@code zone} 内自动建田，执行完整多步突变链以培育出 {@code targetCrop}，
     * 并可按需无缝衔接到三维属性升级模式！
     */
    public boolean startAutoMutationInZone(CropsFarmZone zone,
                                           String targetCrop,
                                           boolean alsoStatLevelAfter,
                                           int maxGr,
                                           int maxGa,
                                           int maxRe) {
        this.alsoStatLevelAfter = alsoStatLevelAfter;
        return startAutoFarmInZone(zone, CropsNhPlanner.Mode.AUTO_MUTATE, targetCrop, null, maxGr, maxGa, maxRe);
    }

    /** 公共 API：在玩家指定的 {@code zone} 内自动建田，并对 {@code cropId} 执行三维属性提纯升级。 */
    public boolean startAutoStatLevelInZone(CropsFarmZone zone, String cropId, int maxGr, int maxGa, int maxRe) {
        this.alsoStatLevelAfter = false;
        return startAutoFarmInZone(zone, CropsNhPlanner.Mode.STAT_LEVEL, cropId,
                Collections.singletonList(cropId), maxGr, maxGa, maxRe);
    }

    /**
     * 面向玩家指定区域（「杂交位置我自己定」）的 CropsNH 自动建田 + 育种/突变交接统一公共 API。
     *
     * <p>当 {@code targetMode == AUTO_MUTATE} 且 {@code parentSeedCropIds} 为空时，自动在 CropsNH
     * 实时确定性突变与突变池上运行多步 BFS，选出第 0 阶段亲本，并在 {@code zone.underSoilBlock == null} 时
     * 自动推导所需的底块（例如铁蕨自动匹配铁块）。</p>
     */
    public boolean startAutoFarmInZone(CropsFarmZone zone,
                                       CropsNhPlanner.Mode targetMode,
                                       String targetCrop,
                                       List<String> parentSeedCropIds,
                                       int maxGr,
                                       int maxGa,
                                       int maxRe) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!isAvailable() || mc == null || mc.thePlayer == null || zone == null || !zone.isValid()) {
            return false;
        }
        if (this == INSTANCE) {
            if (isActive()) return false;
            CropsFarmZoneStore.get().putZone(zone);
            return startRotation(Collections.singletonList(zone), targetCrop,
                    targetMode != CropsNhPlanner.Mode.AUTO_MUTATE, alsoStatLevelAfter, maxGr, maxGa, maxRe, false);
        }
        startedWorld = mc.theWorld;
        boolean keepStatAfter = this.alsoStatLevelAfter;
        stop();
        this.alsoStatLevelAfter = keepStatAfter;

        String canonicalTarget = CropsNhRegistryBridge.resolveCanonicalCropId(targetCrop);
        CropsNhPlanner.Mode resolvedMode = (targetMode == null || targetMode == CropsNhPlanner.Mode.IDLE)
                ? CropsNhPlanner.Mode.STAT_LEVEL : targetMode;

        List<String> seedsToPlant = new ArrayList<>();
        CropsFarmZone effectiveZone = zone;
        CropsNhRegistryBridge.CrossSlotSnipePlan step0Snipe = null;
        boolean skipBuilderForLiveStatLevel = false;

        if (resolvedMode == CropsNhPlanner.Mode.AUTO_MUTATE) {
            MutationPlanSummary plan = previewMutationPlan(canonicalTarget, zone);
            if (!plan.reachable && assigned == null && (parentSeedCropIds == null || parentSeedCropIds.isEmpty())) {
                statusText = plan.summaryText;
                return false;
            }
            this.activeMutationChain = assigned == null ? plan.chain : Collections.singletonList(assigned);
            step0Snipe = assigned == null ? plan.step0SnipePlan :
                    CropsNhRegistryBridge.computeOptimalCrossSlotPlan(assigned.outputCrop, assigned.parents,
                            assigned.poolMutation, assigned.poolName, StationRegistry.get().collectAvailableStock(mc.thePlayer));
            if (plan.alreadyOwned && assigned == null && !scanFarmPlotsInZone(mc.theWorld, zone).isEmpty()) skipBuilderForLiveStatLevel = true;
            if (parentSeedCropIds != null && !parentSeedCropIds.isEmpty()) {
                for (String p : parentSeedCropIds) {
                    if (p != null && !p.trim().isEmpty()) {
                        seedsToPlant.add(CropsNhRegistryBridge.resolveCanonicalCropId(p));
                    }
                }
            } else if (!plan.chain.isEmpty()) {
                seedsToPlant.addAll(plan.chain.get(0).parents);
                this.currentStageLabel = RtsI18n.zhEn("步骤 1/", "Step 1/") + plan.chain.size() + ": " + plan.chain.get(0);
            } else if (plan.alreadyOwned) {
                seedsToPlant.add(canonicalTarget);
                this.currentStageLabel = RtsI18n.zhEn("已持有 ", "Already own ") + canonicalTarget;
            } else {
                this.statusText = (plan.summaryText != null && !plan.summaryText.isEmpty())
                        ? plan.summaryText
                        : RtsI18n.zhEn(
                                "未找到从当前可用种子到 " + canonicalTarget + " 的杂交突变路径（请确认库存中有基础亲本种子）",
                                "No mutation path found from available seeds to " + canonicalTarget + " (ensure base parent seeds are in stock)");
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + statusText);
                GtnhRtsMod.LOG.info("[CropsNH] Aborted AUTO_MUTATE in zone {}: unreachable target {}", effectiveZone.name, canonicalTarget);
                return false;
            }
        } else {
            this.activeMutationChain = Collections.emptyList();
            List<CropsNhPlanner.CropPlotState> existingPlots = scanFarmPlotsInZone(mc.theWorld, zone);
            Set<String> owned = collectOwnedAndObtainableCrops(mc, existingPlots, true);
            if (!canonicalTarget.isEmpty() && !containsNormalized(owned, canonicalTarget)) {
                this.statusText = RtsI18n.zhEn(
                        "未在农田区、背包或存储中找到 " + canonicalTarget + " 种子，无法单步提属性（请先杂交获取）",
                        "Seed " + canonicalTarget + " not found in farm zone, inventory, or storage — cannot stat-level (crossbreed it first)");
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + statusText);
                GtnhRtsMod.LOG.info("[CropsNH] Aborted STAT_LEVEL in zone {}: target seed {} not found in zone/inv/storage",
                        effectiveZone.name, canonicalTarget);
                return false;
            }
            if (!canonicalTarget.isEmpty() && existingPlots != null) {
                String targetNorm = CropsNhPlanner.normalizeId(canonicalTarget);
                for (CropsNhPlanner.CropPlotState p : existingPlots) {
                    if (!p.isEmpty() && !p.weed && CropsNhPlanner.normalizeId(p.cropId).equals(targetNorm)) {
                        skipBuilderForLiveStatLevel = true;
                        break;
                    }
                }
            }
            if (parentSeedCropIds != null && !parentSeedCropIds.isEmpty()) {
                for (String p : parentSeedCropIds) {
                    if (p != null && !p.trim().isEmpty()) {
                        seedsToPlant.add(CropsNhRegistryBridge.resolveCanonicalCropId(p));
                    }
                }
            } else if (!canonicalTarget.isEmpty()) {
                seedsToPlant.add(canonicalTarget);
            }
        }

        CropsFarmZoneStore.get().putZone(effectiveZone);
        this.activeZone = effectiveZone;
        this.farmAnchor = effectiveZone.centerPos();
        this.targetCropId = canonicalTarget;
        this.targetGrowth = Math.max(1, Math.min(23, maxGr));
        this.targetGain = Math.max(1, Math.min(31, maxGa));
        this.maxResistance = Math.max(1, Math.min(31, maxRe));
        this.mode = resolvedMode;

        if (heldGoal(mc, resolvedMode == CropsNhPlanner.Mode.STAT_LEVEL)) {
            activeBuilder = null;
            statusText = "背包已有目标，正在确认种子";
        } else if (skipBuilderForLiveStatLevel) {
            this.activeBuilder = null;
            this.statusText = RtsI18n.zhEn("CropsNH 单步提属性: ", "CropsNH Stat-Leveling: ")
                    + effectiveZone.name + " -> " + canonicalTarget
                    + " (" + targetGrowth + "/" + targetGain + "/" + maxResistance + ")";
        } else {
            String step0Output = canonicalTarget;
            if (resolvedMode == CropsNhPlanner.Mode.AUTO_MUTATE && !activeMutationChain.isEmpty()) {
                step0Output = activeMutationChain.get(0).outputCrop;
            }
            this.activeBuilder = new CropsFarmBuilderAction(effectiveZone, seedsToPlant, step0Output, step0Snipe);
            this.statusText = (resolvedMode == CropsNhPlanner.Mode.AUTO_MUTATE
                    ? RtsI18n.zhEn("CropsNH 自动建田+突变培育: ", "CropsNH Auto-Build + Mutation: ")
                    : RtsI18n.zhEn("CropsNH 自动建田+提属性: ", "CropsNH Auto-Build + Stat-Leveling: "))
                    + effectiveZone.name + " -> " + canonicalTarget
                    + (currentStageLabel.isEmpty() ? "" : (" [" + currentStageLabel + "]"));
        }
        TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
        GtnhRtsMod.LOG.info("[CropsNH] Started {} in zone {} target={} skipBuilder={} step0Parents={} chain={}",
                resolvedMode, effectiveZone, canonicalTarget, skipBuilderForLiveStatLevel, seedsToPlant, activeMutationChain);
        return true;
    }

    public boolean startAutoFarmInZone(String zoneId,
                                       CropsNhPlanner.Mode targetMode,
                                       String targetCrop,
                                       List<String> parentSeedCropIds,
                                       int maxGr,
                                       int maxGa,
                                       int maxRe) {
        CropsFarmZone zone = CropsFarmZoneStore.get().getZone(zoneId);
        return zone != null && startAutoFarmInZone(zone, targetMode, targetCrop, parentSeedCropIds, maxGr, maxGa, maxRe);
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
        alsoStatLevelAfter = false;
        pickupTicks = 0;
        pickupOrigin = null;
        pickupWalkStarted = false;
        crossSticks.reset();
        recentFertilizeMs.clear();
        recentTileActionMs.clear();
        mode = CropsNhPlanner.Mode.IDLE;
        statusText = "__STOPPED__";
        if (wasActive) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    private boolean heldGoal(Minecraft mc, boolean statsRequired) {
        if (!statsRequired) return CropSeedBank.held(mc,targetCropId) >= (assigned == null ? 1 : 2);
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (!CropsNhPlanner.cropIdMatches(CropsNhRegistryBridge.identifySeedCropId(st),targetCropId)) continue;
            int[] v = CropsNhRegistryBridge.readSeedStatsFromStack(st);
            if (CropBreeding.meets(v[0],v[1],v[2],targetGrowth,targetGain,maxResistance)) return true;
        }
        return false;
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
        yieldField = false;
        if ((mode == CropsNhPlanner.Mode.IDLE && activeBuilder == null && activeRestockFetch == null && activeDeposit == null)
                || mc == null || mc.thePlayer == null || mc.theWorld == null) return;

        if (mc.theWorld != startedWorld || activeZone == null) {
            stop();
            statusText = "世界已切换，已暂停";
            return;
        }
        if (!mc.theWorld.checkChunksExist(activeZone.minX, activeZone.y - 2, activeZone.minZ,
                activeZone.maxX, activeZone.y + 1, activeZone.maxZ)) {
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
            if (bst == IExecutionStep.Status.DONE) {
                activeBuilder = null;
                statusText = RtsI18n.zhEn("建田完成，已自动切入 ", "Farm build complete; switching to ")
                        + (mode == CropsNhPlanner.Mode.AUTO_MUTATE
                                ? RtsI18n.zhEn("多步突变杂交", "multi-step mutation")
                                : RtsI18n.zhEn("自动提属性", "auto stat-leveling"))
                        + ": " + targetCropId;
                GtnhRtsMod.LOG.info("[CropsNH] Farm build complete in {} -> handing off to {} ({})",
                        activeZone, mode, targetCropId);
                TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
                actionCooldown = 4;
            } else if (bst == IExecutionStep.Status.FAILED) {
                String err = activeBuilder.getFailureReason();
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
            IExecutionStep.Status fst = activeRestockFetch.tick(mc);
            if (fst == IExecutionStep.Status.DONE || fst == IExecutionStep.Status.FAILED) {
                if (fst == IExecutionStep.Status.FAILED) {
                    GtnhRtsMod.LOG.warn("[CropsNH] Restock fetch failed: {}", activeRestockFetch.getFailureReason());
                }
                activeRestockFetch = null;
                actionCooldown = 4;
            }
            return;
        }

        // 阶段 C：收获突变作物或亲本后，按防踩踏路径上前拾取掉落的种子袋！
        if (pickupTicks > 0 && pickupOrigin != null) {
            pickupTicks--;
            AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                    pickupOrigin.x - 3.0, pickupOrigin.y - 1.5, pickupOrigin.z - 3.0,
                    pickupOrigin.x + 4.0, pickupOrigin.y + 2.5, pickupOrigin.z + 4.0);
            @SuppressWarnings("unchecked")
            List<EntityItem> rawDrops = mc.theWorld.getEntitiesWithinAABB(EntityItem.class, box);
            List<EntityItem> drops = new ArrayList<>();
            if (rawDrops != null) {
                for (EntityItem d : rawDrops) {
                    if (d != null && !d.isDead && d.getEntityItem() != null && d.getEntityItem().stackSize > 0) {
                        drops.add(d);
                    }
                }
            }
            if (drops.isEmpty() && pickupTicks > 28) return; // 等服务端同步掉落物
            if (drops.isEmpty()) {
                NavigationEngine.get().cancel();
                pickupTicks = 0;
                pickupOrigin = null;
                pickupWalkStarted = false;
            } else if (!pickupWalkStarted || !NavigationEngine.get().isBusy()) {
                pickupWalkStarted = true;
                EntityItem targetDrop = null;
                double bestSeedDist = Double.MAX_VALUE;
                double bestAnyDist = Double.MAX_VALUE;
                EntityItem fallbackDrop = null;
                // 优先直接走向距离最近的实时 CropsNH 种子袋掉落物实体！
                for (EntityItem d : drops) {
                    double distSq = d.getDistanceSqToEntity(mc.thePlayer);
                    if (CropsNhRegistryBridge.identifySeedCropId(d.getEntityItem()) != null) {
                        if (distSq < bestSeedDist) {
                            bestSeedDist = distSq;
                            targetDrop = d;
                        }
                    } else if (distSq < bestAnyDist) {
                        bestAnyDist = distSq;
                        fallbackDrop = d;
                    }
                }
                if (targetDrop == null) {
                    targetDrop = fallbackDrop;
                }
                int standY = CropsNhPlanner.computeSeedDropStandY(targetDrop.posY);
                BlockPos3 dp = new BlockPos3(
                        (int) Math.floor(targetDrop.posX),
                        standY,
                        (int) Math.floor(targetDrop.posZ));
                net.minecraft.block.Block dropGround = mc.theWorld.getBlock(dp.x, dp.y - 1, dp.z);
                Goal goal = (dropGround != net.minecraft.init.Blocks.farmland)
                        ? Goals.block(dp)
                        : Goals.near(dp.x, dp.y, dp.z, 1);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (!goal.isInGoal(feet.x, feet.y, feet.z)) {
                    NavigationEngine.get().setGoalAndPath(goal, false, false);
                }
            }
            return;
        }

        tickCounter++;
        if (crossSticks.pending()) {
            BlockPos3 pos = crossSticks.target();
            String layer = crossSticks.base() ? "第一根作物架" : "双层杂交架";
            CropsNhPlanner.CropPlotState plot = CropsNhRegistryBridge.readPlotState(pos,
                    mc.theWorld.getTileEntity(pos.x, pos.y, pos.z));
            CrossStickPlacement.Result result = crossSticks.check(plot, tickCounter);
            if (result == CrossStickPlacement.Result.WAIT) return;
            if (result == CrossStickPlacement.Result.FAILED) {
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
            statusText = "已收到达标种子 " + targetCropId + "，提属性完成";
            completed = true;
            mode = CropsNhPlanner.Mode.IDLE;
            TaskManager.sendChat(EnumChatFormatting.GREEN + statusText);
            return;
        }

        // 扫描玩家实时背包中持有的作物种子种类及其最高三维属性评分
        Set<String> invCrops = collectPlayerInventoryCrops(mc);
        boolean targetInInventory = heldGoal(mc,false);
        int bestHeldStatScore = findBestHeldStatScore(mc, targetCropId);

        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE && targetInInventory) {
            if (alsoStatLevelAfter) {
                mode = CropsNhPlanner.Mode.STAT_LEVEL;
                activeMutationChain = Collections.emptyList();
                currentStageLabel = RtsI18n.zhEn("提属性阶段: ", "Stat-Leveling Stage: ") + targetCropId;
                statusText = RtsI18n.zhEn(
                        "突变成功！已获得 " + targetCropId + "，自动切入提属性模式",
                        "Mutation succeeded! Obtained " + targetCropId + "; switching to stat-leveling");
                GtnhRtsMod.LOG.info("[CropsNH] Target {} obtained in inventory -> transitioning to STAT_LEVEL!", targetCropId);
                TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
                return;
            }
            statusText = RtsI18n.zhEn("突变培育完成！已收获目标种子: ", "Mutation complete! Harvested target seed: ") + targetCropId;
            completed = true;
            GtnhRtsMod.LOG.info("[CropsNH] AUTO_MUTATE GOAL COMPLETED: {} in player inventory!", targetCropId);
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            mode = CropsNhPlanner.Mode.IDLE;
            return;
        }

        List<CropsNhPlanner.CropPlotState> plots = scanFarmPlotsInZone(mc.theWorld, activeZone);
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
        if (plots.isEmpty()) {
            if (activeZone != null && mode != CropsNhPlanner.Mode.IDLE) {
                List<String> rebuildParents = (mode == CropsNhPlanner.Mode.AUTO_MUTATE && !activeMutationChain.isEmpty())
                        ? activeMutationChain.get(0).parents
                        : Collections.singletonList(targetCropId);
                String rebuildOut = (mode == CropsNhPlanner.Mode.AUTO_MUTATE && !activeMutationChain.isEmpty())
                        ? activeMutationChain.get(0).outputCrop
                        : targetCropId;
                CropsNhRegistryBridge.CrossSlotSnipePlan rebuildSnipe =
                        (mode == CropsNhPlanner.Mode.AUTO_MUTATE && !activeMutationChain.isEmpty())
                                ? CropsNhRegistryBridge.computeOptimalCrossSlotPlan(
                                        activeMutationChain.get(0).outputCrop,
                                        activeMutationChain.get(0).parents,
                                        activeMutationChain.get(0).poolMutation,
                                        activeMutationChain.get(0).poolName,
                                        StationRegistry.get().collectAvailableStock(mc.thePlayer))
                                : null;
                GtnhRtsMod.LOG.info("[CropsNH] No crop sticks detected in zone {} -> auto-launching builder for {}",
                        activeZone.name, rebuildOut);
                activeBuilder = new CropsFarmBuilderAction(activeZone, rebuildParents, rebuildOut, rebuildSnipe);
                statusText = RtsI18n.zhEn("正在自动补建作物架与双层土壤: ", "Auto-rebuilding crop sticks & dual-layer soil: ")
                        + rebuildOut;
                return;
            }
            statusText = RtsI18n.zhEn("CropsNH: 农田范围内未检测到作物架", "CropsNH: No crop sticks detected in farm range");
            return;
        }

        // 每 6 tick 评估周期仅统一计算一次当前可用总库存 stockNow 与可种植种子集合 plantableSeedsNow！
        Map<ItemKey, Integer> stockNow = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Set<String> plantableSeedsNow = new LinkedHashSet<>(invCrops);
        plantableSeedsNow.addAll(CropsNhRegistryBridge.findObtainableCropIdsFromStock(stockNow));
        String stepTarget = targetCropId;
        List<String> stepParents = Collections.emptyList();
        CropsNhPlanner.CropMutationEdge activeEdgeNow = null;
        CropsFarmBuilderPlanner.FarmLayout zoneLayout = (activeZone != null)
                ? CropsFarmBuilderPlanner.computeLayout(activeZone)
                : null;
        int lockedParity = (zoneLayout != null) ? zoneLayout.parentParity : -1;
        if (backup == null && mode == CropsNhPlanner.Mode.AUTO_MUTATE) {
            // 在确定性突变与突变池上实时计算多步突变链！
            // 关键：仅将玩家背包、基地仓储以及【亲本位】上的作物计为「已拥有」——
            // 严禁将【杂交位】上尚未成熟的幼苗计为已拥有，从而保护其顺利长熟、
            // 收获其种子袋并成功捡起后，才允许推进到下一突变阶段！
            int parentParity = (lockedParity >= 0) ? lockedParity : CropsNhPlanner.detectParentParity(plots, null);
            Set<String> ownedForChain = new LinkedHashSet<>(plantableSeedsNow);
            ownedForChain.addAll(invCrops);
            for (CropsNhPlanner.CropPlotState p : plots) {
                if (!p.isEmpty() && !p.weed && (((p.pos.x + p.pos.z) & 1) == parentParity)) {
                    ownedForChain.add(p.cropId);
                }
            }

            List<CropsNhPlanner.CropMutationEdge> chain = activeMutationChain;
            if (assigned != null) {
                chain = Collections.singletonList(assigned);
            } else if (!ownedForChain.equals(lastParents) || !stockNow.equals(lastStock) || !targetCropId.equals(lastGoal)) {
                lastParents = new LinkedHashSet<>(ownedForChain);
                lastStock = new LinkedHashMap<>(stockNow);
                lastGoal = targetCropId;
                List<CropsNhPlanner.CropMutationEdge> dets = CropsNhRegistryBridge.loadDeterministicMutations();
                List<CropsNhPlanner.MutationPoolDef> pools = CropsNhRegistryBridge.loadMutationPools();
                Set<String> growableForChain = new LinkedHashSet<>();
                for (String c : ownedForChain) {
                    // 父本底块可能已经铺在地里，不能因背包余量变零就中止正在生长的阶段。
                    if (CropSeedBank.hasPlant(plots,c) || CropsNhRegistryBridge.canGrowCropWithStock(c, stockNow)) {
                        growableForChain.add(c);
                    }
                }
                CropsNhPlanner.PoolPairSelector pairSel = (outCrop, pool, knownMembers, detList) ->
                        CropsNhRegistryBridge.chooseBestPoolParents(outCrop, pool, knownMembers, detList, stockNow);
                chain = CropsNhPlanner.planMutationChain(
                        growableForChain, targetCropId, dets, pools, pairSel,
                        c -> CropSeedBank.hasPlant(plots,c) || CropsNhRegistryBridge.canGrowCropWithStock(c, stockNow));
            }
            this.activeMutationChain = chain;

            if (!chain.isEmpty()) {
                activeEdgeNow = chain.get(0);
                stepTarget = activeEdgeNow.outputCrop;
                stepParents = activeEdgeNow.parents;
                currentStageLabel = RtsI18n.zhEn(
                        "当前阶段: " + activeEdgeNow + " (余" + chain.size() + "步)",
                        "Current stage: " + activeEdgeNow + " (" + chain.size() + " left)");
            } else {
                // 目标作物可能已经长在杂交位上或已种在亲本位上等待成熟收获！
                boolean growingOnPlot = false;
                for (CropsNhPlanner.CropPlotState p : plots) {
                    if (!p.isEmpty() && CropsNhPlanner.cropIdMatches(p.cropId, targetCropId)) {
                        growingOnPlot = true;
                        break;
                    }
                }
                if (!growingOnPlot) {
                    if (containsNormalized(plantableSeedsNow,targetCropId) && tryStartSeedRestock(mc,targetCropId)) return;
                    yieldField = true;
                    statusText = RtsI18n.zhEn(
                            "CropsNH: 未找到通往 " + targetCropId + " 的可用突变路径",
                            "CropsNH: No available mutation path to " + targetCropId);
                    return;
                }
                stepTarget = targetCropId;
                currentStageLabel = RtsI18n.zhEn(
                        "等待目标 " + targetCropId + " 成熟收获",
                        "Waiting for target " + targetCropId + " to mature");
            }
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

        // 扫描只返回已有架子。把田内缺失的杂交位也交给规划器，沿用相邻亲本成熟检查。
        if (zoneLayout != null) {
            for (BlockPos3 pos : zoneLayout.crossCropPositions) {
                if (mc.theWorld.isAirBlock(pos.x, pos.y, pos.z)
                        && !PassiveBlacklistStore.get().isBlacklisted(pos)
                        && !PassiveBlacklistStore.get().isBlacklisted(pos.offset(0, -1, 0))) {
                    plots.add(new CropsNhPlanner.CropPlotState(pos, null, 1, 1, 1, false, false, false));
                }
            }
        }
        CropsNhPlanner.FarmAction act = CropsNhPlanner.computeNextAction(
                mode, plots, stepTarget, stepParents, targetGrowth, targetGain, maxResistance,
                bestHeldStatScore, targetInInventory, plantableSeedsNow, lockedParity,
                zoneLayout != null ? zoneLayout.parentCropPositions : null,
                zoneLayout != null ? zoneLayout.crossCropPositions : null,
                feet);
        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE && stepParents.isEmpty()
                && act.type != CropsNhPlanner.ActionType.REMOVE_WEED) {
            act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.WAIT_GROWTH,null,stepTarget,"等待目标成熟取种");
        }
        // 共享亲本只有一株时先在原田扩种，等其他田拿走预留份额后再继续铺满。
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
            for (CropsNhPlanner.CropPlotState p : plots) {
                if (p.weed || p.isEmpty() || !p.mature) continue;
                int count = reserved.getOrDefault(CropsNhPlanner.normalizeId(p.cropId),0);
                if (count > 0 && CropSeedBank.held(mc,p.cropId) < count) {
                    act = new CropsNhPlanner.FarmAction(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION,
                            p.pos,p.cropId,"为其他田补种 " + p.cropId);
                    break;
                }
            }
        }
        // 手上只剩保种袋时，从成熟亲本补种，避免只剩一株无法自交。
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
            List<String> roles = mode == CropsNhPlanner.Mode.STAT_LEVEL ? Collections.singletonList(targetCropId) : stepParents;
            Map<BlockPos3,String> required = CropsNhPlanner.assignParentRoles(zoneLayout.parentCropPositions,zoneLayout.crossCropPositions,roles);
            for (CropsNhPlanner.CropPlotState empty : plots) {
                String need = required.get(empty.pos);
                if (need == null || !empty.isEmpty() || containsNormalized(plantableSeedsNow,need)) continue;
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
                    ? CropBreeding.meets(p.growth,p.gain,p.resistance,targetGrowth,targetGain,maxResistance)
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
                if (!p.pos.equals(act.targetPos) || !CropSeedBank.lastPlant(mc,plots,p)) continue;
                if (!p.mature || p.sick) {
                    statusText = "保留最后一株 " + p.cropId + (p.sick ? "，需治疗剂" : "，等待成熟取种");
                    if (tryMaintainHighTierNutrientsOrCureSick(mc,plots,p.cropId,lockedParity,plantableSeedsNow,act)) return;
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
                if (!tryMaintainHighTierNutrientsOrCureSick(mc,plots,backup.cropId,lockedParity,plantableSeedsNow,act)) yieldField = true;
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
        statusText = currentStageLabel.isEmpty() ? act.detail : ("[" + currentStageLabel + "] " + act.detail);

        if (act.type == CropsNhPlanner.ActionType.GOAL_COMPLETED) {
            completed = true;
            mode = CropsNhPlanner.Mode.IDLE;
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            return;
        }
        // 高阶（Tier >= 4）CropsNH 自动施肥与病株救治机制：
        // 在 CropsNH 2.0.140 中，6 阶及以上作物（如铁蕨 Ferrofern、玛玉灵花 Malaxia）在普通群系若 fertilizerStorage == 0，
        // 会在第 1 tick 出现 calcGrowthRate()==0 并感染生病（isSick=true）！因此在插双层杂交架前预先给空杂交位施肥，
        // 并及时清理生病亲本/子代，可维持环境分 envScore >= 85 并阻断病害传染！
        boolean placeBase = act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS && act.targetPos != null
                && mc.theWorld.isAirBlock(act.targetPos.x, act.targetPos.y, act.targetPos.z);
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH
                || (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS && !placeBase)) {
            if (tryMaintainHighTierNutrientsOrCureSick(mc, plots, stepTarget, lockedParity, plantableSeedsNow, act)) {
                return;
            }
            if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
                yieldField = true;
                return;
            }
        }
        if (act.targetPos == null) {
            return;
        }

        // 在播种亲本或放置双层杂交架前，实时双重校验 y - 1 土壤层与 y - 2 底块层！
        // 当推进突变阶段或切换至 STAT_LEVEL 属性升级时，自动改造土壤/底块不匹配的地块！
        if (activeZone != null && act.type == CropsNhPlanner.ActionType.PLANT_PARENT_SEED
                && act.cropHint != null && !act.cropHint.isEmpty()) {
            net.minecraft.block.Block soilBlk = mc.theWorld.getBlock(act.targetPos.x, act.targetPos.y - 1, act.targetPos.z);
            int soilMeta = mc.theWorld.getBlockMetadata(act.targetPos.x, act.targetPos.y - 1, act.targetPos.z);
            net.minecraft.block.Block underBlk = mc.theWorld.getBlock(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            int underMeta = mc.theWorld.getBlockMetadata(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            TileEntity underTe = mc.theWorld.getTileEntity(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            boolean soilOk = CropsNhRegistryBridge.isSoilBlockValidForCrop(act.cropHint, soilBlk, soilMeta);
            boolean subOk = CropsNhRegistryBridge.isSubSoilValidForCrop(act.cropHint, underBlk, underMeta, underTe);
            if (!soilOk || !subOk) {
                List<String> nextParents = (mode == CropsNhPlanner.Mode.AUTO_MUTATE && !stepParents.isEmpty())
                        ? stepParents : Collections.singletonList(stepTarget);
                CropsNhRegistryBridge.CrossSlotSnipePlan stageSnipe = (activeEdgeNow != null)
                        ? CropsNhRegistryBridge.computeOptimalCrossSlotPlan(
                                activeEdgeNow.outputCrop, activeEdgeNow.parents,
                                activeEdgeNow.poolMutation, activeEdgeNow.poolName,
                                stockNow)
                        : null;
                GtnhRtsMod.LOG.info("[CropsNH] Two-layer mismatch under {} for {} (y-1 ok={}, y-2 ok={}), auto-converting!",
                        act.targetPos, act.cropHint, soilOk, subOk);
                activeBuilder = new CropsFarmBuilderAction(activeZone, nextParents, stepTarget, stageSnipe);
                statusText = RtsI18n.zhEn(
                        "正在自动适配双层土壤(y-1/y-2)以种植 " + act.cropHint,
                        "Auto-adapting dual-layer soil (y-1/y-2) for " + act.cropHint);
                return;
            }
        }
        if (activeZone != null && act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS
                && stepTarget != null && !stepTarget.isEmpty()) {
            net.minecraft.block.Block soilBlk = mc.theWorld.getBlock(act.targetPos.x, act.targetPos.y - 1, act.targetPos.z);
            int soilMeta = mc.theWorld.getBlockMetadata(act.targetPos.x, act.targetPos.y - 1, act.targetPos.z);
            net.minecraft.block.Block underBlk = mc.theWorld.getBlock(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            int underMeta = mc.theWorld.getBlockMetadata(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            TileEntity underTe = mc.theWorld.getTileEntity(act.targetPos.x, act.targetPos.y - 2, act.targetPos.z);
            boolean soilOk = CropsNhRegistryBridge.isSoilBlockValidForCrop(stepTarget, soilBlk, soilMeta);
            boolean subOk = CropsNhRegistryBridge.isSubSoilValidForMutation(stepTarget, stepParents, underBlk, underMeta, underTe);
            if (!soilOk || !subOk) {
                List<String> nextParents = (mode == CropsNhPlanner.Mode.AUTO_MUTATE && !stepParents.isEmpty())
                        ? stepParents : Collections.singletonList(stepTarget);
                CropsNhRegistryBridge.CrossSlotSnipePlan stageSnipe = (activeEdgeNow != null)
                        ? CropsNhRegistryBridge.computeOptimalCrossSlotPlan(
                                activeEdgeNow.outputCrop, activeEdgeNow.parents,
                                activeEdgeNow.poolMutation, activeEdgeNow.poolName,
                                stockNow)
                        : null;
                GtnhRtsMod.LOG.info("[CropsNH] Cross-slot two-layer mismatch @{} for {} (y-1 ok={}, y-2 ok={}), auto-converting!",
                        act.targetPos, stepTarget, soilOk, subOk);
                activeBuilder = new CropsFarmBuilderAction(activeZone, nextParents, stepTarget, stageSnipe);
                statusText = RtsI18n.zhEn(
                        "正在自动适配杂交位双层方块(y-1/y-2)以锁土培育 " + stepTarget,
                        "Auto-adapting cross-slot dual-layer soil (y-1/y-2) to snipe " + stepTarget);
                return;
            }
        }
        // 检查是否需要前往基地仓储补充物资！
        if (act.type == CropsNhPlanner.ActionType.PLANT_PARENT_SEED
                && findBestSeedHotbarOrBackpackSlot(mc, act.cropHint, false) < 0) {
            if (tryStartSeedRestock(mc, act.cropHint)) {
                return;
            }
            yieldField = true;
            statusText = RtsI18n.zhEn(
                    "缺少亲本种子: " + act.cropHint + "（背包与储物均未找到）",
                    "Missing parent seed: " + act.cropHint + " (not found in inventory or storage)");
            return;
        }
        if (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS
                && findCropStickSlot(mc, false) < 0) {
            if (tryStartCropStickRestock(mc)) {
                return;
            }
            statusText = RtsI18n.zhEn(
                    "缺少作物架（无法放置双层杂交架）",
                    "Missing Crop Sticks (cannot place double cross-sticks)");
            return;
        }

        // 优先检查真实视线可达性；仅当 aim != null 时才取消导航系统移动（彻底消除 distSq <= 14.0 时的原地僵直！）
        BlockPos3 clickPos = placeBase ? act.targetPos.offset(0, -1, 0) : act.targetPos;
        InputOverrideHandler.AimHit aim = placeBase
                ? InputOverrideHandler.findReachableBlockSideHit(mc, clickPos, net.minecraftforge.common.util.ForgeDirection.UP, false)
                : InputOverrideHandler.findReachableBlockHit(mc, clickPos);
        if (aim == null) {
            if (act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS)
                statusText = "寻找能点到杂交位的站位 @" + act.targetPos;
            pathToReachablePlotStand(mc, clickPos, placeBase);
            return;
        }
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
                // 在 CropsNH 2.0.140 中：手持园艺铲点击一次即可在不拆架的情况下除草；
                // 若无铲子，则打掉带杂草的作物架并在原位重新插上一根新作物架。
                int spadeSlot = findSpadeHotbarSlot(mc, true);
                if (spadeSlot == -2) {
                    actionCooldown = 3;
                    break;
                }
                if (spadeSlot >= 0) {
                    mc.thePlayer.inventory.currentItem = spadeSlot;
                    mc.playerController.updateController();
                    input.setLookTarget(aim.rotation, false);
                    input.rightClickBlockNow(mc, aim);
                } else {
                    syncLookAndClickBlock(mc, input, aim, true);
                }
                recentTileActionMs.put(act.targetPos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Eradicated weed @{}", act.targetPos);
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
                // 在收获珍贵的种子袋前，确保背包至少留有 2 个空闲槽位！
                if (isTargetSeedHarvest && countEmptyMainSlots(mc) < 2) {
                    if (!tryStartOverflowDeposit(mc)) {
                        statusText = "请为收种腾出两个背包空格";
                        yieldField = true;
                    }
                    break;
                }
                if (isTargetSeedHarvest) {
                    // CropsNH 2.0.140 关键机制：手持 ItemSpadeNH（强化园艺铲/石质园艺铲）【右键点击】作物
                    // 会在【不摧毁珍贵新突变植株】的前提下触发 addSeedDrop() 种子掉落检定（仅将生长阶段重置为 0，
                    // 使其继续重新长熟并反复产出种子袋直至成功拾取！）；而【左键敲碎】植株
                    // 在 Re=1 时有高达约 96.8% 的概率颗粒无收（0 种子掉落）且直接毁掉独苗！
                    int spadeSlot = findSpadeHotbarSlot(mc, true);
                    if (spadeSlot == -2) {
                        actionCooldown = 3;
                        break;
                    }
                    if (spadeSlot >= 0) {
                        mc.thePlayer.inventory.currentItem = spadeSlot;
                        mc.playerController.updateController();
                        input.setLookTarget(aim.rotation, false);
                        input.rightClickBlockNow(mc, aim);
                    } else {
                        // 四级安全收获守卫：若玩家身上完全没有园艺铲，优先尝试去基地仓储补一把！
                        if (tryStartSpadeRestock(mc)) {
                            actionCooldown = 4;
                            break;
                        }
                        statusText = "留种需要园艺铲，已保护 " + act.cropHint;
                        yieldField = true;
                        return;
                    }
                } else {
                    // CropsNH 2.0.140 关键机制：ItemSpadeNH 的 BLOCKS_AFFECTED 列表包含 BlockCropSticks！
                    // 手持园艺铲或斧头时执行【左键点击】会瞬间连同作物架方块本体一起敲碎！
                    // 因此必须先切到空手或非工具槽位再左键，使 onLeftClick 仅拔除杂交劣种而完好保留作物架！
                    selectSafeCropClearHotbarSlot(mc);
                    syncLookAndClickBlock(mc, input, aim, false);
                }
                recentTileActionMs.put(act.targetPos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Executed {} @{} ({})", act.type, act.targetPos, act.detail);
                // 每次收获目标突变植株或高属性升级亲本后，务必横扫拾取附近掉落的种子袋！
                if (isTargetSeedHarvest || act.type == CropsNhPlanner.ActionType.CLEAR_WRONG_PARENT) {
                    pickupOrigin = act.targetPos;
                    pickupTicks = 36;
                    pickupWalkStarted = false;
                }
                actionCooldown = 6;
                break;
            }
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
                statusText = "等待确认" + (placeBase ? "第一根作物架" : "双层杂交架") + " @" + pos;
                GtnhRtsMod.LOG.info("[CropsNH] Requested stick layer {} @{}, local={}", placeBase ? 1 : 2, pos, accepted);
                break;
            }
            case PLANT_PARENT_SEED: {
                int seedSlot = findBestSeedHotbarOrBackpackSlot(mc, act.cropHint, true);
                if (seedSlot >= 0) {
                    mc.thePlayer.inventory.currentItem = seedSlot;
                    mc.playerController.updateController();
                    input.setLookTarget(aim.rotation, false);
                    input.rightClickBlockNow(mc, aim);
                    GtnhRtsMod.LOG.info("[CropsNH] Planted parent {} @{}", act.cropHint, act.targetPos);
                    actionCooldown = 6;
                }
                break;
            }
            default:
                break;
        }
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

    private Set<String> collectOwnedAndObtainableCrops(Minecraft mc,
                                                       List<CropsNhPlanner.CropPlotState> plots,
                                                       boolean includeStorage) {
        Set<String> out = new LinkedHashSet<>();
        if (plots != null) {
            for (CropsNhPlanner.CropPlotState p : plots) {
                if (!p.isEmpty() && !p.weed) out.add(p.cropId);
            }
        }
        out.addAll(collectPlayerInventoryCrops(mc));
        if (includeStorage && mc != null && mc.thePlayer != null) {
            Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            out.addAll(CropsNhRegistryBridge.findObtainableCropIdsFromStock(stock));
        }
        return out;
    }

    private boolean tryStartSeedRestock(Minecraft mc, String cropId) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 4000L) return false;
        lastRestockAttemptMs = now;
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sorted = sortStoragesByDistance(snap);
        ItemKey seedKey = CropsFarmBuilderAction.resolveBestAvailableSeedKey(cropId, sorted);
        if (seedKey == null) return false;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sorted) {
            int avail = countMatchingInMap(e.getValue(), seedKey);
            if (avail > 0) {
                int want = Math.min(avail, 8);
                activeRestockFetch = new StorageFetchAction(e.getKey(), Collections.singletonMap(seedKey, want));
                GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking {}x {} for mutation parent '{}' from @{}",
                        want, seedKey.displayName, cropId, e.getKey());
                return true;
            }
        }
        return false;
    }

    private boolean tryStartCropStickRestock(Minecraft mc) {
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

    private boolean tryStartSpadeRestock(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 5000L) return false;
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

    private boolean tryStartFertilizerRestock(Minecraft mc, boolean highPotencyOnly) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 5000L) return false;
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sorted = sortStoragesByDistance(snap);
        BlockPos3 bestPos = null;
        ItemKey bestKey = null;
        int bestPot = 0;
        int bestAvail = 0;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sorted) {
            if (e.getValue() == null) continue;
            for (Map.Entry<ItemKey, Integer> item : e.getValue().entrySet()) {
                if (item.getKey() == null || item.getValue() == null || item.getValue() <= 0) continue;
                ItemStack proto = ItemKeyAdapter.toStack(item.getKey());
                int pot = CropsNhRegistryBridge.getFertilizerPotency(proto);
                int maxCap = CropsNhRegistryBridge.getFertilizerMaxStorage(proto);
                if (pot <= 0) continue;
                if (highPotencyOnly && maxCap < 60) continue;
                if (pot > bestPot) {
                    bestPot = pot;
                    bestPos = e.getKey();
                    bestKey = item.getKey();
                    bestAvail = item.getValue();
                    if (pot >= 100) break;
                }
            }
            if (bestPot >= 100) break;
        }
        if (bestKey != null && bestPos != null) {
            lastRestockAttemptMs = now;
            int want = Math.min(bestAvail, 16);
            activeRestockFetch = new StorageFetchAction(bestPos, Collections.singletonMap(bestKey, want));
            GtnhRtsMod.LOG.info("[CropsNH] Auto-restocking {}x {} (potency={}) for Tier 4+ fertilization from @{}",
                    want, bestKey.displayName, bestPot, bestPos);
            return true;
        }
        return false;
    }

    /**
     * 维持 Tier >= 4 高阶作物及其双层杂交位的养分充足，防止高阶矿石作物（如铁蕨 / 玛玉灵花）
     * 卡在 {@code calcGrowthRate == 0} 或感染生病，并治愈或清理重置已生病的杂交位植株。
     */
    private boolean tryMaintainHighTierNutrientsOrCureSick(Minecraft mc,
                                                           List<CropsNhPlanner.CropPlotState> plots,
                                                           String stepTarget,
                                                           int lockedParity,
                                                           Set<String> plantableSeedsNow,
                                                           CropsNhPlanner.FarmAction plannedAct) {
        long nowMs = System.currentTimeMillis();
        int targetTier = CropsNhRegistryBridge.getCropTier(stepTarget);
        int parentParity = (lockedParity == 0 || lockedParity == 1)
                ? lockedParity
                : CropsNhPlanner.detectParentParity(plots, null);

        // 1. 优先检查生病植株（若持有植物治疗剂 Plant Cure 则直接治愈；否则拔除生病的杂交位子代，
        //    或在备有替换种子时拔除生病亲本，防止 spreadDisease() 反复交叉感染新长出的子代！）
        for (CropsNhPlanner.CropPlotState p : plots) {
            if (!p.sick || p.isEmpty() || p.weed) continue;
            Long lastAct = recentTileActionMs.get(p.pos);
            if (lastAct != null && (nowMs - lastAct) < 2000L) continue;
            boolean isCross = (((p.pos.x + p.pos.z) & 1) != parentParity);
            int cureSlot = findPlantCureHotbarSlot(mc, true);
            if (cureSlot == -2) {
                actionCooldown = 3;
                return true;
            }
            if (cureSlot >= 0) {
                if (!walkCloseForPlotAction(mc, p.pos)) return true;
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p.pos);
                if (aim == null) return false;
                mc.thePlayer.inventory.currentItem = cureSlot;
                mc.playerController.updateController();
                NavigationEngine.get().input().setLookTarget(aim.rotation, false);
                NavigationEngine.get().input().rightClickBlockNow(mc, aim);
                recentTileActionMs.put(p.pos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Cured sick crop {} @{}", p.cropId, p.pos);
                actionCooldown = 10;
                return true;
            }
            if ((isCross || containsNormalized(plantableSeedsNow, p.cropId))
                    && !CropSeedBank.lastPlant(mc, plots, p)) {
                if (!walkCloseForPlotAction(mc, p.pos)) return true;
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p.pos);
                if (aim == null) return false;
                selectSafeCropClearHotbarSlot(mc);
                syncLookAndClickBlock(mc, NavigationEngine.get().input(), aim, false);
                recentTileActionMs.put(p.pos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Cleared sick {} {} @{} to prevent disease spread",
                        isCross ? "cross-slot" : "parent", p.cropId, p.pos);
                actionCooldown = 10;
                return true;
            }
        }

        // 2. 检查当前随身携带的最高效肥料；若在 Tier>=5 农田中只带了低上限骨粉（上限=30），
        //    则从仓储提取真正的 CropsNH 化肥或林业堆肥（上限=100），确保 6 阶以上作物绝不缺肥生病！
        int fertSlot = findFertilizerHotbarSlot(mc, false);
        int heldMaxCap = (fertSlot >= 0)
                ? CropsNhRegistryBridge.getFertilizerMaxStorage(mc.thePlayer.inventory.mainInventory[fertSlot])
                : 0;
        if (targetTier >= 5 && heldMaxCap < 60 && tryStartFertilizerRestock(mc, true)) {
            return true;
        }
        int targetThreshold = heldMaxCap >= 60 ? 35 : Math.max(10, heldMaxCap - 10);

        CropsNhPlanner.CropPlotState needFert = null;
        for (CropsNhPlanner.CropPlotState p : plots) {
            if (p.weed || p.fertilizerStorage >= targetThreshold) continue;
            Long lastF = recentFertilizeMs.get(p.pos);
            if (lastF != null && (nowMs - lastF) < 2000L) continue;
            boolean highTierGrowing = !p.isEmpty() && !p.mature && CropsNhRegistryBridge.getCropTier(p.cropId) >= 4;
            // 预先为活跃的双层杂交位以及即将执行 PLACE_CROSS_STICKS 的那唯一一个空杂交位精准施肥
            // （在亲本尚未成熟前绝不在闲置空角落浪费化肥！）
            boolean aboutToCross = plannedAct != null
                    && plannedAct.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS
                    && p.pos.equals(plannedAct.targetPos);
            boolean highTierCrossReady = p.isEmpty() && targetTier >= 4 && (p.crossCrop || aboutToCross);
            if (highTierGrowing || highTierCrossReady) {
                needFert = p;
                break;
            }
        }
        if (needFert == null) return false;

        int hotbarFert = findFertilizerHotbarSlot(mc, true);
        if (hotbarFert == -2) {
            actionCooldown = 3;
            return true;
        }
        if (hotbarFert < 0) {
            return tryStartFertilizerRestock(mc, false);
        }
        if (!walkCloseForPlotAction(mc, needFert.pos)) return true;
        InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, needFert.pos);
        if (aim == null) return false;
        mc.thePlayer.inventory.currentItem = hotbarFert;
        mc.playerController.updateController();
        NavigationEngine.get().input().setLookTarget(aim.rotation, false);
        NavigationEngine.get().input().rightClickBlockNow(mc, aim);
        recentFertilizeMs.put(needFert.pos, nowMs);
        statusText = RtsI18n.zhEn("为高阶作物施肥保持生长营养 @", "Fertilizing high-tier crop @") + needFert.pos;
        GtnhRtsMod.LOG.info("[CropsNH] Fertilized {} @{} (fertStorage was {}, cap={})",
                needFert.isEmpty() ? ("CROSS->" + stepTarget) : needFert.cropId, needFert.pos, needFert.fertilizerStorage, heldMaxCap);
        actionCooldown = 6;
        return true;
    }

    private static boolean walkCloseForPlotAction(Minecraft mc, BlockPos3 targetPos) {
        InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
        if (aim != null) {
            NavigationEngine.get().cancel();
            return true;
        }
        pathToReachablePlotStand(mc, targetPos, false);
        return false;
    }

    private static void pathToReachablePlotStand(Minecraft mc, BlockPos3 targetPos, boolean soilTop) {
        if (NavigationEngine.get().isBusy()) return;
        BlockPos3 losStand = InputOverrideHandler.findBestLineOfSightStandPosForSide(mc, targetPos,
                soilTop ? net.minecraftforge.common.util.ForgeDirection.UP : null, false, true);
        Goal goal = (losStand != null)
                ? Goals.block(losStand)
                : Goals.near(targetPos.x, targetPos.y, targetPos.z, 1);
        NavigationEngine.get().setGoalAndPath(goal, false, false);
    }

    private static void syncLookAndClickBlock(Minecraft mc,
                                              InputOverrideHandler input,
                                              InputOverrideHandler.AimHit aim,
                                              boolean alsoDamageBlock) {
        input.faceInteraction(mc.thePlayer, aim.rotation);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    aim.rotation.yaw, aim.rotation.pitch, mc.thePlayer.onGround));
        }
        input.setLookTarget(aim.rotation, false);
        mc.playerController.clickBlock(aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ, aim.hit.sideHit);
        if (alsoDamageBlock) {
            mc.playerController.onPlayerDamageBlock(aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ, aim.hit.sideHit);
        }
        mc.thePlayer.swingItem();
    }

    /** 在玩家背包中查找肥效最高的 CropsNH 肥料（cropsnh:fertilizer 100 > 林业堆肥 50/25 > 骨粉 5）。 */
    private static int findFertilizerHotbarSlot(Minecraft mc, boolean swapToHotbar) {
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
        if (bestSlot < 0) return -1;
        if (bestSlot < 9) return bestSlot;
        if (swapToHotbar) {
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, bestSlot, 4);
            return -2;
        }
        return bestSlot;
    }

    private static int findPlantCureHotbarSlot(Minecraft mc, boolean swapToHotbar) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (CropsNhRegistryBridge.isPlantCure(inv[i])) return i;
        }
        if (swapToHotbar) {
            for (int i = 9; i < 36; i++) {
                if (CropsNhRegistryBridge.isPlantCure(inv[i])) {
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 4);
                    return -2;
                }
            }
        }
        return -1;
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

    private ItemKey pickAvailableSubSoil(Minecraft mc, List<ItemKey> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        for (ItemKey cand : candidates) {
            if (countMatchingInMap(stock, cand) > 0) return cand;
        }
        return null; // 仅当玩家实际拥有至少一种合法底块方块时，才自动为区域分配底块！
    }

    private int findBestHeldStatScore(Minecraft mc, String cropId) {
        if (mc == null || mc.thePlayer == null || cropId == null || cropId.isEmpty()) return Integer.MIN_VALUE;
        int best = Integer.MIN_VALUE;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (!CropsFarmBuilderAction.isSeedForCrop(st, cropId.toLowerCase(Locale.ROOT))) continue;
            int[] stats = CropsNhRegistryBridge.readSeedStatsFromStack(st);
            int sc = CropsNhPlanner.statScore(stats[0], stats[1], stats[2], targetGrowth, targetGain, maxResistance);
            if (sc > best) best = sc;
        }
        return best;
    }

    /** 在玩家背包中查找三维属性分（statScore）最高的匹配种子（可按需交换至快捷栏）。 */
    private int findBestSeedHotbarOrBackpackSlot(Minecraft mc, String cropId, boolean swapToHotbar) {
        if (cropId == null || cropId.isEmpty()) return -1;
        String lower = cropId.toLowerCase(Locale.ROOT);
        int bestSlot = -1;
        int bestScore = Integer.MIN_VALUE;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            ItemStack st = inv[i];
            if (!CropsFarmBuilderAction.isSeedForCrop(st, lower)) continue;
            int[] stats = CropsNhRegistryBridge.readSeedStatsFromStack(st);
            int sc = CropsNhPlanner.statScore(stats[0], stats[1], stats[2], targetGrowth, targetGain, maxResistance);
            // 属性相同时微幅优先 CropsNH 种子袋而非替代种子，且优先已在快捷栏中的物品
            if (st.hasTagCompound()) sc += 2;
            if (i < 9) sc += 1;
            if (sc > bestScore) {
                bestScore = sc;
                bestSlot = i;
            }
        }
        if (bestSlot < 0) return -1;
        if (bestSlot >= 9) {
            if (swapToHotbar) {
                HeadlessContainerHelper.swapMainInventoryToHotbar(mc, bestSlot, 6);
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

    /** 若园艺铲已在快捷栏则返回槽位 0..8（严格优先强化园艺铲！）；若刚完成背包交换则返回 -2；若无铲则返回 -1。 */
    private static int findSpadeHotbarSlot(Minecraft mc, boolean swapToHotbar) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        // 第 1 轮扫描：强化园艺铲（Re>=10 时 100% 必掉种子，低 Re 时种子掉率提升至 3 倍！）
        for (int i = 0; i < 9; i++) {
            if (CropsNhRegistryBridge.isReinforcedSpade(inv[i])) return i;
        }
        if (swapToHotbar) {
            for (int i = 9; i < 36; i++) {
                if (CropsNhRegistryBridge.isReinforcedSpade(inv[i])) {
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 5);
                    return -2;
                }
            }
        }
        // 第 2 轮扫描：普通 CropsNH 石质园艺铲
        for (int i = 0; i < 9; i++) {
            if (CropsNhRegistryBridge.isSpade(inv[i])) return i;
        }
        if (swapToHotbar) {
            for (int i = 9; i < 36; i++) {
                if (CropsNhRegistryBridge.isSpade(inv[i])) {
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 5);
                    return -2;
                }
            }
        }
        return -1;
    }

    /**
     * 在左键拔除 CropsNH 作物架上的杂种前，将快捷栏切换至非园艺铲且非斧头/破木工具的槽位，
     * 确保 {@code TileEntityCropSticks.onLeftClick} 仅拔掉不需要的植株而完好保留作物架！
     */
    private static void selectSafeCropClearHotbarSlot(Minecraft mc) {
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

    private static boolean isCropStickBreaker(ItemStack st) {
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
                if (ProductionLineStore.get().isBlockedFromPublicDeposit(e.getKey())) continue;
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
                    || CropsNhRegistryBridge.isSpade(st)
                    || CropsNhRegistryBridge.isFertilizer(st)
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
