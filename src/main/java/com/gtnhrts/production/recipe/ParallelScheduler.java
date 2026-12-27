package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner.StationSelectionPolicy;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ParallelScheduler {
    private ParallelScheduler() {}

    /**
     * 将大批量慢速机器/熔炉阶段分片到多台完全对等的同级工作站（同类型、同电压等级、同配方表、同超净间/炉温），
     * 拆分后，下游工序须等待所有分片完成。
     */
    static List<ProductionPlan.PlannedStage> split(
            List<ProductionPlan.PlannedStage> stages,
            List<WorldStation> availableStations,
            int[] remappedUfcIdxOut) {
        return split(stages, availableStations, remappedUfcIdxOut, Map.of());
    }

    private static final ItemKey COAL = ItemKey.of("minecraft:coal", 0);
    private static final ItemKey CHARCOAL = ItemKey.of("minecraft:coal", 1);

    static List<ProductionPlan.PlannedStage> split(
            List<ProductionPlan.PlannedStage> stages, List<WorldStation> availableStations,
            int[] remappedUfcIdxOut, Map<ItemKey, Integer> unallocatedStock) {
        if (stages == null || stages.isEmpty() || availableStations == null || availableStations.size() < 2) {
            return stages;
        }
        List<ProductionPlan.PlannedStage> out = new ArrayList<>(stages.size());
        Map<Integer, List<Integer>> oldToNew = new LinkedHashMap<>();
        var machines = new PhysicalMachines(availableStations);
        var alternatives = new HashMap<Integer, List<WorldStation>>();
        boolean coal = unallocatedStock.getOrDefault(COAL, 0) > 0 || unallocatedStock.getOrDefault(CHARCOAL, 0) > 0;

        for (ProductionPlan.PlannedStage st : stages) {
            Set<Integer> mappedDeps = new LinkedHashSet<>();
            for (int dep : st.dependsOn) {
                List<Integer> subs = oldToNew.get(dep);
                if (subs != null) mappedDeps.addAll(subs);
            }

            // Dispatch locks each carried catalyst by item until it is reclaimed. It cannot be
            // attached to two shards. A station's own supplies are already covered by its setup.
            List<WorldStation> peers = !st.recipe.isTreeFarm()
                    ? findParallelPeerStations(st, availableStations, machines) : Collections.emptyList();
            int k = Math.min(peers.size(), st.batches);
            // Each cold furnace needs its own fuel. Do not spend eight coal on sixteen ingots.
            // This only sizes shards; execution accounts for real fuel values and existing fire.
            int smeltsPerCoal = 0;
            if (coal && k >= 2 && st.recipe.kind == RecipeStep.Kind.SMELTING
                    && st.station.type == StationType.VANILLA_FURNACE && st.recipe.durationTicks > 0) {
                smeltsPerCoal = 1600 / st.recipe.durationTicks;
                if (smeltsPerCoal > 1) k = Math.min(k, 1 + (st.batches - 1) / smeltsPerCoal);
            }
            boolean fluidPrimary = st.recipe.primaryOutput.isFluid();
            boolean evenlyOut = st.batches > 0 && (st.expectedOutputCount % st.batches == 0);
            if (fluidPrimary && evenlyOut && k >= 2) {
                int outPerBatchCheck = st.expectedOutputCount / st.batches;
                int maxFluidShards = Math.min(k, st.expectedOutputCount / 1000);
                while (maxFluidShards >= 2 && (st.batches / maxFluidShards) * outPerBatchCheck < 1000) {
                    maxFluidShards--;
                }
                k = maxFluidShards;
            }
            boolean multi = st.station != null && st.station.type == StationType.GT_MULTIBLOCK;
            boolean canSplit = k >= 2 && st.requiredTools.isEmpty() && !st.recipe.hasChancedInputs()
                    && st.station != null
                    && st.batches >= 2
                    && (!fluidPrimary || st.expectedOutputCount >= 2000)
                    && (multi || !hasAnyFluidConsumed(st.consumedInputs))
                    && (multi || StageMetrics.durationTicks(st.recipe, st.station, st.batches) >= 400L)
                    && isEvenlyDivisibleByBatches(st.consumedInputs, st.batches)
                    && evenlyOut;

            if (!canSplit) {
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, st.station, st.batches, st.expectedOutputCount,
                        st.consumedInputs, st.requiredTools, mappedDeps));
                // Keep a whole step intact. A single batch can still overlap a different recipe
                // on a second compatible machine.
                if (peers.size() > 1) {
                    var equivalent = peers.stream().filter(other -> other != st.station
                            && other.type == st.station.type && other.machineId.equals(st.station.machineId)
                            && other.tier == st.station.tier
                            && other.getMachineSpeedRank() == st.station.getMachineSpeedRank()
                            && ProductionTimeline.duration(st, other, 1) == ProductionTimeline.duration(st, st.station, 1))
                            .toList();
                    if (!equivalent.isEmpty()) alternatives.put(newIdx, equivalent);
                }
                oldToNew.put(st.stageIndex, Collections.singletonList(newIdx));
                continue;
            }

            int outPerBatch = st.expectedOutputCount / st.batches;
            int[] batchAlloc = smeltsPerCoal > 1 ? furnaceBatches(k, st.batches, smeltsPerCoal)
                    : allocateSpeedWeightedBatches(peers, k, st.batches);
            List<Integer> siblingIndices = new ArrayList<>(k);
            for (int p = 0; p < k; p++) {
                int subBatches = batchAlloc[p];
                if (subBatches <= 0) continue;
                Map<ItemKey, Integer> subConsumed = new LinkedHashMap<>();
                for (Map.Entry<ItemKey, Integer> e : st.consumedInputs.entrySet()) {
                    int perBatch = e.getValue() / st.batches;
                    if (perBatch > 0) {
                        subConsumed.put(e.getKey(), perBatch * subBatches);
                    }
                }
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, peers.get(p), subBatches, outPerBatch * subBatches,
                        subConsumed, st.requiredTools, mappedDeps));
                siblingIndices.add(newIdx);
            }
            oldToNew.put(st.stageIndex, siblingIndices);
        }

        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            List<Integer> mapped = oldToNew.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = (mapped != null && !mapped.isEmpty()) ? mapped.get(mapped.size() - 1) : -1;
        }
        if (!alternatives.isEmpty() && out.size() > 1) ProductionTimeline.assignIdlePeers(out, alternatives, machines);
        return out;
    }

    /** Several interaction blocks can identify one controller. Shared material ports also bind
     * machines transitively, including a bus that is an input for one and an output for another. */
    static final class PhysicalMachines {
        private final Map<BlockPos3, BlockPos3> parent = new HashMap<>();

        PhysicalMachines(List<WorldStation> stations) {
            for (var station : stations) {
                if (station == null) continue;
                join(station.pos, station.getTelemetryPos());
                if (station.type != StationType.GT_MULTIBLOCK) continue;
                for (var bus : station.inputBuses) join(station.pos, bus);
                for (var bus : station.outputBuses) join(station.pos, bus);
                for (var hatch : station.inputHatches) join(station.pos, hatch);
                for (var hatch : station.outputHatches) join(station.pos, hatch);
            }
        }

        private void join(BlockPos3 controller, BlockPos3 port) {
            if (port == null || controller.equals(port)) return;
            BlockPos3 a = id(controller), b = id(port);
            if (!a.equals(b)) parent.put(b, a);
        }

        BlockPos3 id(BlockPos3 pos) {
            BlockPos3 next;
            while ((next = parent.get(pos)) != null) {
                var root = parent.getOrDefault(next, next);
                if (!root.equals(next)) parent.put(pos, root);
                pos = root;
            }
            return pos;
        }
    }

    private static int peerRelativeSpeedWeight(WorldStation s, int minTier, int minRank) {
        if (s == null) return 1;
        int rank = s.getMachineSpeedRank();
        if (rank >= 100) return 8;
        if (s.tier > minTier) {
            return 1 << Math.min(4, s.tier - minTier);
        }
        if (rank >= 15 && minRank <= 10) return 2; // 高压蒸汽机器速度 = 2 倍青铜蒸汽机器
        return 1;
    }

    /** Split whole fuel units first. Spread the partial unit over the longest queues. */
    static int[] furnaceBatches(int ovens, int total, int perFuel) {
        int units = 1 + (total - 1) / perFuel;
        int extra = units % ovens;
        int base = extra == 0 ? 0 : units / ovens * perFuel;
        int share = extra == 0 ? ovens : extra;
        int rest = total - base * ovens;
        int[] batches = new int[ovens];
        for (int i = 0; i < ovens; i++) {
            batches[i] = base;
            if (i < share) batches[i] += rest / share + (i < rest % share ? 1 : 0);
        }
        return batches;
    }

    private static int[] allocateSpeedWeightedBatches(List<WorldStation> peers, int k, int totalBatches) {
        int[] alloc = new int[k];
        int minTier = Integer.MAX_VALUE;
        int minRank = Integer.MAX_VALUE;
        for (int i = 0; i < k; i++) {
            WorldStation s = peers.get(i);
            if (s.tier < minTier) minTier = s.tier;
            if (s.getMachineSpeedRank() < minRank) minRank = s.getMachineSpeedRank();
        }
        int[] weights = new int[k];
        int weightSum = 0;
        for (int i = 0; i < k; i++) {
            weights[i] = peerRelativeSpeedWeight(peers.get(i), minTier, minRank);
            weightSum += weights[i];
        }
        int assigned = 0;
        for (int i = 0; i < k; i++) {
            // 当 totalBatches >= k 时，按速度权重分配并确保每台参与分片的同级机器至少分到 1 个批次
            int share = (int) Math.floor((double) totalBatches * weights[i] / Math.max(1, weightSum));
            if (share < 1 && totalBatches >= k) share = 1;
            alloc[i] = share;
            assigned += share;
        }
        // 修正取整误差增量（优先分配给下标靠前的高等级同级机器）
        while (assigned > totalBatches) {
            boolean reduced = false;
            for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                if (alloc[i] > 1) {
                    alloc[i]--;
                    assigned--;
                    reduced = true;
                }
            }
            if (!reduced) {
                for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                    if (alloc[i] > 0) {
                        alloc[i]--;
                        assigned--;
                    }
                }
            }
        }
        int idx = 0;
        while (assigned < totalBatches) {
            alloc[idx % k]++;
            assigned++;
            idx++;
        }
        return alloc;
    }

    private static List<WorldStation> findParallelPeerStations(ProductionPlan.PlannedStage st,
                                                               List<WorldStation> availableStations,
                                                               PhysicalMachines machines) {
        if (st == null || st.station == null || st.recipe == null) return Collections.emptyList();
        if (!st.recipe.isMachineRecipe()) {
            return Collections.emptyList();
        }
        long estDurationTicks = StageMetrics.durationTicks(st.recipe, st.station, st.batches);
        int targetRank = st.station.getMachineSpeedRank();
        StageMetrics.MachineSlots slots = StageMetrics.machineSlots(st);

        List<WorldStation> topPeers = new ArrayList<>();
        topPeers.add(st.station);
        List<WorldStation> lowerAssistPeers = new ArrayList<>();

        for (WorldStation cand : availableStations) {
            if (cand == null || cand.pos.equals(st.station.pos)) continue;
            if (!StationSelectionPolicy.shouldIncludeParallelPeer(st.station.pos, cand.pos, estDurationTicks)) {
                continue;
            }
            if (!cand.supportsMachine(st.recipe.machineId, st.recipe.minTier, st.recipe.requiredHeat, st.recipe.requiresCleanroom)) {
                continue;
            }
            if (!cand.supportsCircuit(st.recipe.requiredCircuit)) continue;
            // 强制并行协同机器通过统一的物理输入槽、副产物输出槽位（primaryOutputSlotIndex < getItemOutputSlots）与流体储罐容量校验，
            // 严禁将黄石榴石/荧石等副产物研磨阶段分片到单输出槽 LV/MV 研磨机或蒸汽研磨机多方块。
            if (!cand.setup.equals(st.station.setup) || !SolidifierCycle.canSubstitute(st, cand)
                    || !slots.fits(cand, st.recipe)) continue;
            int candRank = cand.getMachineSpeedRank();
            if (cand.type == st.station.type && cand.tier == st.station.tier && candRank == targetRank) {
                topPeers.add(cand);
            } else if (candRank >= 10 && candRank < targetRank
                    && (cand.type == StationType.GT_SINGLEBLOCK || cand.type == StationType.GT_MULTIBLOCK)) {
                // 在电压升级过渡期允许低等级蒸汽/电力机器协助分担（但跳过已淘汰的原版熔炉 rank=1）
                lowerAssistPeers.add(cand);
            }
        }

        if (topPeers.size() + lowerAssistPeers.size() > 1) {
            var distinct = new HashSet<BlockPos3>();
            topPeers.removeIf(s -> !distinct.add(machines.id(s.pos)));
            lowerAssistPeers.removeIf(s -> !distinct.add(machines.id(s.pos)));
        }
        if (topPeers.size() > 2) {
            topPeers.subList(1, topPeers.size())
                    .sort(Comparator.comparingDouble(s -> s.pos.distSq(st.station.pos)));
        }

        // 优先级原则：始终优先启用最高等级的机器。
        // 一旦高等级机器数量充足（>= 4 台同级机、或是 rank>=100 的 8 倍速多方块、或顶级机器已能覆盖全部批次），
        // 立即彻底停用旧的低等级机器；而在升级过渡期（例如 1 台 MV + 8 台 LV），则让它们并行协作。
        List<WorldStation> result = new ArrayList<>(Math.min(32, topPeers.size() + lowerAssistPeers.size()));
        for (WorldStation tp : topPeers) {
            result.add(tp);
            if (result.size() >= 32) return result;
        }
        boolean enoughTopTier = topPeers.size() >= ProductionPlanner.ENOUGH_TOP_TIER_PEERS
                || targetRank >= 100
                || topPeers.size() >= st.batches;
        if (!enoughTopTier && !lowerAssistPeers.isEmpty()) {
            lowerAssistPeers.sort(Comparator.comparingInt(WorldStation::getMachineSpeedRank).reversed()
                    .thenComparingInt(s -> -s.tier)
                    .thenComparingDouble(s -> s.pos.distSq(st.station.pos)));
            for (WorldStation lp : lowerAssistPeers) {
                result.add(lp);
                if (result.size() >= 32) break;
            }
        }
        return result;
    }

    private static boolean hasAnyFluidConsumed(Map<ItemKey, Integer> consumed) {
        for (ItemKey k : consumed.keySet()) {
            if (k.isFluid() || k.isSmelteryFluid()) return true;
        }
        return false;
    }

    private static boolean isEvenlyDivisibleByBatches(Map<ItemKey, Integer> consumed, int batches) {
        if (batches <= 0) return false;
        for (int v : consumed.values()) {
            if (v % batches != 0) return false;
        }
        return true;
    }
}
