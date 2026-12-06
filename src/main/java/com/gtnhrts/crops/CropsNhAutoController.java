package com.gtnhrts.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.execution.actions.IExecutionStep;
import com.gtnhrts.execution.actions.StorageDepositAction;
import com.gtnhrts.execution.actions.StorageFetchAction;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
 * Live GTNH 2.9.0 CropsNH Auto-Farm-Building, Multi-Step Auto-Mutation, Auto-Crossbreeding &amp; Stat-Leveling Controller.
 *
 * <p>100% pure-client: reads live {@code ICropStickTile}, {@code CropRegistry}, and {@code MutationRegistry}
 * (both 2/3/4-parent deterministic mutations AND {@code IMutationPool}s) via {@link CropsNhRegistryBridge}.
 * Handles the entire lifecycle automatically inside the player's designated {@link CropsFarmZone}:
 * <ol>
 *   <li>Computes the shortest multi-step mutation chain from owned/obtainable seeds to {@code targetCrop};</li>
 *   <li>Builds the farm inside the designated zone (auto-fetching/crafting materials &amp; Step-0 parents,
 *       auto-placing required under-soil blocks, anti-trample hoeing, graph-colored parent planting);</li>
 *   <li>Monitors breeding, eradicates weeds safely, gates double cross-sticks on breedable parents,
 *       harvests target mutations &amp; walks over to collect dropped Seed Bags;</li>
 *   <li>Automatically advances multi-step mutation stages (fetching next-stage seeds from base storage,
 *       clearing old parents, replanting next-stage graph-colored parents) until {@code targetCrop} is obtained;</li>
 *   <li>Optionally transitions automatically into safe stat-leveling (up to Gr21/Ga31/Re0) replacing weakest parents
 *       with harvested higher-stat Seed Bags.</li>
 * </ol>
 * </p>
 */
public final class CropsNhAutoController {
    private static final CropsNhAutoController INSTANCE = new CropsNhAutoController();

    /** UI-friendly preview summary of a planned multi-step mutation route + two-layer cross-slot sniping plan. */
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
    private final Map<BlockPos3, Long> recentCrossStickClickMs = new java.util.HashMap<>();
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

    private CropsNhAutoController() {}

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
        return mode != CropsNhPlanner.Mode.IDLE || activeBuilder != null || activeRestockFetch != null || activeDeposit != null;
    }

    public boolean isBuildingFarm() {
        return activeBuilder != null;
    }

    public CropsFarmZone getActiveZone() {
        return activeZone;
    }

    public CropsNhPlanner.Mode getMode() {
        return mode;
    }

    public List<CropsNhPlanner.CropMutationEdge> getActiveMutationChain() {
        return activeMutationChain;
    }

    public String getCurrentStageLabel() {
        return currentStageLabel;
    }

    public boolean isAlsoStatLevelAfter() {
        return alsoStatLevelAfter;
    }

    public String getStatusText() {
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn("未启动", "Not started");
        if ("__STOPPED__".equals(statusText)) return RtsI18n.zhEn("已停止", "Stopped");
        return statusText;
    }

    /** Immutable client-thread snapshot of world plots + owned crops + available stock for off-thread preview planning. */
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
     * Captures the live client-world plot &amp; inventory snapshot strictly on the Minecraft client thread (&lt;0.2ms)
     * so the heavy BFS/soil-snipe planning in {@link #computePreviewFromSnapshot(PreviewInputs)} can safely run off-thread.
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
     * Pure read-only mutation-chain + dual-layer cross-slot snipe planner operating solely on immutable
     * {@link PreviewInputs} and cached read-only {@link CropsNhRegistryBridge} registries (zero MC World/GL access).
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
        // Filter out owned crops whose required y-1 soil or y-2 sub-soil is missing from stock (e.g. Shimmerleaf without Quicksilver Block!)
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
            com.gtnhrts.core.ClientWarmupManager.logPerf("crops_preview_plan", elapsedMs,
                    "target=" + canonical + " chainSteps=" + chain.size());
        }
        if (chain.isEmpty()) {
            return new MutationPlanSummary(canonical, false, false, Collections.emptyList(), owned, subSoils, null,
                    RtsI18n.zhEn(
                            "未找到从当前可用种子到 " + canonical + " 的杂交突变路径（请确认库存中有基础亲本种子）",
                            "No mutation path found from available seeds to " + canonical + " (ensure base parent seeds are in stock)"));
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
     * Pure-client preview of the multi-step mutation chain for {@code targetCrop} given currently owned
     * seeds (planted in {@code optionalZone} + player inventory + base storage/AE2). Ideal for custom UI display!
     */
    public MutationPlanSummary previewMutationPlan(String targetCrop, CropsFarmZone optionalZone) {
        return computePreviewFromSnapshot(capturePreviewInputsOnClientThread(targetCrop, optionalZone));
    }

    public boolean startStatLeveling(String cropId, int maxGr, int maxGa, int maxRe) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!isAvailable() || mc == null || mc.thePlayer == null) return false;
        stop();
        this.farmAnchor = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        this.targetCropId = CropsNhRegistryBridge.resolveCanonicalCropId(cropId);
        this.targetGrowth = Math.max(1, Math.min(23, maxGr));
        this.targetGain = Math.max(1, Math.min(31, maxGa));
        this.maxResistance = Math.max(0, Math.min(31, maxRe));
        this.mode = CropsNhPlanner.Mode.STAT_LEVEL;
        this.statusText = RtsI18n.zhEn("CropsNH 自动提属性: ", "CropsNH Auto Stat-Leveling: ")
                + targetCropId + " -> " + targetGrowth + "/" + targetGain + "/" + maxResistance;
        TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
        return true;
    }

    public boolean startAutoMutation(String targetCrop) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!isAvailable() || mc == null || mc.thePlayer == null) return false;
        stop();
        this.farmAnchor = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        this.targetCropId = CropsNhRegistryBridge.resolveCanonicalCropId(targetCrop);
        this.alsoStatLevelAfter = false;
        this.mode = CropsNhPlanner.Mode.AUTO_MUTATE;
        this.statusText = RtsI18n.zhEn("CropsNH 自动突变培育: ", "CropsNH Auto-Mutation: ") + targetCropId;
        TaskManager.sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + statusText);
        return true;
    }

    /**
     * Public API: Auto-build farm inside player-designated {@code zone}, run full multi-step mutation chain
     * to obtain {@code targetCrop}, and optionally transition seamlessly into stat-leveling!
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

    /** Public API: Auto-build farm inside player-designated {@code zone} and run stat-leveling for {@code cropId}. */
    public boolean startAutoStatLevelInZone(CropsFarmZone zone, String cropId, int maxGr, int maxGa, int maxRe) {
        this.alsoStatLevelAfter = false;
        return startAutoFarmInZone(zone, CropsNhPlanner.Mode.STAT_LEVEL, cropId,
                Collections.singletonList(cropId), maxGr, maxGa, maxRe);
    }

    /**
     * Unified public API for player-designated CropsNH auto-farm building + breeding/mutation handoff ("杂交位置我自己定").
     *
     * <p>When {@code targetMode == AUTO_MUTATE} and {@code parentSeedCropIds} is null/empty, automatically runs
     * multi-step BFS across CropsNH's live deterministic mutations &amp; mutation pools, selects Step-0 parents,
     * and auto-detects required under-soil blocks (e.g. Iron Block for Ferru) if {@code zone.underSoilBlock == null}.</p>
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
            this.activeMutationChain = plan.chain;
            step0Snipe = plan.step0SnipePlan;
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
        this.maxResistance = Math.max(0, Math.min(31, maxRe));
        this.mode = resolvedMode;

        if (skipBuilderForLiveStatLevel) {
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
        Minecraft mc = Minecraft.getMinecraft();
        boolean wasActive = isActive();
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
        recentCrossStickClickMs.clear();
        recentFertilizeMs.clear();
        recentTileActionMs.clear();
        mode = CropsNhPlanner.Mode.IDLE;
        statusText = "__STOPPED__";
        if (wasActive) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    public void tick(Minecraft mc) {
        if ((mode == CropsNhPlanner.Mode.IDLE && activeBuilder == null && activeRestockFetch == null && activeDeposit == null)
                || mc == null || mc.thePlayer == null || mc.theWorld == null) return;

        // Phase A: Full 20-TPS auto-farm construction inside player-designated CropsFarmZone
        if (activeBuilder != null) {
            IExecutionStep.Status bst = activeBuilder.tick(mc);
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

        // Phase B0: Full 20-TPS automatic inventory offloading when backpack is full before harvesting/restocking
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

        // Phase B: Full 20-TPS automatic restocking (next-stage mutation parent seeds or spare Crop Sticks)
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

        // Phase C: Anti-trample dropped Seed Bag pickup after harvesting a mutation or parent!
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
            if (drops.isEmpty()) {
                BaritoneEngine.get().cancel();
                pickupTicks = 0;
                pickupOrigin = null;
                pickupWalkStarted = false;
            } else if (!pickupWalkStarted || !BaritoneEngine.get().isBusy()) {
                pickupWalkStarted = true;
                EntityItem targetDrop = null;
                double bestSeedDist = Double.MAX_VALUE;
                double bestAnyDist = Double.MAX_VALUE;
                EntityItem fallbackDrop = null;
                // Prefer walking directly to the closest live CropsNH seed bag drop first!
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
                com.gtnhrts.baritone.api.Goal goal = (dropGround != net.minecraft.init.Blocks.farmland)
                        ? Goals.block(dp)
                        : Goals.near(dp.x, dp.y, dp.z, 1);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (!goal.isInGoal(feet.x, feet.y, feet.z)) {
                    BaritoneEngine.get().setGoalAndPath(goal, false, false);
                }
            }
            return;
        }

        tickCounter++;
        if (actionCooldown > 0) {
            actionCooldown--;
            return;
        }
        if (tickCounter % 6 != 0) return;

        List<CropsNhPlanner.CropPlotState> plots = (activeZone != null)
                ? scanFarmPlotsInZone(mc.theWorld, activeZone)
                : scanFarmPlots(mc.theWorld, farmAnchor, 10);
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

        // Check player's live inventory for owned seed crops & best stat score
        Set<String> invCrops = collectPlayerInventoryCrops(mc);
        boolean targetInInventory = containsNormalized(invCrops, targetCropId);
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
            GtnhRtsMod.LOG.info("[CropsNH] AUTO_MUTATE GOAL COMPLETED: {} in player inventory!", targetCropId);
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            mode = CropsNhPlanner.Mode.IDLE;
            return;
        }

        // Compute stockNow + plantableSeedsNow ONCE per 6-tick evaluation cycle!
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
        if (mode == CropsNhPlanner.Mode.AUTO_MUTATE) {
            // Compute live multi-step mutation chain across BOTH deterministic mutations & mutation pools!
            // CRITICAL: Only count crops in player inventory, base storage, and PARENT slots as "owned" —
            // NEVER count an immature offspring still growing on a CROSS-SLOT as owned, so we protect it until
            // mature, harvest its Seed Bag, and pick it up BEFORE advancing to the next mutation stage!
            int parentParity = (lockedParity >= 0) ? lockedParity : CropsNhPlanner.detectParentParity(plots, null);
            Set<String> ownedForChain = new LinkedHashSet<>(plantableSeedsNow);
            for (CropsNhPlanner.CropPlotState p : plots) {
                if (!p.isEmpty() && !p.weed && (((p.pos.x + p.pos.z) & 1) == parentParity)) {
                    ownedForChain.add(p.cropId);
                }
            }

            List<CropsNhPlanner.CropMutationEdge> dets = CropsNhRegistryBridge.loadDeterministicMutations();
            List<CropsNhPlanner.MutationPoolDef> pools = CropsNhRegistryBridge.loadMutationPools();
            Set<String> growableForChain = new LinkedHashSet<>();
            for (String c : ownedForChain) {
                if (CropsNhRegistryBridge.canGrowCropWithStock(c, stockNow)) {
                    growableForChain.add(c);
                }
            }
            CropsNhPlanner.PoolPairSelector pairSel = (outCrop, pool, knownMembers, detList) ->
                    CropsNhRegistryBridge.chooseBestPoolParents(outCrop, pool, knownMembers, detList, stockNow);
            List<CropsNhPlanner.CropMutationEdge> chain = CropsNhPlanner.planMutationChain(
                    growableForChain, targetCropId, dets, pools, pairSel,
                    c -> CropsNhRegistryBridge.canGrowCropWithStock(c, stockNow));
            this.activeMutationChain = chain;

            if (!chain.isEmpty()) {
                activeEdgeNow = chain.get(0);
                stepTarget = activeEdgeNow.outputCrop;
                stepParents = activeEdgeNow.parents;
                currentStageLabel = RtsI18n.zhEn(
                        "当前阶段: " + activeEdgeNow + " (余" + chain.size() + "步)",
                        "Current stage: " + activeEdgeNow + " (" + chain.size() + " left)");
            } else {
                // Target might already be growing on a cross-slot or planted on a parent slot awaiting harvest!
                boolean growingOnPlot = false;
                for (CropsNhPlanner.CropPlotState p : plots) {
                    if (!p.isEmpty() && CropsNhPlanner.cropIdMatches(p.cropId, targetCropId)) {
                        growingOnPlot = true;
                        break;
                    }
                }
                if (!growingOnPlot) {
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
        CropsNhPlanner.FarmAction act = CropsNhPlanner.computeNextAction(
                mode, plots, stepTarget, stepParents, targetGrowth, targetGain, maxResistance,
                bestHeldStatScore, targetInInventory, plantableSeedsNow, lockedParity,
                zoneLayout != null ? zoneLayout.parentCropPositions : null,
                zoneLayout != null ? zoneLayout.crossCropPositions : null,
                feet);
        statusText = currentStageLabel.isEmpty() ? act.detail : ("[" + currentStageLabel + "] " + act.detail);

        if (act.type == CropsNhPlanner.ActionType.GOAL_COMPLETED) {
            mode = CropsNhPlanner.Mode.IDLE;
            TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
            return;
        }
        // High-tier (Tier >= 4) CropsNH auto-fertilization & sick-crop recovery:
        // In CropsNH 2.0.140, Tier 6+ crops (e.g. Ferrofern, Malaxia) get calcGrowthRate()==0 and catch isSick=true
        // on Tick 1 in plain biomes unless fertilizerStorage > 0! Pre-fertilizing empty cross-slots BEFORE placing
        // double cross-sticks & clearing sick parents/offspring keeps envScore >= 85 and prevents disease spread!
        if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH
                || act.type == CropsNhPlanner.ActionType.PLACE_CROSS_STICKS) {
            if (tryMaintainHighTierNutrientsOrCureSick(mc, plots, stepTarget, lockedParity, plantableSeedsNow, act)) {
                return;
            }
            if (act.type == CropsNhPlanner.ActionType.WAIT_GROWTH) {
                return;
            }
        }
        if (act.targetPos == null) {
            return;
        }

        // TWO-LAYER (y - 1 Soil AND y - 2 Sub-Soil) live verification before planting a parent OR placing cross-sticks!
        // Automatically converts mismatched tiles when advancing mutation stages or transitioning into STAT_LEVEL!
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
        // Check if we need to restock from base storage!
        if (act.type == CropsNhPlanner.ActionType.PLANT_PARENT_SEED
                && findBestSeedHotbarOrBackpackSlot(mc, act.cropHint, false) < 0) {
            if (tryStartSeedRestock(mc, act.cropHint)) {
                return;
            }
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

        // Check genuine line-of-sight reach FIRST; only cancel Baritone when aim != null (eliminating distSq <= 14.0 freeze!)
        InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, act.targetPos);
        if (aim == null) {
            pathToReachablePlotStand(mc, act.targetPos, feet);
            return;
        }
        BaritoneEngine.get().cancel();
        InputOverrideHandler input = BaritoneEngine.get().input();

        switch (act.type) {
            case REMOVE_WEED: {
                long nowMs = System.currentTimeMillis();
                Long lastAct = recentTileActionMs.get(act.targetPos);
                if (lastAct != null && (nowMs - lastAct) < 1500L) {
                    actionCooldown = 6;
                    break;
                }
                // In CropsNH 2.0.140: holding a Spade clears weeds in 1 click keeping sticks;
                // otherwise breaking the stick removes the weed and we place a fresh stick back.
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
                // Ensure backpack has >= 2 free slots before harvesting valuable Seed Bags!
                if (isTargetSeedHarvest && countEmptyMainSlots(mc) < 2 && tryStartOverflowDeposit(mc)) {
                    break;
                }
                if (isTargetSeedHarvest) {
                    // CRITICAL CropsNH 2.0.140 mechanic: RIGHT-CLICK with ItemSpadeNH (Reinforced/Stone Spade)
                    // rolls addSeedDrop() WITHOUT destroying the precious newly mutated crop (resets growth to 0
                    // so it regrows and keeps rolling Seed Bags until we pick one up!), whereas left-clicking
                    // destroys the crop with ~96.8% chance of 0 seeds at Re=1!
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
                        // 4-Tier Safe Harvest Guard: if player has NO Spade at all, first try restocking one from storage!
                        if (tryStartSpadeRestock(mc)) {
                            actionCooldown = 4;
                            break;
                        }
                        // Never destroy a lone low-Re newly mutated target crop with bare-hand left-click (~96.8% loss at Re=1)!
                        int livingTargetCopies = 0;
                        int targetRe = 1;
                        for (CropsNhPlanner.CropPlotState p : plots) {
                            if (!p.isEmpty() && !p.weed && CropsNhPlanner.cropIdMatches(p.cropId, act.cropHint)) {
                                livingTargetCopies++;
                                if (p.pos.equals(act.targetPos)) targetRe = p.resistance;
                            }
                        }
                        if (act.type == CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION
                                && livingTargetCopies <= 1 && targetRe < 20) {
                            statusText = RtsI18n.zhEn(
                                    "目标作物 " + act.cropHint + " 已成熟但缺少铲子(普通铲/强化铲)，已保护活体防止左键毁苗！",
                                    "Target crop " + act.cropHint + " is mature but Spade is missing — protecting live crop from left-click loss!");
                            GtnhRtsMod.LOG.warn("[CropsNH] Protecting lone mature {} @{} (Re={}) — no Spade available!",
                                    act.cropHint, act.targetPos, targetRe);
                            actionCooldown = 20;
                            break;
                        }
                        selectSafeCropClearHotbarSlot(mc);
                        syncLookAndClickBlock(mc, input, aim, false);
                    }
                } else {
                    // CRITICAL CropsNH 2.0.140 mechanic: ItemSpadeNH has BlockCropSticks in BLOCKS_AFFECTED!
                    // Left-clicking while holding a Spade or Axe instant-breaks the Crop Stick block itself!
                    // Switch to a bare-hand / non-tool slot so left-click uproots ONLY the crop and keeps the stick!
                    selectSafeCropClearHotbarSlot(mc);
                    syncLookAndClickBlock(mc, input, aim, false);
                }
                recentTileActionMs.put(act.targetPos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Executed {} @{} ({})", act.type, act.targetPos, act.detail);
                // Always sweep nearby dropped Seed Bags after harvesting a target mutation or upgraded parent!
                if (isTargetSeedHarvest || act.type == CropsNhPlanner.ActionType.CLEAR_WRONG_PARENT) {
                    pickupOrigin = act.targetPos;
                    pickupTicks = 36;
                    pickupWalkStarted = false;
                }
                actionCooldown = 6;
                break;
            }
            case PLACE_CROSS_STICKS: {
                // CropsNH TileEntityCropSticks.setCrossCrop() only sets isDirty=true (flushed every ~20 ticks = 1s).
                // Clicking again before the TE sync packet arrives toggles isCrossCrop back to FALSE and drops the stick!
                long nowMs = System.currentTimeMillis();
                Long lastMs = recentCrossStickClickMs.get(act.targetPos);
                if (lastMs != null && (nowMs - lastMs) < 2500L) {
                    actionCooldown = 6;
                    break;
                }
                int stickSlot = findCropStickSlot(mc, true);
                if (stickSlot >= 0) {
                    mc.thePlayer.inventory.currentItem = stickSlot;
                    mc.playerController.updateController();
                    input.setLookTarget(aim.rotation, false);
                    input.rightClickBlockNow(mc, aim);
                    recentCrossStickClickMs.put(act.targetPos, nowMs);
                    GtnhRtsMod.LOG.info("[CropsNH] Placed double cross-sticks @{}", act.targetPos);
                    actionCooldown = 10;
                }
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

    /** Scans live CropsNH crop stick TileEntities strictly inside a player-designated {@link CropsFarmZone}. */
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

    /** Scans live CropsNH crop stick TileEntities within radius around {@code center} via loaded chunk TE maps. */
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

    private Set<String> collectPlayerInventoryCrops(Minecraft mc) {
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
                if (reg.contains("cropstick") || reg.equals("ic2:blockcrop")) {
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
     * Maintains nutrients on Tier >= 4 crops and their double cross-slots so high-tier ore crops
     * (like Ferrofern / Malaxia) never stall at {@code calcGrowthRate == 0} or catch disease, and
     * cures or resets any sick cross-slot crop.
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

        // 1. Check sick crops first (cure with Plant Cure if held; otherwise clear sick cross-slot crop OR
        //    sick parent when a replacement seed is available so spreadDisease() NEVER keeps re-infecting offspring!)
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
                BaritoneEngine.get().input().setLookTarget(aim.rotation, false);
                BaritoneEngine.get().input().rightClickBlockNow(mc, aim);
                recentTileActionMs.put(p.pos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Cured sick crop {} @{}", p.cropId, p.pos);
                actionCooldown = 10;
                return true;
            }
            if (isCross || containsNormalized(plantableSeedsNow, p.cropId)) {
                if (!walkCloseForPlotAction(mc, p.pos)) return true;
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p.pos);
                if (aim == null) return false;
                selectSafeCropClearHotbarSlot(mc);
                syncLookAndClickBlock(mc, BaritoneEngine.get().input(), aim, false);
                recentTileActionMs.put(p.pos, nowMs);
                GtnhRtsMod.LOG.info("[CropsNH] Cleared sick {} {} @{} to prevent disease spread",
                        isCross ? "cross-slot" : "parent", p.cropId, p.pos);
                actionCooldown = 10;
                return true;
            }
        }

        // 2. Check best fertilizer currently carried; if only low-cap Bone Meal (max=30) is carried on a Tier>=5 farm,
        //    fetch real CropsNH Fertilizer / Forestry Compost (max=100) from storage so Tier 6+ never catches disease!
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
            // Pre-fertilize active double cross-slots AND the exact single empty cross-slot about to receive
            // PLACE_CROSS_STICKS (never wasting fertilizer on idle empty corners before parents even mature!)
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
        BaritoneEngine.get().input().setLookTarget(aim.rotation, false);
        BaritoneEngine.get().input().rightClickBlockNow(mc, aim);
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
            BaritoneEngine.get().cancel();
            return true;
        }
        pathToReachablePlotStand(mc, targetPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        return false;
    }

    private static void pathToReachablePlotStand(Minecraft mc, BlockPos3 targetPos, BlockPos3 feet) {
        BlockPos3 losStand = InputOverrideHandler.findBestLineOfSightStandPos(mc, targetPos, true);
        com.gtnhrts.baritone.api.Goal goal = (losStand != null)
                ? Goals.block(losStand)
                : Goals.near(targetPos.x, targetPos.y, targetPos.z, 1);
        if (feet == null || !goal.isInGoal(feet.x, feet.y, feet.z) || !BaritoneEngine.get().isBusy()) {
            BaritoneEngine.get().setGoalAndPath(goal, false, false);
        }
    }

    private static void syncLookAndClickBlock(Minecraft mc,
                                              InputOverrideHandler input,
                                              InputOverrideHandler.AimHit aim,
                                              boolean alsoDamageBlock) {
        mc.thePlayer.rotationYaw = aim.rotation.yaw;
        mc.thePlayer.rotationPitch = aim.rotation.pitch;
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

    /** Finds the HIGHEST-POTENCY CropsNH fertilizer in inventory (cropsnh:fertilizer 100 > Forestry 50/25 > BoneMeal 5). */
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
        return null; // Only auto-assign sub-soil if player actually has one of the valid sub-soil blocks!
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

    /** Finds the matching seed with the HIGHEST statScore in player inventory (optionally swapping to hotbar). */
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
            // Prefer CropsNH seed bags slightly over alternate seeds at equal stats, and hotbar over backpack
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
                return -1; // Wait next tick for swapped stack to settle in hotbar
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

    /** Returns 0..8 if Spade is in hotbar (strictly preferring Reinforced Spade!), -2 if swapped, or -1 if absent. */
    private static int findSpadeHotbarSlot(Minecraft mc, boolean swapToHotbar) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        // Pass 1: Reinforced Spade (100% deterministic seed drop at Re>=10, 3x higher seed drop rate at low Re!)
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
        // Pass 2: Standard CropsNH Stone Spade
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
     * Switches hotbar away from any Spade or Axe/wood-breaker before left-clicking a CropsNH Crop Stick
     * so {@code TileEntityCropSticks.onLeftClick} uproots ONLY the unwanted crop while preserving the stick!
     */
    private static void selectSafeCropClearHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int cur = mc.thePlayer.inventory.currentItem;
        if (cur >= 0 && cur < 9 && !isCropStickBreaker(inv[cur])) {
            return;
        }
        // Prefer empty slot first, then any non-breaker item (e.g. seed bag or crop sticks)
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

    private boolean tryStartOverflowDeposit(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (now - lastRestockAttemptMs < 5000L) return false;
        BlockPos3 target = null;
        if (com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
            target = WorldStation.AE2_WIRELESS_POS;
        } else {
            StationRegistry.get().scanAroundPlayer();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sortStoragesByDistance(
                    StationRegistry.get().getStorageContentsSnapshot())) {
                if (WorldStation.AE2_WIRELESS_POS.equals(e.getKey())) continue;
                if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(e.getKey())) continue;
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
                    || CropsNhRegistryBridge.identifySeedCropId(st) != null) {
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
