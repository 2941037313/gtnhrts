package com.gtnhrts.production.recipe;

import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

final class StageMerger {
    private StageMerger() {}

    private static final class MutableMergedStage {
        final int origId;
        final RecipeStep recipe;
        final WorldStation station;
        final boolean keepUnmerged;
        int batches;
        int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> deps;
        boolean removed;

        MutableMergedStage(ProductionPlan.PlannedStage s, boolean keepUnmerged) {
            this.origId = s.stageIndex;
            this.recipe = s.recipe;
            this.station = s.station;
            this.keepUnmerged = keepUnmerged;
            this.batches = s.batches;
            this.expectedOutputCount = s.expectedOutputCount;
            this.consumedInputs = new LinkedHashMap<>(s.consumedInputs);
            this.requiredTools = new ArrayList<>(s.requiredTools);
            this.deps = new LinkedHashSet<>(s.dependsOn);
        }

        String mergeKey() {
            String stKey = station != null ? station.pos.toString() : "INV2X2";
            return recipe.recipeId + "@" + stKey;
        }
    }

    /**
     * 合并配方、工作站相同且互不依赖的工序。保留独立的小批量流体和前置容器工序。
     */
    static List<ProductionPlan.PlannedStage> merge(List<ProductionPlan.PlannedStage> initialStages,
                                                                       int protectedBootstrapCount,
                                                                       boolean[] keepUnmergedFlags,
                                                                       int[] remappedUfcIdxOut) {
        if (initialStages.size() <= 1) return initialStages;

        int n = initialStages.size();
        MutableMergedStage[] nodes = new MutableMergedStage[n];
        for (int i = 0; i < n; i++) {
            boolean keep = keepUnmergedFlags != null && i < keepUnmergedFlags.length && keepUnmergedFlags[i];
            nodes[i] = new MutableMergedStage(initialStages.get(i), keep);
        }

        // 单轮扫描内连续吸收所有互不依赖的同配方同站点阶段，避免每次仅合并一对就从头重启外层循环造成深层树 O(N^3) 卡顿
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < n; i++) {
                MutableMergedStage a = nodes[i];
                if (a.removed || a.keepUnmerged) continue;
                // 保持快速通道的通用流体单元前置引导阶段足够精简，以便第一时间产出可用单元。
                if (a.origId < protectedBootstrapCount) continue;
                String keyA = a.mergeKey();
                for (int j = i + 1; j < n; j++) {
                    MutableMergedStage b = nodes[j];
                    if (b.removed || b.keepUnmerged) continue;
                    if (b.origId < protectedBootstrapCount) continue;
                    if (!keyA.equals(b.mergeKey())) continue;
                    // 同一编号可能经过不同的选料收窄。合并后只保留 a 的配方，不能丢掉 b 的约束。
                    if (!a.requiredTools.equals(b.requiredTools) || !sameRecipe(a.recipe, b.recipe)) continue;
                    if (!withinConsolidatedCapacity(a, b)) continue;
                    // 合并 DAG 中不可比的两个节点（既无 a->b 路径也无 b->a 路径）在数学上严格保证不会引入环路。
                    if (dependsTransitively(nodes, b.origId, a.origId) || dependsTransitively(nodes, a.origId, b.origId)) {
                        continue;
                    }
                    // 将节点 b 吸收合并进节点 a
                    a.batches += b.batches;
                    a.expectedOutputCount += b.expectedOutputCount;
                    for (Map.Entry<ItemKey, Integer> e : b.consumedInputs.entrySet()) {
                        a.consumedInputs.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                    a.deps.addAll(b.deps);
                    a.deps.remove(a.origId);
                    a.deps.remove(b.origId);
                    b.removed = true;
                    // 将所有下游对 b 的依赖引用重定向到 a
                    for (int k = 0; k < n; k++) {
                        if (!nodes[k].removed && nodes[k].deps.remove(b.origId)) {
                            if (k != a.origId) {
                                nodes[k].deps.add(a.origId);
                            }
                        }
                    }
                    changed = true;
                    // 不提前跳出外层循环，继续在本轮扫描中合并后续无依赖冲突的同类阶段以消除 O(N^3) 重启开销
                }
            }
        }

        // 对合并后存活的节点执行 Kahn 拓扑排序（保留原始优先级顺序）
        Map<Integer, Integer> inDegree = new LinkedHashMap<>();
        Map<Integer, List<Integer>> children = new LinkedHashMap<>();
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            inDegree.put(m.origId, m.deps.size());
            children.putIfAbsent(m.origId, new ArrayList<>());
        }
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            for (int dep : m.deps) {
                children.computeIfAbsent(dep, k -> new ArrayList<>()).add(m.origId);
            }
        }

        // 在存活的 DAG 节点上自底向上计算关键路径耗时，使慢速长链路
        // （例如电解水制氧、EBF 高炉烧炼、化学反应器）在拓扑执行序列中优先启动。
        Map<Integer, Long> cpTicks = new LinkedHashMap<>();
        List<Integer> survivingIds = new ArrayList<>(inDegree.keySet());
        // 先通过 Kahn 算法求得拓扑序，再逆序遍历计算精确的关键路径长度
        Map<Integer, Integer> tmpInDeg = new LinkedHashMap<>(inDegree);
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (Map.Entry<Integer, Integer> e : tmpInDeg.entrySet()) {
            if (e.getValue() == 0) q.add(e.getKey());
        }
        int[] layer = new int[n];
        List<Integer> topoIds = new ArrayList<>(survivingIds.size());
        while (!q.isEmpty()) {
            int cur = q.poll();
            topoIds.add(cur);
            for (int child : children.getOrDefault(cur, Collections.emptyList())) {
                layer[child] = Math.max(layer[child], layer[cur] + 1);
                int nd = tmpInDeg.get(child) - 1;
                tmpInDeg.put(child, nd);
                if (nd == 0) q.add(child);
            }
        }
        for (int idx = topoIds.size() - 1; idx >= 0; idx--) {
            int id = topoIds.get(idx);
            MutableMergedStage m = nodes[id];
            long own = StageMetrics.durationTicks(m.recipe, m.station, m.batches);
            long maxChild = 0L;
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                long c = cpTicks.getOrDefault(child, 0L);
                if (c > maxChild) maxChild = c;
            }
            cpTicks.put(id, own + maxChild);
        }

        // 带优先级的 Kahn 拓扑排序：
        // 1. 通用流体单元前置引导阶段最优先（origId < protectedBootstrapCount）
        // 2. 先备齐底层材料，同层优先启动最长的加工链
        // 3. 原始阶段顺序作为确定性平局决胜条件
        PriorityQueue<Integer> ready = new PriorityQueue<>((aId, bId) -> {
            boolean aBoot = aId < protectedBootstrapCount;
            boolean bBoot = bId < protectedBootstrapCount;
            if (aBoot != bBoot) return aBoot ? -1 : 1;
            if (layer[aId] != layer[bId]) return Integer.compare(layer[aId], layer[bId]);
            long cpA = cpTicks.getOrDefault(aId, 0L);
            long cpB = cpTicks.getOrDefault(bId, 0L);
            int cmp = Long.compare(cpB, cpA);
            return cmp != 0 ? cmp : Integer.compare(aId, bId);
        });
        for (Map.Entry<Integer, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) ready.add(e.getKey());
        }

        List<MutableMergedStage> ordered = new ArrayList<>(inDegree.size());
        while (!ready.isEmpty()) {
            int id = ready.poll();
            ordered.add(nodes[id]);
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                int nextDeg = inDegree.get(child) - 1;
                inDegree.put(child, nextDeg);
                if (nextDeg == 0) ready.add(child);
            }
        }
        if (ordered.size() != inDegree.size()) {
            // 安全兜底：若排序未覆盖所有工序，保留原始顺序和依赖。
            return initialStages;
        }

        Map<Integer, Integer> newIndexMap = new LinkedHashMap<>();
        for (int idx = 0; idx < ordered.size(); idx++) {
            newIndexMap.put(ordered.get(idx).origId, idx);
        }
        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            Integer mapped = newIndexMap.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = mapped != null ? mapped : -1;
        }

        List<ProductionPlan.PlannedStage> result = new ArrayList<>(ordered.size());
        for (int idx = 0; idx < ordered.size(); idx++) {
            MutableMergedStage m = ordered.get(idx);
            Set<Integer> remappedDeps = new LinkedHashSet<>();
            for (int dep : m.deps) {
                Integer mapped = newIndexMap.get(dep);
                if (mapped != null && mapped < idx) {
                    remappedDeps.add(mapped);
                }
            }
            result.add(new ProductionPlan.PlannedStage(
                    idx, m.recipe, m.station, m.batches, m.expectedOutputCount,
                    m.consumedInputs, m.requiredTools, remappedDeps));
        }
        return result;
    }

    private static boolean sameRecipe(RecipeStep a, RecipeStep b) {
        if (a == b) return true;
        if (!a.supplied().equals(b.supplied())) return false;
        if (!a.successfulRouteSignature().equals(b.successfulRouteSignature()) || a.inputs.size() != b.inputs.size())
            return false;
        for (int i = 0; i < a.inputs.size(); i++) {
            if (!a.inputs.get(i).alternatives.equals(b.inputs.get(i).alternatives)) return false;
        }
        return true;
    }

    private static boolean withinConsolidatedCapacity(MutableMergedStage a, MutableMergedStage b) {
        long mergedBatches = (long) a.batches + b.batches;
        if (mergedBatches > Integer.MAX_VALUE) return false;
        if ((long) ProductionPlanner.bucketSlotsPerBatch(a.recipe) * mergedBatches > ProductionPlanner.BUCKETS_PER_WAVE) return false;
        if (mergedBatches > StageMetrics.handCraftWaveBatches(a.recipe)) return false;
        long mergedOut = (long) a.expectedOutputCount + b.expectedOutputCount;
        // 流体产出总量必须控制在 StageMetrics.MAX_FLUID_CHUNK_MB 以内，防止可复用的通用流体单元溢出
        if (a.recipe.primaryOutput.isFluid() || a.recipe.primaryOutput.isSmelteryFluid()) {
            if (mergedOut > StageMetrics.MAX_FLUID_CHUNK_MB) return false;
        } else {
            if (mergedOut > StageMetrics.MAX_SOLID_CONSOLIDATED_ITEMS) return false;
            if (mergedOut > (long) ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE * ProductionPlanner.estimateMaxStackSize(a.recipe.primaryOutput)) {
                return false;
            }
        }
        for (RecipeStep.ItemAmount extra : a.recipe.extraOutputs) {
            if ((extra.item.isFluid() || extra.item.isSmelteryFluid())
                    && (long) extra.count * mergedBatches > StageMetrics.MAX_FLUID_CHUNK_MB) {
                return false;
            }
        }
        // 检查消耗输入上限（同时校验流体储罐/单元上限、固体 4 组携带上限、单方块物理输入槽上限以及背包真实槽位占用）
        Set<ItemKey> allKeys = new HashSet<>(a.consumedInputs.keySet());
        allKeys.addAll(b.consumedInputs.keySet());
        long totalSolidSlots = a.requiredTools.size();
        int mergedDistinctSolidTypes = a.requiredTools.size();
        var inventoryOnly = a.recipe.inventoryOnlyContainer();
        for (ItemKey k : allKeys) {
            long sum = (long) a.consumedInputs.getOrDefault(k, 0) + b.consumedInputs.getOrDefault(k, 0);
            if (k.isFluid() || k.isSmelteryFluid()) {
                if (sum > (a.station == null ? StageMetrics.MAX_FLUID_CHUNK_MB
                        : a.station.inputFluidVolume(StageMetrics.MAX_FLUID_CHUNK_MB))) return false;
            } else {
                if (inventoryOnly == null || !inventoryOnly.accepts(k)) mergedDistinctSolidTypes++;
                if (sum > StageMetrics.MAX_SOLID_CONSOLIDATED_ITEMS) return false;
                int maxStack = Math.max(1, ProductionPlanner.estimateMaxStackSize(k));
                totalSolidSlots += Math.max(1, (sum + maxStack - 1) / maxStack);
            }
        }
        // 禁止将使用不同矿辞变体的两个同配方阶段合并成超出单方块机器物理输入槽数（如 6 槽电路组装机）的超载阶段
        if (a.station != null && (a.station.type == StationType.GT_SINGLEBLOCK || a.station.type == StationType.ENDER_IO)) {
            int slotCap = Math.max(1, a.station.getItemInputSlots());
            int distinctA = a.requiredTools.size() + StageMetrics.machineSolidInputs(a.recipe, a.consumedInputs);
            int distinctB = b.requiredTools.size() + StageMetrics.machineSolidInputs(b.recipe, b.consumedInputs);
            if (mergedDistinctSolidTypes > slotCap && distinctA <= slotCap && distinctB <= slotCap) {
                return false;
            }
        }
        if (totalSolidSlots > ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE) {
            return false;
        }
        return true;
    }

    private static boolean dependsTransitively(MutableMergedStage[] nodes, int startId, int targetId) {
        if (startId == targetId) return true;
        boolean[] visited = new boolean[nodes.length];
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        stack.push(startId);
        visited[startId] = true;
        while (!stack.isEmpty()) {
            int cur = stack.pop();
            for (int dep : nodes[cur].deps) {
                if (dep == targetId) return true;
                if (dep >= 0 && dep < nodes.length && !nodes[dep].removed && !visited[dep]) {
                    visited[dep] = true;
                    stack.push(dep);
                }
            }
        }
        return false;
    }
}
