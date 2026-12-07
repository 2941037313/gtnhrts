package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按拓扑执行顺序排列的已编译多阶段生产计划（叶节点原料 -> 机器/工作站 -> 最终目标产物），
 * 同时附带供 RTS 界面展示的分层 {@link RecipeTreeNode} 配方树与扁平物料清单（BoM）。
 */
public final class ProductionPlan {
    public static final class PlannedStage {
        public final int stageIndex;
        public final RecipeStep recipe;
        /** 分配的世界工作站；仅当为 2x2 背包手工合成时为 null。 */
        public final WorldStation station;
        public final int batches;
        public final int expectedOutputCount;
        /** 本阶段选定的具体消耗输入（所有批次的总和）。 */
        public final Map<ItemKey, Integer> consumedInputs;
        /** 本阶段要求背包中携带的不消耗工具/催化剂。 */
        public final List<ItemKey> requiredTools;
        /** 必须在本阶段开始前完成产出或工具制作的前置阶段下标集合（用于并行 DAG 调度）。 */
        public final Set<Integer> dependsOn;

        public PlannedStage(int stageIndex, RecipeStep recipe, WorldStation station, int batches,
                            int expectedOutputCount, Map<ItemKey, Integer> consumedInputs,
                            List<ItemKey> requiredTools) {
            this(stageIndex, recipe, station, batches, expectedOutputCount, consumedInputs, requiredTools, Collections.emptySet());
        }

        public PlannedStage(int stageIndex, RecipeStep recipe, WorldStation station, int batches,
                            int expectedOutputCount, Map<ItemKey, Integer> consumedInputs,
                            List<ItemKey> requiredTools, Set<Integer> dependsOn) {
            this.stageIndex = stageIndex;
            this.recipe = recipe;
            this.station = station;
            this.batches = batches;
            this.expectedOutputCount = expectedOutputCount;
            this.consumedInputs = Collections.unmodifiableMap(new LinkedHashMap<>(consumedInputs));
            this.requiredTools = Collections.unmodifiableList(new ArrayList<>(requiredTools));
            this.dependsOn = dependsOn == null || dependsOn.isEmpty()
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(dependsOn));
        }

        /**
         * 计入超频后的粗略运行耗时预估（单位：tick，供并行调度器决定是投料后异步离开，还是原地等待 1-2 秒）。
         */
        public int estimatedDurationTicks() {
            int base = Math.max(1, recipe.durationTicks);
            int stationTier = station != null ? station.tier : recipe.minTier;
            int overclocks = Math.max(0, stationTier - Math.max(1, recipe.minTier));
            int divisor = 1 << Math.min(4, overclocks);
            int perBatch = Math.max(1, base / divisor);
            long total = (long) perBatch * Math.max(1, batches);
            return (int) Math.min(Integer.MAX_VALUE, total);
        }

        @Override
        public String toString() {
            String where = station != null ? station.displayName
                    : (recipe.kind == RecipeStep.Kind.CHISEL
                            ? com.gtnhrts.client.RtsI18n.machineName("chisel:chisel")
                            : com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"));
            return "#" + (stageIndex + 1) + " [" + where + "] "
                    + batches + "x -> " + expectedOutputCount + "x " + recipe.primaryOutput.displayName;
        }
    }

    public boolean hasUnmatchedStockedOutput() {
        return !success && missing.isEmpty() && rootTree != null && rootTree.missing
                && rootTree.recipe == null && rootTree.fromStockCount >= rootTree.requiredCount;
    }

    public static final class MissingRequirement {
        public final ItemKey item;
        public final int missingCount;
        public final String reason;

        public MissingRequirement(ItemKey item, int missingCount, String reason) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
        }

        @Override
        public String toString() {
            return (missingCount > 0 ? missingCount + "x " : "") + item.displayName + " (" + reason + ")";
        }
    }

    public final ItemKey target;
    public final int targetCount;
    public final boolean success;
    public final List<PlannedStage> stages;
    public final Map<ItemKey, Integer> baseResourcesUsed;
    public final Map<ItemKey, Integer> initialStockSnapshot;
    public final List<MissingRequirement> missing;
    public final RecipeTreeNode rootTree;
    public final String summary;
    /** 完成前置通用流体单元合成的阶段下标（若无需合成则为 -1）。 */
    public final int fluidCellBootstrapStageIndex;
    /** 从每个阶段到最终目标产物的自底向上 DAG 关键路径耗时（单位：tick）。 */
    private final int[] criticalPathTicks;

    private ProductionPlan(ItemKey target, int targetCount, boolean success,
                           List<PlannedStage> stages, Map<ItemKey, Integer> baseResourcesUsed,
                           Map<ItemKey, Integer> initialStockSnapshot,
                           List<MissingRequirement> missing, RecipeTreeNode rootTree, String summary,
                           int fluidCellBootstrapStageIndex) {
        this.target = target;
        this.targetCount = targetCount;
        this.success = success;
        this.stages = Collections.unmodifiableList(stages);
        this.baseResourcesUsed = Collections.unmodifiableMap(baseResourcesUsed);
        this.initialStockSnapshot = Collections.unmodifiableMap(initialStockSnapshot);
        this.missing = Collections.unmodifiableList(missing);
        this.rootTree = rootTree;
        this.summary = summary;
        this.fluidCellBootstrapStageIndex = fluidCellBootstrapStageIndex;
        this.criticalPathTicks = computeCriticalPaths(this.stages);
    }

    /** 返回阶段 {@code stageIdx} 的关键路径总耗时（自身耗时 + 最长下游依赖链耗时）。 */
    public int getCriticalPathTicks(int stageIdx) {
        if (stageIdx < 0 || stageIdx >= criticalPathTicks.length) return 0;
        return criticalPathTicks[stageIdx];
    }

    /** 返回整份生产计划中的最长关键路径总耗时（单位：tick）。 */
    public int getTotalCriticalPathTicks() {
        int max = 0;
        for (int cp : criticalPathTicks) {
            if (cp > max) max = cp;
        }
        return max;
    }

    private static int[] computeCriticalPaths(List<PlannedStage> stages) {
        int n = stages == null ? 0 : stages.size();
        int[] cp = new int[n];
        if (n == 0) return cp;
        // 各阶段已按拓扑序排列（deps < idx），因此逆序遍历即可在 O(V+E) 时间内算出精确的关键路径！
        int[] maxChild = new int[n];
        for (int i = n - 1; i >= 0; i--) {
            PlannedStage s = stages.get(i);
            long total = (long) Math.max(1, s.estimatedDurationTicks()) + maxChild[i];
            cp[i] = (int) Math.min(Integer.MAX_VALUE, total);
            for (int dep : s.dependsOn) {
                if (dep >= 0 && dep < i && cp[i] > maxChild[dep]) {
                    maxChild[dep] = cp[i];
                }
            }
        }
        return cp;
    }

    public static ProductionPlan ok(ItemKey target, int targetCount, List<PlannedStage> stages,
                                    Map<ItemKey, Integer> baseResourcesUsed,
                                    Map<ItemKey, Integer> initialStockSnapshot,
                                    RecipeTreeNode rootTree) {
        return ok(target, targetCount, stages, baseResourcesUsed, initialStockSnapshot, rootTree, -1);
    }

    public static ProductionPlan ok(ItemKey target, int targetCount, List<PlannedStage> stages,
                                    Map<ItemKey, Integer> baseResourcesUsed,
                                    Map<ItemKey, Integer> initialStockSnapshot,
                                    RecipeTreeNode rootTree,
                                    int fluidCellBootstrapStageIndex) {
        return new ProductionPlan(target, targetCount, true, stages, baseResourcesUsed,
                initialStockSnapshot, Collections.emptyList(), rootTree,
                com.gtnhrts.client.RtsI18n.trf("gtnhrts.plan.ready",
                        "Plan ready: %d stage(s) to make %dx %s", stages.size(), targetCount, target.displayName),
                fluidCellBootstrapStageIndex);
    }

    public static ProductionPlan fail(ItemKey target, int targetCount,
                                      Map<ItemKey, Integer> initialStockSnapshot,
                                      List<MissingRequirement> missing, RecipeTreeNode diagnosticTree,
                                      String summary) {
        return new ProductionPlan(target, targetCount, false, Collections.emptyList(),
                Collections.emptyMap(), initialStockSnapshot, missing, diagnosticTree, summary, -1);
    }

    /**
     * Bug #107：为因随机数（RNG）未出货而欠产的概率产出阶段计算额外重试批次数。
     * 按约 1.25 倍期望批次（+1）放大，并将单波次最大重试量限制在 32 批以内。
     */
    public static int computeChancedRetryBatches(int missingOutput, int outputPerBatch, int outputChance) {
        int safeMissing = Math.max(1, missingOutput);
        int safePerBatch = Math.max(1, outputPerBatch);
        int minBatches = (safeMissing + safePerBatch - 1) / safePerBatch;
        int effChance = Math.max(1000, Math.min(10000, outputChance));
        int scaled = (int) Math.ceil(minBatches * 10000.0 / effChance * 1.25) + 1;
        return Math.max(minBatches + 1, Math.min(32, scaled));
    }

    /**
     * Bug #107：保持已选定的 OreDict 替代材料不变，将阶段消耗输入按比例从 {@code stage.batches}
     * 缩放到 {@code extraBatches}，用于概率产出阶段的原地补跑重试。
     */
    public static Map<ItemKey, Integer> scaleStageInputsForBatches(PlannedStage stage, int extraBatches) {
        Map<ItemKey, Integer> scaled = new LinkedHashMap<>();
        if (stage == null || extraBatches <= 0 || stage.consumedInputs == null) return scaled;
        int origBatches = Math.max(1, stage.batches);
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            int qty = (int) Math.ceil(((double) e.getValue() * extraBatches) / origBatches);
            if (qty > 0) {
                scaled.put(e.getKey(), qty);
            }
        }
        return scaled;
    }
}
