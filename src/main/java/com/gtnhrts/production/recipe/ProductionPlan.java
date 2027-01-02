package com.gtnhrts.production.recipe;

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
         * 返回本阶段按实际消耗容器解析出的总副产物/返还物列表（已乘以 {@link #batches}，供依赖与仓储预留保持桶材质一致）。
         */
        public List<RecipeStep.ItemAmount> actualExtraOutputs() {
            return RecipeSearch.resolveActualExtraOutputs(recipe, Math.max(1, batches), consumedInputs);
        }

        /**
         * 计入超频后的粗略运行耗时预估（单位：tick，供并行调度器决定是投料后异步离开，还是原地等待 1-2 秒）。
         */
        public int estimatedDurationTicks() {
            return WorldStation.estimateDurationTicksOn(station, recipe, batches);
        }

        /** These stages can keep processing after the player has left the station. */
        public boolean runsIndependently() {
            return recipe.isMachineRecipe() || recipe.isProductionLineRecipe()
                    || recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT;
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
        return hasUnavailableOutputRecipe() && rootTree.fromStockCount >= rootTree.requiredCount;
    }

    /** 成品的配方没有匹配，且没有可以通过刷新仓储补足的原料。 */
    public boolean hasUnavailableOutputRecipe() {
        return !success && missing.isEmpty() && rootTree != null && rootTree.missing && rootTree.recipe == null && !rootTree.isKitRoot();
    }

    /** 未选成品做法时没有材料缺口，中间件的样板则记录在对应缺口上。 */
    public boolean hasMissingPattern() {
        return !success && ((hasUnavailableOutputRecipe() && PlanDiagnostics.missingPatternReason().equals(rootTree.statusNote))
                || missing.stream().anyMatch(MissingRequirement::missingPattern));
    }

    /** 失败时展开的是一次诊断尝试，只有成功的计划才有可执行的工序。 */
    public boolean hasFailedRoute() {
        return !success && rootTree != null && (rootTree.recipe != null || rootTree.isKitRoot());
    }

    /** 现场未能读全时只给该次开工返回待核实的树，不能把这个状态写进共用的配方缓存。 */
    public ProductionPlan awaitingStock(String reason) {
        if (!materialShortage()) return this;
        return fail(target, targetCount, initialStockSnapshot, List.of(), rootTree.unverifiedRoute(), reason);
    }

    public boolean materialShortage() {
        return hasFailedRoute() && !rootTree.hasUnverifiedBranch && !missing.isEmpty()
                && missing.stream().allMatch(gap -> gap.item != null && gap.missingCount > 0
                && !gap.stationMissing && !gap.missingPattern() && !gap.unavailablePin());
    }

    public String quantityShortage(int available) {
        var tool = GtCraftTools.missingTool(rootTree);
        if (tool != null && missing.size() == 1 && tool.item.equals(missing.get(0).item))
            return com.gtnhrts.client.RtsI18n.zhEnf("当前最多可做 %d / %d · %s", "Can make %d of %d · %s",
                    available, targetCount, availabilitySummary());
        return com.gtnhrts.client.RtsI18n.zhEnf("当前最多可做 %d / %d · 整单还缺 %s",
                "Can make %d of %d · Full order needs %s", available, targetCount, routeMaterialShortfalls);
    }

    public String availabilitySummary() {
        for (var gap : missing) if (gap.missingPattern())
            return gap.item.displayName + " · " + gap.reason;
        var tool = GtCraftTools.missingTool(rootTree);
        if (tool != null) {
            if (tool.isLeaf() && initialStockSnapshot.entrySet().stream().anyMatch(entry ->
                    entry.getValue() > 0 && ("gregtech:gt.Item_Toolbox".equalsIgnoreCase(entry.getKey().registryId)
                    || "IC2:itemToolbox".equalsIgnoreCase(entry.getKey().registryId)))) {
                String title = GtCraftTools.role(tool.item).title();
                return com.gtnhrts.client.RtsI18n.zhEn("缺少可用的" + title + "，如果在工具箱里，请取出放入背包",
                        "No usable " + title + ". If it is in a toolbox, move it to your inventory.");
            }
            String need = PlanDiagnostics.collectLeafMissingRequirements(tool).stream()
                    .filter(m -> !m.item.equals(tool.item)).limit(4)
                    .map(m -> m.item.displayName + " ×" + m.missingCount)
                    .collect(java.util.stream.Collectors.joining(" · "));
            return com.gtnhrts.client.RtsI18n.zhEn("缺少普通", "Missing manual ") + GtCraftTools.role(tool.item).title()
                    + (need.isEmpty() ? "" : com.gtnhrts.client.RtsI18n.zhEn("，还缺 ", ". Also needed ") + need)
                    + com.gtnhrts.client.RtsI18n.zhEn("。补齐后继续，或在设置中更改材料。",
                            ". Restock and resume, or change the material in Settings.");
        }
        return hasFailedRoute() && (!missing.isEmpty() || !rootTree.hasUnverifiedBranch || summary == null || summary.isEmpty())
                ? com.gtnhrts.client.RtsI18n.zhEnf("按当前库存和设备，未找到制作 %s ×%d 的可行做法。",
                        "No feasible method for %s ×%d with current stock and stations.", target.displayName, targetCount)
                : summary;
    }

    public static final class MissingRequirement {
        public final ItemKey item;
        public final int missingCount;
        public final String reason;
        public final boolean stationMissing;

        public MissingRequirement(ItemKey item, int missingCount, String reason) {
            this(item, missingCount, reason, false);
        }

        MissingRequirement(ItemKey item, int missingCount, String reason, boolean stationMissing) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
            this.stationMissing = stationMissing;
        }

        public boolean missingPattern() {
            return item != null && !stationMissing && PlanDiagnostics.missingPatternReason().equals(reason);
        }

        public boolean unavailablePin() {
            return PlanDiagnostics.unavailablePinReason().equals(reason);
        }

        String materialLabel() {
            boolean fluid = item.isFluid() || item.isSmelteryFluid();
            return item.displayName + (fluid ? " " : " ×") + missingCount + (fluid ? " mB" : "");
        }

        @Override
        public String toString() {
            return (missingCount > 0 ? missingCount + "x " : "") + item.displayName + " (" + reason + ")";
        }
    }

    public final ItemKey target;
    public final int targetCount;
    /** Physical deliverables only. The kit root never appears in a stock reservation. */
    public final Map<ItemKey, Integer> products;

    public boolean isProduct(ItemKey key) {
        if (key == null) return false;
        for (var product : products.keySet()) if (key.matches(product)) return true;
        return false;
    }

    public String orderName() {
        return rootTree != null && rootTree.isKitRoot() ? rootTree.item.displayName : target.displayName;
    }
    public final boolean success;
    public final List<PlannedStage> stages;
    public final Map<ItemKey, Integer> baseResourcesUsed;
    public final Map<ItemKey, Integer> initialStockSnapshot;
    public final List<MissingRequirement> missing;
    public final RecipeTreeNode rootTree;
    public final String summary;
    public final String routeMaterialShortfalls;
    public final String routeStationShortfalls;
    public final String routeDiagnosticNote;
    /** 完成前置通用流体单元合成的阶段下标（若无需合成则为 -1）。 */
    public final int fluidCellBootstrapStageIndex;
    /** 从每个阶段到最终目标产物的自底向上 DAG 关键路径耗时（单位：tick）。 */
    private final long[] downstreamPathTicks;
    private final int[] criticalPathTicks;
    private final int[] downstreamMachineTicks;
    private final int[] dependencyLayers;
    private transient volatile ProductionTimeline previewTimeline;

    /** Only build the more detailed resource schedule if the preview is actually displayed. */
    public ProductionTimeline timeline() {
        var value = previewTimeline;
        if (value == null) previewTimeline = value = new ProductionTimeline(this, null);
        return value;
    }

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
        if (rootTree != null && rootTree.isKitRoot()) {
            var outputs = new LinkedHashMap<ItemKey, Integer>();
            for (var child : rootTree.children) outputs.merge(child.item, child.requiredCount, Math::addExact);
            products = Collections.unmodifiableMap(outputs);
        } else products = target == null ? Map.of() : Map.of(target, targetCount);
        this.summary = summary;
        List<String> materials = new ArrayList<>();
        Set<String> stations = new LinkedHashSet<>();
        List<String> steamGaps = new ArrayList<>();
        if (!success) {
            for (MissingRequirement gap : missing) {
                if (gap.stationMissing) {
                    stations.add(gap.reason);
                } else if (gap.item != null) {
                    materials.add(gap.materialLabel());
                }
                if (FluidSupply.isSteam(gap.item)) {
                    String type = "ic2steam".equals(gap.item.getFluidName()) ? "IC2 " : "";
                    steamGaps.add(type + com.gtnhrts.client.RtsI18n.zhEnf(
                            "蒸汽 %d mB", "steam %d mB", gap.missingCount));
                }
            }
        }
        this.routeMaterialShortfalls = String.join(", ", materials);
        this.routeStationShortfalls = String.join(", ", stations);
        String note = "";
        if (!success && rootTree != null && rootTree.hasUnverifiedBranch) {
            Set<String> unresolved = new LinkedHashSet<>();
            collectUnverifiedComponents(rootTree, unresolved);
            note = unresolved.isEmpty()
                    ? (materials.isEmpty() && stations.isEmpty()
                        ? com.gtnhrts.client.RtsI18n.zhEn("整单尚未通过复算，当前未确认缺料。", "Order not verified. No shortage confirmed.")
                        : com.gtnhrts.client.RtsI18n.zhEn("尚未核实补料后能否完成整条路线。", "This route has not been verified with the listed supplies."))
                    : com.gtnhrts.client.RtsI18n.zhEn("待核实的部件 · ", "Components to check · ")
                            + String.join(", ", unresolved);
        } else if (hasFailedRoute() && materials.isEmpty() && stations.isEmpty()) {
            note = com.gtnhrts.client.RtsI18n.zhEn("尚未定位缺口，可为中间件选择做法后继续检查。",
                    "Shortage unresolved. Choose a method for a component to continue.");
        }
        if (!steamGaps.isEmpty()) {
            String hint = com.gtnhrts.client.RtsI18n.zhEnf(
                    "还缺%s。请将锅炉产出的对应蒸汽存入已登记的储罐或通用流体单元后重扫。仅给机器供汽不计入库存。",
                    "This route still needs %s. Store the matching boiler steam in a registered tank or universal fluid cells and rescan. Steam powering machines does not count as stock.",
                    String.join(", ", steamGaps));
            note = note.isEmpty() ? hint : note + " " + hint;
        }
        this.routeDiagnosticNote = note;
        this.fluidCellBootstrapStageIndex = fluidCellBootstrapStageIndex;
        this.downstreamMachineTicks = new int[this.stages.size()];
        this.downstreamPathTicks = new long[this.stages.size()];
        this.criticalPathTicks = computeCriticalPaths(this.stages, downstreamMachineTicks, downstreamPathTicks);
        this.dependencyLayers = new int[this.stages.size()];
        for (int i = 0; i < this.stages.size(); i++) {
            for (int dep : this.stages.get(i).dependsOn) {
                if (dep >= 0 && dep < i) dependencyLayers[i] = Math.max(dependencyLayers[i], dependencyLayers[dep] + 1);
            }
        }
    }

    /** Earliest material layer after merging, splitting and renumbering. A preference, never a barrier. */
    public int dependencyLayer(int index) {
        return dependencyLayers[index];
    }

    /** 返回阶段 {@code stageIdx} 的关键路径总耗时（自身耗时 + 最长下游依赖链耗时）。 */
    public int getCriticalPathTicks(int stageIdx) {
        if (stageIdx < 0 || stageIdx >= criticalPathTicks.length) return 0;
        return criticalPathTicks[stageIdx];
    }

    /** 实机分派、补料和预览共用同一条下游链，当前步骤按实际机型及剩余批次数估时。 */
    public long criticalPathTicks(int stageIndex, long ownTicks) {
        if (stageIndex < 0 || stageIndex >= downstreamPathTicks.length) return 0;
        return ProductionTimeline.add(Math.max(0L, ownTicks), downstreamPathTicks[stageIndex]);
    }

    /** 返回整份生产计划中的最长关键路径总耗时（单位：tick）。 */
    public int getTotalCriticalPathTicks() {
        int max = 0;
        for (int cp : criticalPathTicks) {
            if (cp > max) max = cp;
        }
        return max;
    }

    private static void collectUnverifiedComponents(RecipeTreeNode node, Set<String> result) {
        if (!node.hasUnverifiedBranch) return;
        if (node.isLeaf()) {
            result.add(node.item.displayName);
            return;
        }
        for (RecipeTreeNode child : node.children) {
            if (child != null) collectUnverifiedComponents(child, result);
        }
    }

    /** Longest individual machine operation this step helps unlock, excluding itself. */
    public int downstreamMachineTicks(int index) {
        return downstreamMachineTicks[index];
    }

    private static int[] computeCriticalPaths(List<PlannedStage> stages, int[] downstream, long[] maxChild) {
        int n = stages == null ? 0 : stages.size();
        int[] cp = new int[n];
        if (n == 0) return cp;
        // 各阶段已按拓扑序排列（deps < idx），因此逆序遍历即可在 O(V+E) 时间内算出精确的关键路径！
        for (int i = n - 1; i >= 0; i--) {
            PlannedStage s = stages.get(i);
            long ticks = ProductionTimeline.duration(s, s.station, 1);
            int duration = (int) Math.min(Integer.MAX_VALUE, ticks);
            long total = ProductionTimeline.add(ticks, maxChild[i]);
            int machine = s.runsIndependently() ? Math.max(duration, downstream[i]) : downstream[i];
            cp[i] = (int) Math.min(Integer.MAX_VALUE, total);
            for (int dep : s.dependsOn) {
                if (dep < 0 || dep >= i) continue;
                maxChild[dep] = Math.max(maxChild[dep], total);
                downstream[dep] = Math.max(downstream[dep], machine);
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
        return ok(target, targetCount, stages, baseResourcesUsed, initialStockSnapshot, rootTree, fluidCellBootstrapStageIndex, "");
    }

    static ProductionPlan ok(ItemKey target, int targetCount, List<PlannedStage> stages,
            Map<ItemKey, Integer> baseResourcesUsed, Map<ItemKey, Integer> initialStockSnapshot,
            RecipeTreeNode rootTree, int fluidCellBootstrapStageIndex, String warning) {
        return new ProductionPlan(target, targetCount, true, stages, baseResourcesUsed,
                initialStockSnapshot, Collections.emptyList(), rootTree,
                com.gtnhrts.client.RtsI18n.trf("gtnhrts.plan.ready",
                        "Plan ready: %d stage(s) to make %dx %s", stages.size(), targetCount,
                        rootTree != null && rootTree.isKitRoot() ? rootTree.item.displayName : target.displayName) + warning,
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
        int minBatches = 1 + (safeMissing - 1) / safePerBatch;
        int effChance = Math.max(1, Math.min(10000, outputChance));
        return (int) Math.min(32, Math.ceil(minBatches * 12500.0 / effChance) + 1);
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
