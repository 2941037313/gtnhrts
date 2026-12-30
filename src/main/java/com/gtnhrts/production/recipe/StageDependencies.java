package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.production.recipe.ProductionPlanner.FluidContainerStockMirrorPolicy;
import com.gtnhrts.production.recipe.RecipeSearch.RawStage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class StageDependencies {
    private StageDependencies() {}

    /**
     * FIFO 生产者-消费者台账中的单笔批次记录：除生产者阶段索引与剩余可用量外，
     * 额外记录匠魂熔融流体所属的物理冶炼炉控制器坐标 {@code smelteryOwner}（非冶炼炉物品为 {@code null}）。
     */
    private static final class LotEntry {
        final int producerStageIdx;
        int remaining;
        final BlockPos3 smelteryOwner;

        LotEntry(int producerStageIdx, int remaining, BlockPos3 smelteryOwner) {
            this.producerStageIdx = producerStageIdx;
            this.remaining = remaining;
            this.smelteryOwner = smelteryOwner;
        }
    }

    /** 依赖图及对应的合并限制，索引均为拆批后的工序编号。 */
    record Resolution(List<ProductionPlan.PlannedStage> stages, boolean[] keepUnmerged) {}

    static Resolution resolve(
            List<RawStage> rawStages,
            Map<ItemKey, Integer> initialStock,
            int prependedCellStages,
            Map<BlockPos3, Map<ItemKey, Integer>> initialSmelteryFluidStocks,
            boolean strictPerSmelteryFluidStock) {
        Map<ItemKey, List<LotEntry>> lots = new LinkedHashMap<>();
        Map<ItemKey, Integer> toolProducer = new LinkedHashMap<>();
        Set<ItemKey> wearLimited = new LinkedHashSet<>();
        // 在 FIFO 生产者-消费者台账中同步追踪 t=0 初始库存离散容器与虚拟 fluid:<name> 的耦合镜像份额，
        // 确保前序固体工序占走初始单元后，后序流体工序能精确挂载到新建产液阶段（producerStageIdx >= 0）的 dependsOn 上。
        Map<ItemKey, Integer> initMirroredLots = FluidContainerStockMirrorPolicy.initMirroredContainerCounts(initialStock);
        for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
            if (e.getValue() <= 0) continue;
            ItemKey k = e.getKey();
            if (k.remainingCraftUses >= 0) wearLimited.add(k);
            if (k.isSmelteryFluid() && strictPerSmelteryFluidStock && initialSmelteryFluidStocks != null) {
                // 严格单炉隔离模式下，按各座物理冶炼炉控制器的真实初始炉缸存量分别登记带 smelteryOwner 归属的初始批次
                List<LotEntry> list = new ArrayList<>();
                for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : initialSmelteryFluidStocks.entrySet()) {
                    int amt = se.getValue() != null ? se.getValue().getOrDefault(k, 0) : 0;
                    if (amt > 0) {
                        list.add(new LotEntry(-1, amt, se.getKey()));
                    }
                }
                if (!list.isEmpty()) {
                    lots.put(k, list);
                    toolProducer.put(k, -1);
                }
                continue;
            }
            List<LotEntry> list = new ArrayList<>();
            list.add(new LotEntry(-1, e.getValue(), null));
            lots.put(k, list);
            toolProducer.put(k, -1);
        }
        // 后序遍历（post-order）生成的 rawStages 中，父阶段（如消耗初始库存 2x 氮单元的化反）排在子阶段（消耗 fluid:nitrogen 的前道化反）之后：
        // 预先将全计划净消耗自 t=0 初始库存的离散固体容器镜像流体从初始虚拟 fluid:<name> 批次（producerStageIdx == -1）中剥离，
        // 确保排在前面的子阶段不会误扣已被父阶段锁定的实体单元镜像流体而漏建对新建产气阶段的 dependsOn 边。
        preDeductSolidDedicatedInitialMirrors(rawStages, lots, initMirroredLots);

        // Explicit dependencies are expressed in original indices. Remember the full range of
        // emitted stages for each producer, including those split at an actual delivery boundary.
        int[] first = new int[rawStages.size() + 1];
        boolean[] keep = new boolean[Math.max(rawStages.size(), ProductionPlanner.MAX_RAW_STAGES)];
        var pending = new ArrayDeque<RawStage>();
        List<ProductionPlan.PlannedStage> stages = new ArrayList<>(rawStages.size());
        // 四个可在不同配方分支之间循环使用的桶位。-1 表示开工前就可用。
        ArrayDeque<Integer> freeBucketSlots = new ArrayDeque<>();
        for (int slot = 0; slot < ProductionPlanner.BUCKETS_PER_WAVE; slot++) freeBucketSlots.addLast(-1);

        for (int raw = 0; raw < rawStages.size() || !pending.isEmpty();) {
            int i = stages.size();
            if (pending.isEmpty()) {
                var next = rawStages.get(raw);
                int available = ProductionPlanner.MAX_RAW_STAGES - i - (rawStages.size() - raw - 1);
                if (raw >= prependedCellStages && available > 1)
                    pending.addAll(deliveries(next, lots, available));
                if (pending.isEmpty()) pending.add(next);
                first[++raw] = i + pending.size();
            }
            RawStage r = pending.removeFirst();
            keep[i] = r.keepUnmerged || r.recipe.hasChancedInputs();
            Set<Integer> deps = new LinkedHashSet<>();

            // 1. 不消耗工具/催化剂的前置依赖
            for (ItemKey tool : r.requiredTools) {
                int needed = java.util.Collections.frequency(r.requiredTools, tool);
                if (needed > 1 && lots.containsKey(tool)) {
                    // 只读批次，后续工序仍可复用同一批工具。
                    for (var lot : lots.get(tool)) {
                        if (lot.remaining <= 0) continue;
                        if (lot.producerStageIdx >= 0) deps.add(lot.producerStageIdx);
                        needed -= lot.remaining;
                        if (needed <= 0) break;
                    }
                }
                Integer prod = findToolProducer(toolProducer, tool);
                if (prod != null && prod >= 0 && prod < i) {
                    deps.add(prod);
                }
            }

            // 1b. 显式指定的生产者依赖（例如专为流体固化机拆分出的 <=1000L 精确小批量流体阶段）
            Set<Integer> explicit = new LinkedHashSet<>();
            for (int producer : r.explicitDeps) {
                if (producer < 0 || producer >= raw - 1) continue;
                for (int index = first[producer]; index < first[producer + 1]; index++) explicit.add(index);
            }
            deps.addAll(explicit);

            // 2. 基于精确 plannerReservedInputs 的消耗物品与流体依赖（采用 FIFO 核算，优先扣减 explicitDeps 专属批次）
            Map<ItemKey, Integer> reservationMap = (r.plannerReservedInputs != null && !r.plannerReservedInputs.isEmpty())
                    ? r.plannerReservedInputs : r.consumedInputs;
            for (Map.Entry<ItemKey, Integer> req : reservationMap.entrySet()) {
                int need = req.getValue();
                if (need <= 0) continue;
                ItemKey key = req.getKey();
                // 优先从显式拆分的专属批次生产者中扣减，避免动用大宗初始库存
                if (!explicit.isEmpty()) {
                    for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                        if (need <= 0) break;
                        if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                        for (LotEntry lot : lotEntry.getValue()) {
                            if (need <= 0) break;
                            if (lot.remaining <= 0 || !explicit.contains(lot.producerStageIdx)) continue;
                            int take = Math.min(lot.remaining, need);
                            consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                            need -= take;
                            if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                                deps.add(lot.producerStageIdx);
                            }
                        }
                    }
                }
                // 优先从同一座匠魂冶炼炉控制器（linkedSmelteryPos == smeltery.pos）的存量或生产批次中扣减熔融金属，
                // 严防 #2 号炉误扣 #1 号炉的初始存量 {-1, amt} 而丢失对自身新建熔化/合金阶段的 dependsOn 依赖。
                BlockPos3 consumerSmeltery = key.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
                if (consumerSmeltery != null) {
                    for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                        if (need <= 0) break;
                        if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                        for (LotEntry lot : lotEntry.getValue()) {
                            if (need <= 0) break;
                            if (lot.remaining <= 0 || lot.producerStageIdx >= i) continue;
                            if (!consumerSmeltery.equals(lot.smelteryOwner)) continue;
                            int take = Math.min(lot.remaining, need);
                            consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                            need -= take;
                            if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                                deps.add(lot.producerStageIdx);
                            }
                        }
                    }
                }
                for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                    if (need <= 0) break;
                    if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                    for (LotEntry lot : lotEntry.getValue()) {
                        if (need <= 0) break;
                        if (lot.remaining <= 0) continue;
                        // 每座冶炼炉只能消耗自己炉缸里的金属。
                        if (consumerSmeltery != null && lot.smelteryOwner != null
                                && !consumerSmeltery.equals(lot.smelteryOwner)) {
                            continue;
                        }
                        int take = Math.min(lot.remaining, need);
                        consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                        need -= take;
                        if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                            deps.add(lot.producerStageIdx);
                        }
                    }
                }
            }

            // 机器可以先把流体存入输出槽，收料时才需要空单元。

            // 4. 将本阶段的主产物与额外副产物注册为可供下游阶段消费的库存批次（匠魂熔融金属同步绑定所属冶炼炉坐标）
            BlockPos3 outSmeltery = r.recipe.primaryOutput.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
            lots.computeIfAbsent(r.recipe.primaryOutput, k -> new ArrayList<>())
                    .add(new LotEntry(i, Math.max(1, r.expectedOutputCount), outSmeltery));
            // A matching worn tool already in stock must not hide its planned replacement.
            if (wearLimited.contains(r.recipe.primaryOutput)) toolProducer.put(r.recipe.primaryOutput, i);
            else toolProducer.putIfAbsent(r.recipe.primaryOutput, i);
            List<RecipeStep.ItemAmount> actualExtras = RecipeSearch.resolveActualExtraOutputs(
                    r.recipe, Math.max(1, r.batches), r.consumedInputs);
            for (RecipeStep.ItemAmount extra : actualExtras) {
                if (extra.count > 0) {
                    BlockPos3 extraSmeltery = extra.item.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
                    lots.computeIfAbsent(extra.item, k -> new ArrayList<>())
                            .add(new LotEntry(i, extra.count, extraSmeltery));
                    toolProducer.putIfAbsent(extra.item, i);
                }
            }

            // 就近调度可能先跑所有就绪的打水工序。凡是重用桶位的生产者，都要等释放该格的消费者完成。
            int addedBuckets = r.recipe.primaryOutput.isWaterOrConcreteBucket() ? r.expectedOutputCount : 0;
            for (RecipeStep.ItemAmount extra : actualExtras) {
                if (extra.item.isWaterOrConcreteBucket()) addedBuckets += extra.count;
            }
            for (Map.Entry<ItemKey, Integer> input : r.consumedInputs.entrySet()) {
                if (input.getKey().isWaterOrConcreteBucket()) addedBuckets -= input.getValue();
            }
            if (addedBuckets > 0) {
                for (int slot = 0; slot < addedBuckets && !freeBucketSlots.isEmpty(); slot++) {
                    int previousConsumer = freeBucketSlots.removeFirst();
                    if (previousConsumer >= 0) deps.add(previousConsumer);
                }
            } else {
                for (int slot = 0; slot < -addedBuckets && freeBucketSlots.size() < ProductionPlanner.BUCKETS_PER_WAVE; slot++) {
                    freeBucketSlots.addLast(i);
                }
            }
            stages.add(new ProductionPlan.PlannedStage(
                    i, r.recipe, r.station, r.batches, r.expectedOutputCount,
                    r.consumedInputs, r.requiredTools, deps));
        }
        return new Resolution(stages, keep);
    }

    /**
     * Preview FIFO boundaries without spending the lots. Only deterministic, divisible solid
     * work can move ahead this way. The normal pass still accounts for every input exactly once.
     * A partial recipe at a lot boundary carries over to the next delivery.
     */
    private static List<RawStage> deliveries(RawStage stage, Map<ItemKey, List<LotEntry>> lots, int limit) {
        var recipe = stage.recipe;
        if (stage.batches < 2 || recipe.kind != RecipeStep.Kind.GT_MACHINE || recipe.outputChance != 10000
                || recipe.hasChancedInputs() || !stage.explicitDeps.isEmpty() || !stage.requiredTools.isEmpty()
                || recipe.producesFluid() || !recipe.supplied().isEmpty() || !recipe.controllerItems().isEmpty()
                || recipe.inventoryOnlyContainer() != null || stage.consumedInputs.size() != 1
                || stage.plannerReservedInputs != null && !stage.plannerReservedInputs.isEmpty()
                        && !stage.plannerReservedInputs.equals(stage.consumedInputs)
                || (long) recipe.primaryOutputCount * stage.batches != stage.expectedOutputCount) return List.of();
        var input = stage.consumedInputs.entrySet().iterator().next();
        ItemKey key = input.getKey();
        int total = input.getValue();
        if (total <= 0 || total % stage.batches != 0 || key.isFluid() || key.isSmelteryFluid()
                || key.isWaterOrConcreteBucket() || key.matches(recipe.primaryOutput)) return List.of();
        // Keep short single-stack intermediates together. Breaking every small component
        // at DFS lot boundaries would undo consolidation of large crafting trees.
        int stack = ProductionPlanner.estimateMaxStackSize(key);
        if (stack == 1 || total <= stack && StageMetrics.durationTicks(recipe, stage.station, stage.batches)
                <= com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy.SOLO_INLINE_MAX_TICKS)
            return List.of();

        int perBatch = total / stage.batches;
        int covered = 0, emitted = 0;
        var waves = new ArrayList<RawStage>();
        for (var entry : lots.entrySet()) {
            if (!entry.getKey().matches(key) && !key.matches(entry.getKey())) continue;
            for (var lot : entry.getValue()) {
                if (lot.remaining <= 0) continue;
                covered += Math.min(total - covered, lot.remaining);
                int complete = covered / perBatch;
                if (complete == emitted) continue;
                if (complete == stage.batches && emitted == 0) return List.of();
                int batches = complete - emitted;
                var used = Map.of(key, perBatch * batches);
                var wave = new RawStage(recipe, stage.station, batches, batches * recipe.primaryOutputCount,
                        used, used, stage.requiredTools, Set.of());
                wave.keepUnmerged = true;
                waves.add(wave);
                if (complete == stage.batches) return waves;
                if (waves.size() >= limit) return List.of();
                emitted = complete;
            }
        }
        return List.of();
    }

    /**
     * 扣减单笔 FIFO 批次余量，并在扣减 {@code producerStageIdx == -1}（{@code t=0} 初始库存）批次时，
     * 同步核销离散满流体容器与初始虚拟 {@code fluid:<name>} 批次之间的双向镜像份额。
     */
    /**
     * 预先从 {@code producerStageIdx == -1} 的初始虚拟 {@code fluid:<name>} 批次中剥离全计划已被净消耗为固体物品的初始离散容器镜像毫桶数，
     * 消除后序遍历中父阶段晚于子阶段结算造成的初始镜像抢扣与 {@code dependsOn} 漏边。
     */
    private static void preDeductSolidDedicatedInitialMirrors(List<RawStage> rawStages,
                                                              Map<ItemKey, List<LotEntry>> lots,
                                                              Map<ItemKey, Integer> initMirroredLots) {
        if (rawStages == null || rawStages.isEmpty() || initMirroredLots == null || initMirroredLots.isEmpty()) {
            return;
        }
        for (Map.Entry<ItemKey, Integer> me : new ArrayList<>(initMirroredLots.entrySet())) {
            ItemKey ck = me.getKey();
            int mCnt = me.getValue() != null ? me.getValue() : 0;
            if (ck == null || mCnt <= 0) continue;
            long totalConsumed = 0L;
            long totalProduced = 0L;
            for (RawStage rs : rawStages) {
                Map<ItemKey, Integer> resMap = (rs.plannerReservedInputs != null && !rs.plannerReservedInputs.isEmpty())
                        ? rs.plannerReservedInputs : rs.consumedInputs;
                for (Map.Entry<ItemKey, Integer> req : resMap.entrySet()) {
                    ItemKey rk = req.getKey();
                    int rv = req.getValue() != null ? req.getValue() : 0;
                    if (rk != null && rv > 0 && !rk.isFluid() && !rk.isSmelteryFluid()
                            && (ck.matches(rk) || rk.matches(ck))) {
                        totalConsumed += rv;
                    }
                }
                ItemKey out = rs.recipe.primaryOutput;
                if (out != null && !out.isFluid() && !out.isSmelteryFluid()
                        && (ck.matches(out) || out.matches(ck))) {
                    totalProduced += Math.max(1, rs.expectedOutputCount);
                }
                for (RecipeStep.ItemAmount ex : RecipeSearch.resolveActualExtraOutputs(
                        rs.recipe, Math.max(1, rs.batches), rs.consumedInputs)) {
                    if (ex != null && ex.item != null && ex.count > 0
                            && !ex.item.isFluid() && !ex.item.isSmelteryFluid()
                            && (ck.matches(ex.item) || ex.item.matches(ck))) {
                        totalProduced += ex.count;
                    }
                }
            }
            long netInitialSolidUsed = Math.max(0L, totalConsumed - totalProduced);
            int dedicatedMirrored = (int) Math.min((long) mCnt, netInitialSolidUsed);
            if (dedicatedMirrored <= 0) continue;
            initMirroredLots.put(ck, mCnt - dedicatedMirrored);
            ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
            if (info == null || info.fluidName == null || info.fluidName.isEmpty()) continue;
            long fluidToDeduct = (long) dedicatedMirrored * (long) Math.max(1, info.amountMb);
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                if (fluidToDeduct <= 0L) break;
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry fl : e.getValue()) {
                        if (fluidToDeduct <= 0L) break;
                        if (fl.producerStageIdx == -1 && fl.remaining > 0) {
                            int d = (int) Math.min((long) fl.remaining, fluidToDeduct);
                            fl.remaining -= d;
                            fluidToDeduct -= (long) d;
                        }
                    }
                }
            }
        }
    }

    private static void consumeLotWithInitialMirror(Map<ItemKey, List<LotEntry>> lots,
                                                    Map<ItemKey, Integer> initMirroredLots,
                                                    ItemKey lotKey,
                                                    LotEntry lot,
                                                    int take) {
        if (lot == null || take <= 0) {
            return;
        }
        int prevRem = lot.remaining;
        lot.remaining = Math.max(0, prevRem - take);
        if (lot.producerStageIdx != -1 || lotKey == null || initMirroredLots == null || initMirroredLots.isEmpty()) {
            return;
        }
        if (lotKey.isFluid()) {
            String wantFluid = ItemKeyAdapter.MatchLogic.normalizeFluidName(lotKey.getFluidName());
            if (wantFluid == null || wantFluid.isEmpty()) {
                return;
            }
            int remainingInitFluid = 0;
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && wantFluid.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry le : e.getValue()) {
                        if (le.producerStageIdx == -1 && le.remaining > 0) {
                            remainingInitFluid += le.remaining;
                        }
                    }
                }
            }
            long totalMirroredMb = 0L;
            List<ItemKey> matchingContainers = null;
            for (Map.Entry<ItemKey, Integer> e : initMirroredLots.entrySet()) {
                ItemKey ck = e.getKey();
                int mCnt = e.getValue() != null ? e.getValue() : 0;
                if (ck == null || mCnt <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                if (info != null && wantFluid.equals(info.fluidName)) {
                    totalMirroredMb += (long) mCnt * (long) Math.max(1, info.amountMb);
                    if (matchingContainers == null) matchingContainers = new ArrayList<>(4);
                    matchingContainers.add(ck);
                }
            }
            long excessMb = totalMirroredMb - (long) remainingInitFluid;
            if (excessMb <= 0L || matchingContainers == null) {
                return;
            }
            for (ItemKey ck : matchingContainers) {
                if (excessMb <= 0L) break;
                int mCnt = initMirroredLots.getOrDefault(ck, 0);
                if (mCnt <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                int unitMb = info != null ? Math.max(1, info.amountMb) : 1000;
                int deduct = (int) Math.min((long) mCnt, (excessMb + (long) unitMb - 1L) / (long) unitMb);
                if (deduct > 0) {
                    initMirroredLots.put(ck, mCnt - deduct);
                    List<LotEntry> cLots = lots.get(ck);
                    if (cLots != null) {
                        int remDeduct = deduct;
                        for (LotEntry cl : cLots) {
                            if (remDeduct <= 0) break;
                            if (cl.producerStageIdx == -1 && cl.remaining > 0) {
                                int d = Math.min(cl.remaining, remDeduct);
                                cl.remaining -= d;
                                remDeduct -= d;
                            }
                        }
                    }
                    excessMb -= (long) deduct * (long) unitMb;
                }
            }
            return;
        }
        if (!lotKey.isSmelteryFluid()) {
            int mirroredBefore = initMirroredLots.getOrDefault(lotKey, 0);
            if (mirroredBefore <= 0 || mirroredBefore <= lot.remaining) {
                return;
            }
            int mirroredConsumed = mirroredBefore - lot.remaining;
            initMirroredLots.put(lotKey, lot.remaining);
            ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(lotKey);
            if (info == null || info.fluidName == null || info.fluidName.isEmpty()) {
                return;
            }
            long fluidToDeduct = (long) mirroredConsumed * (long) Math.max(1, info.amountMb);
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                if (fluidToDeduct <= 0L) break;
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry fl : e.getValue()) {
                        if (fluidToDeduct <= 0L) break;
                        if (fl.producerStageIdx == -1 && fl.remaining > 0) {
                            int d = (int) Math.min((long) fl.remaining, fluidToDeduct);
                            fl.remaining -= d;
                            fluidToDeduct -= (long) d;
                        }
                    }
                }
            }
        }
    }

    /** 解析原始阶段所归属的物理匠魂冶炼炉控制器坐标（熔化/炉内合金取站点自身坐标，浇铸台/浇铸盆取关联冶炼炉坐标）。 */
    private static BlockPos3 resolveRawStageSmelteryPos(RawStage r) {
        if (r == null || r.station == null || r.recipe == null) return null;
        RecipeStep.Kind k = r.recipe.kind;
        if (k == RecipeStep.Kind.TIC_CASTING_TABLE || k == RecipeStep.Kind.TIC_CASTING_BASIN) {
            return r.station.getLinkedSmelteryPos();
        }
        if (k == RecipeStep.Kind.TIC_SMELTERY_MELT || k == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            return r.station.pos;
        }
        return null;
    }

    private static Integer findToolProducer(Map<ItemKey, Integer> toolProducer, ItemKey tool) {
        Integer exact = toolProducer.get(tool);
        if (exact != null) return exact;
        for (Map.Entry<ItemKey, Integer> e : toolProducer.entrySet()) {
            if (e.getKey().matches(tool) || tool.matches(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }
}
