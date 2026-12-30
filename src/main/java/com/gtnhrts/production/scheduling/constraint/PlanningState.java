package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.MachineTimingModel;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 约束状态空间规划器使用的不可变世界状态（100% 纯 Java，零 Minecraft 依赖）。
 *
 * <p>统一承载所有约束判定所需的最小充分状态：
 * 当前时刻、玩家位置、背包库存与空闲格数、各箱子剩余库存、已完成工序集合、以及所有运行中机器的时间窗与 64 槽满溢状态。
 */
public final class PlanningState {
    /** 估算玩家步行速度：约 4.3 格/秒 = 0.215 格/tick。 */
    public static final double WALK_BLOCKS_PER_TICK = 0.215D;
    /** 每次交互（开箱/投料/收货/合成）的固定基础耗时估算（约 0.8 秒）。 */
    public static final long INTERACTION_OVERHEAD_TICKS = 16L;

    public record ActiveMachine(
            int stageIndex,
            WorldStation station,
            BlockPos3 pos,
            long readyTick,
            boolean willSaturateOutputSlot,
            boolean needsTopUp,
            boolean complete,
            int collectedOutput,
            int expectedOutput
    ) {
        public boolean isDueAt(long nowTick) {
            return complete || nowTick >= readyTick;
        }
    }

    public final long currentTick;
    public final BlockPos3 playerPos;
    public final int freeBagSlots;
    public final Map<ItemKey, Integer> bagStock;
    public final Map<BlockPos3, Map<ItemKey, Integer>> chestStocks;
    public final Set<Integer> completedStages;
    public final Map<Integer, ActiveMachine> runningMachines;
    public final int runningMachineCount;
    /** 当前已打开且可直接复用的工作台坐标（离开工作台执行其他交互后自动置空）。 */
    public final BlockPos3 openCraftingPos;
    /** 当前背包中可安全卸入预检箱的非订单杂物/多余容器格数。 */
    public final int depositableBagSlots;

    public PlanningState(long currentTick,
                         BlockPos3 playerPos,
                         int freeBagSlots,
                         Map<ItemKey, Integer> bagStock,
                         Map<BlockPos3, Map<ItemKey, Integer>> chestStocks,
                         Set<Integer> completedStages,
                         Map<Integer, ActiveMachine> runningMachines,
                         int runningMachineCount) {
        this(currentTick, playerPos, freeBagSlots, bagStock, chestStocks,
                completedStages, runningMachines, runningMachineCount, null, 0);
    }

    public PlanningState(long currentTick,
                         BlockPos3 playerPos,
                         int freeBagSlots,
                         Map<ItemKey, Integer> bagStock,
                         Map<BlockPos3, Map<ItemKey, Integer>> chestStocks,
                         Set<Integer> completedStages,
                         Map<Integer, ActiveMachine> runningMachines,
                         int runningMachineCount,
                         BlockPos3 openCraftingPos,
                         int depositableBagSlots) {
        this.currentTick = currentTick;
        this.playerPos = playerPos;
        this.freeBagSlots = Math.max(0, freeBagSlots);
        this.bagStock = copyMap(bagStock);
        this.chestStocks = copyNestedMap(chestStocks);
        this.completedStages = Collections.unmodifiableSet(new LinkedHashSet<>(completedStages));
        this.runningMachines = Collections.unmodifiableMap(new LinkedHashMap<>(runningMachines));
        this.runningMachineCount = Math.max(0, runningMachineCount);
        this.openCraftingPos = openCraftingPos;
        this.depositableBagSlots = Math.max(0, depositableBagSlots);
    }

    /** 从只读 {@link SchedulingSnapshot} 构建规划搜索的初始状态。 */
    public static PlanningState fromSnapshot(SchedulingSnapshot snapshot) {
        Map<Integer, ActiveMachine> running = new LinkedHashMap<>();
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            long readyTick = r.readyForVisit() ? snapshot.jobTick() : Math.max(snapshot.jobTick() + 1, r.nextCheckTick());
            // 下次核对不代表整批已完成。只有补投和预清槽才能早于整批交付时刻。
            if (!r.readyForVisit() && !r.needsTopUp() && !r.willSaturateOutputSlot())
                readyTick = Math.max(readyTick, r.estimatedFinishTick());
            running.put(r.stageIndex(), new ActiveMachine(
                    r.stageIndex(),
                    r.station(),
                    r.collectPos() != null ? r.collectPos() : (r.station() != null ? r.station().pos : null),
                    readyTick,
                    r.willSaturateOutputSlot(),
                    r.needsTopUp(),
                    r.complete(),
                    r.collectedOutput(),
                    r.stage().expectedOutputCount));
        }
        Set<Integer> completed = snapshot.resolveCompletedStages();
        return new PlanningState(
                snapshot.jobTick(),
                snapshot.playerFeet(),
                snapshot.freeBagSlots(),
                snapshot.playerStock(),
                snapshot.storageSnapshots(),
                completed,
                running,
                snapshot.runningMachineCount(),
                snapshot.openCraftingStationPos(),
                snapshot.depositableBagSlots());
    }

    /** 计算从当前位置走到目标坐标的估算耗时（tick）。 */
    public long travelTicksTo(BlockPos3 target) {
        if (playerPos == null || target == null) return 0L;
        if (WorldStation.isZeroWalkVirtualStorage(playerPos) || WorldStation.isZeroWalkVirtualStorage(target)) {
            return 0L;
        }
        double dist = Math.sqrt(playerPos.distSq(target));
        return Math.round(dist / WALK_BLOCKS_PER_TICK);
    }

    /** 判断某物理坐标上是否已有正在运行的机器占用。 */
    public boolean isStationOccupied(BlockPos3 stationPos) {
        if (stationPos == null) return false;
        for (ActiveMachine m : runningMachines.values()) {
            if (m.station() != null && stationPos.equals(m.station().pos)) {
                return true;
            }
        }
        return false;
    }

    /** 返回下一台运行中机器到期/满槽预掏空的时刻；若无运行中机器则返回 {@code -1}。 */
    public long nextMachineDueTick() {
        long earliest = Long.MAX_VALUE;
        for (ActiveMachine m : runningMachines.values()) {
            long due = Math.max(currentTick, m.readyTick());
            if (due < earliest) earliest = due;
        }
        return earliest == Long.MAX_VALUE ? -1L : earliest;
    }

    /** 快进时间到 {@code targetTick}（用于模拟等待机器跑完或到达预掏空时刻）。 */
    public PlanningState advanceTimeTo(long targetTick) {
        if (targetTick <= currentTick) return this;
        return new PlanningState(
                targetTick, playerPos, freeBagSlots, bagStock, chestStocks,
                completedStages, runningMachines, runningMachineCount,
                openCraftingPos, depositableBagSlots);
    }

    /** 已分配的机器优先沿用该配方、并行数和机位的实测耗时，未来工序才用名义耗时。 */
    static long duration(SchedulingSnapshot snapshot, ProductionPlan.PlannedStage stage, WorldStation station) {
        var view = snapshot.pending(stage.stageIndex);
        if (view != null && view.estimatedDurationTicks() > 0 && view.freeStation() == station)
            return view.estimatedDurationTicks();
        return Math.max(1L, WorldStation.estimateDurationTicksOn(station, stage.recipe, stage.batches));
    }

    static int perBatch(SchedulingSnapshot snapshot, ProductionPlan.PlannedStage stage, WorldStation station) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L,
                Math.round(duration(snapshot, stage, station) / (double) Math.max(1, stage.batches))));
    }

    /** 按纯状态转移语义模拟执行一步已通过全部约束校验的 {@link PlannedAction}。 */
    public PlanningState apply(PlannedAction action, SchedulingSnapshot snapshot) {
        if (action instanceof PlannedAction.FetchFromChest fetch) {
            long arriveTick = currentTick + travelTicksTo(fetch.chestPos()) + INTERACTION_OVERHEAD_TICKS;
            Map<ItemKey, Integer> nextBag = new LinkedHashMap<>(bagStock);
            Map<BlockPos3, Map<ItemKey, Integer>> nextChests = deepCopyNestedMap(chestStocks);
            Map<ItemKey, Integer> chest = nextChests.get(fetch.chestPos());
            int addedSlots = estimateAddedSlots(snapshot, bagStock, fetch.itemsToTake());
            for (Map.Entry<ItemKey, Integer> e : fetch.itemsToTake().entrySet()) {
                ItemKey key = e.getKey();
                int qty = e.getValue() == null ? 0 : e.getValue();
                if (key == null || qty <= 0) continue;
                nextBag.merge(key, qty, Integer::sum);
                if (chest != null) deductMatching(chest, key, qty);
            }
            return new PlanningState(
                    arriveTick, fetch.chestPos(), Math.max(0, freeBagSlots - addedSlots),
                    nextBag, nextChests, completedStages, runningMachines, runningMachineCount,
                    null, depositableBagSlots);
        }
        if (action instanceof PlannedAction.DepositToChest deposit) {
            long arriveTick = currentTick + travelTicksTo(deposit.chestPos()) + INTERACTION_OVERHEAD_TICKS;
            int freed = Math.min(depositableBagSlots, Math.max(1, deposit.expectedFreedSlots()));
            int nextFree = Math.min(36, Math.min(deposit.targetFreeSlots(), freeBagSlots + freed));
            int actualFreed = Math.max(0, nextFree - freeBagSlots);
            return new PlanningState(
                    arriveTick, deposit.chestPos(), nextFree,
                    bagStock, chestStocks, completedStages, runningMachines, runningMachineCount,
                    null, Math.max(0, depositableBagSlots - actualFreed));
        }
        if (action instanceof PlannedAction.LoadMachine load) {
            ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(load.stageIndex());
            BlockPos3 pos = load.station() != null ? load.station().pos : playerPos;
            long finishLoadTick = currentTick + travelTicksTo(pos) + INTERACTION_OVERHEAD_TICKS;
            Map<ItemKey, Integer> nextBag = new LinkedHashMap<>(bagStock);
            int freedSlots = consumeStageInputs(nextBag, stage);
            Map<Integer, ActiveMachine> nextRunning = new LinkedHashMap<>(runningMachines);

            int perBatchTicks = perBatch(snapshot, stage, load.station());
            boolean singleblockCap64 = load.station() != null && load.station().type == StationType.GT_SINGLEBLOCK;
            MachineTimingModel.WaveSchedule wave = MachineTimingModel.computeSteamWaveSchedule(
                    finishLoadTick, stage.batches, 0, stage.recipe.primaryOutputCount,
                    singleblockCap64, 1, perBatchTicks);
            long readyTick = wave.willSaturateOutputSlot()
                    ? wave.activeDeadlineTick()
                    : finishLoadTick + duration(snapshot, stage, load.station());
            nextRunning.put(load.stageIndex(), new ActiveMachine(
                    load.stageIndex(), load.station(), pos, readyTick,
                    wave.willSaturateOutputSlot(), false, false, 0, stage.expectedOutputCount));

            return new PlanningState(
                    finishLoadTick, pos, Math.min(36, freeBagSlots + freedSlots),
                    nextBag, chestStocks, completedStages, nextRunning, runningMachineCount + 1,
                    null, depositableBagSlots);
        }
        if (action instanceof PlannedAction.CollectMachine collect) {
            ActiveMachine run = runningMachines.get(collect.stageIndex());
            ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(collect.stageIndex());
            BlockPos3 pos = run != null && run.pos() != null
                    ? run.pos()
                    : (collect.station() != null ? collect.station().pos : playerPos);
            long arriveTick = currentTick + travelTicksTo(pos);
            long finishCollectTick = Math.max(arriveTick, run != null ? run.readyTick() : currentTick)
                    + INTERACTION_OVERHEAD_TICKS;

            Map<ItemKey, Integer> nextBag = new LinkedHashMap<>(bagStock);
            Map<Integer, ActiveMachine> nextRunning = new LinkedHashMap<>(runningMachines);
            Set<Integer> nextCompleted = new LinkedHashSet<>(completedStages);
            int nextRunningCount = runningMachineCount;
            boolean wave = run != null && collect.preEmpty() && run.willSaturateOutputSlot() && !run.complete();
            var cargo = collectionCargo(stage, run, wave);

            if (wave) {
                // 单方块 64 槽预掏空：收走当前满槽波次产出，机器不停火继续跑下一波
                int collectedNow = Math.min(MachineTimingModel.SINGLEBLOCK_OUTPUT_SLOT_CAP,
                        Math.max(1, run.expectedOutput() - run.collectedOutput()));
                int totalCollected = run.collectedOutput() + collectedNow;
                if (totalCollected >= run.expectedOutput()) {
                    nextRunning.remove(collect.stageIndex());
                    nextCompleted.add(collect.stageIndex());
                    nextRunningCount = Math.max(0, nextRunningCount - 1);
                } else {
                    int perBatchTicks = perBatch(snapshot, stage, run.station());
                    MachineTimingModel.WaveSchedule nextWave = MachineTimingModel.computeSteamWaveSchedule(
                            finishCollectTick, stage.batches, totalCollected, stage.recipe.primaryOutputCount,
                            true, 1, perBatchTicks);
                    long nextReady = nextWave.willSaturateOutputSlot()
                            ? nextWave.activeDeadlineTick()
                            : nextWave.waveEndTick();
                    nextRunning.put(collect.stageIndex(), new ActiveMachine(
                            run.stageIndex(), run.station(), pos, nextReady,
                            nextWave.willSaturateOutputSlot(), run.needsTopUp(), false,
                            totalCollected, run.expectedOutput()));
                }
            } else {
                // 正常完工收货：产物入包、释放机器、标记工序完成
                nextRunning.remove(collect.stageIndex());
                nextCompleted.add(collect.stageIndex());
                nextRunningCount = Math.max(0, nextRunningCount - 1);
            }
            int occupied = addCargo(snapshot, nextBag, cargo);
            return new PlanningState(
                    finishCollectTick, pos, Math.max(0, freeBagSlots - occupied),
                    nextBag, chestStocks, nextCompleted, nextRunning, nextRunningCount,
                    null, depositableBagSlots);
        }
        if (action instanceof PlannedAction.CraftAtStation craft) {
            ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(craft.stageIndex());
            BlockPos3 pos = craft.station() != null ? craft.station().pos : playerPos;
            long travel = craft.reuseOpenGrid() ? 0L : travelTicksTo(pos);
            long overhead = craft.reuseOpenGrid() ? (INTERACTION_OVERHEAD_TICKS / 2L) : INTERACTION_OVERHEAD_TICKS;
            long finishCraftTick = currentTick + travel + overhead;
            Map<ItemKey, Integer> nextBag = new LinkedHashMap<>(bagStock);
            int freedSlots = consumeStageInputs(nextBag, stage);
            int occupied = addCargo(snapshot, nextBag, collectionCargo(stage, null, false));
            Set<Integer> nextCompleted = new LinkedHashSet<>(completedStages);
            nextCompleted.add(craft.stageIndex());
            int nextFreeSlots = Math.min(36, Math.max(0, freeBagSlots + freedSlots - occupied));
            if (currentTick == snapshot.jobTick()) {
                for (SchedulingSnapshot.PendingStageView pv : snapshot.pendingStages()) {
                    if (pv.stageIndex() == craft.stageIndex() && pv.bucketSlotGrowth() < 0) {
                        nextFreeSlots = Math.min(36, Math.max(nextFreeSlots, freeBagSlots - pv.bucketSlotGrowth()));
                        break;
                    }
                }
            }
            BlockPos3 nextOpenCrafting = craft.station() != null ? craft.station().pos : openCraftingPos;
            return new PlanningState(
                    finishCraftTick, pos, nextFreeSlots,
                    nextBag, chestStocks, nextCompleted, runningMachines, runningMachineCount,
                    nextOpenCrafting, depositableBagSlots);
        }
        return this;
    }

    public static int countMatching(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || stock.isEmpty() || target == null) return 0;
        long sum = 0L;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && e.getKey().matches(target)) {
                sum += e.getValue();
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    public static int estimateAddedSlots(SchedulingSnapshot snapshot, Map<ItemKey, Integer> currentBag,
                                         Map<ItemKey, Integer> itemsToAdd) {
        if (snapshot.bagSpace().isEmpty() || !currentBag.equals(snapshot.playerStock()))
            return estimateAddedSlots(snapshot.plan(), currentBag, itemsToAdd);
        int slots = 0;
        for (var item : itemsToAdd.entrySet()) {
            var space = snapshot.spaceFor(item.getKey(), estimateStackCap(snapshot.plan(), item.getKey(), item.getValue()));
            slots += space.slots(item.getValue());
        }
        return slots;
    }

    public static int estimateAddedSlots(ProductionPlan plan,
                                         Map<ItemKey, Integer> currentBag,
                                         Map<ItemKey, Integer> itemsToAdd) {
        int added = 0;
        for (Map.Entry<ItemKey, Integer> e : itemsToAdd.entrySet()) {
            ItemKey key = e.getKey();
            int qty = e.getValue() == null ? 0 : e.getValue();
            if (key == null || qty <= 0) continue;
            int before = countMatching(currentBag, key);
            int stackCap = estimateStackCap(plan, key, qty);
            long slotsBefore = ((long) before + stackCap - 1) / stackCap;
            long slotsAfter = ((long) before + qty + stackCap - 1) / stackCap;
            added = (int) Math.min(Integer.MAX_VALUE, added + slotsAfter - slotsBefore);
        }
        return added;
    }

    private static int estimateStackCap(ProductionPlan plan, ItemKey key, int qty) {
        if (qty == 1 && plan != null && plan.stages != null) {
            for (ProductionPlan.PlannedStage s : plan.stages) {
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null && (tool.matches(key) || key.matches(tool))) return 1;
                }
            }
        }
        return 64;
    }

    /** 已经分批收走的主产物不可再次占格，最终一趟还要给副产物留空间。 */
    static Map<ItemKey, Integer> collectionCargo(ProductionPlan.PlannedStage stage, ActiveMachine run, boolean wave) {
        var cargo = new LinkedHashMap<ItemKey, Integer>();
        int remaining = run == null ? stage.expectedOutputCount : run.expectedOutput() - run.collectedOutput();
        if (wave) remaining = Math.min(remaining, MachineTimingModel.SINGLEBLOCK_OUTPUT_SLOT_CAP);
        var key = stage.recipe.primaryOutput;
        if (key != null && remaining > 0 && !key.isFluid() && !key.isSmelteryFluid()) cargo.put(key, remaining);
        if (!wave) creditExtraOutputs(cargo, stage);
        return cargo;
    }

    private static int addCargo(SchedulingSnapshot snapshot, Map<ItemKey, Integer> bag, Map<ItemKey, Integer> cargo) {
        int slots = estimateAddedSlots(snapshot, bag, cargo);
        cargo.forEach((k, count) -> bag.merge(k, count, Integer::sum));
        return slots;
    }

    private static void creditExtraOutputs(Map<ItemKey, Integer> bag, ProductionPlan.PlannedStage stage) {
        for (com.gtnhrts.production.recipe.RecipeStep.ItemAmount extra : stage.actualExtraOutputs()) {
            if (extra != null && extra.item != null && extra.count > 0
                    && !extra.item.isFluid() && !extra.item.isSmelteryFluid()) {
                bag.merge(extra.item, extra.count, Integer::sum);
            }
        }
    }

    private static int consumeStageInputs(Map<ItemKey, Integer> bag, ProductionPlan.PlannedStage stage) {
        int freedSlots = 0;
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() == null || req.getValue() == null || req.getValue() <= 0) continue;
            int before = countMatching(bag, req.getKey());
            deductMatching(bag, req.getKey(), req.getValue());
            int after = countMatching(bag, req.getKey());
            int slotsBefore = before <= 0 ? 0 : (before + 63) / 64;
            int slotsAfter = after <= 0 ? 0 : (after + 63) / 64;
            freedSlots += Math.max(0, slotsBefore - slotsAfter);
        }
        return freedSlots;
    }

    private static void deductMatching(Map<ItemKey, Integer> stock, ItemKey target, int amount) {
        int rem = amount;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (rem <= 0) break;
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (e.getKey().matches(target)) {
                int take = Math.min(rem, e.getValue());
                e.setValue(e.getValue() - take);
                rem -= take;
            }
        }
        stock.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
    }

    private static Map<ItemKey, Integer> copyMap(Map<ItemKey, Integer> src) {
        return src == null || src.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(src));
    }

    private static Map<BlockPos3, Map<ItemKey, Integer>> copyNestedMap(Map<BlockPos3, Map<ItemKey, Integer>> src) {
        if (src == null || src.isEmpty()) return Map.of();
        Map<BlockPos3, Map<ItemKey, Integer>> out = new LinkedHashMap<>(src.size());
        src.forEach((k, v) -> {
            if (k != null && v != null && !v.isEmpty()) {
                out.put(k, copyMap(v));
            }
        });
        return Collections.unmodifiableMap(out);
    }

    private static Map<BlockPos3, Map<ItemKey, Integer>> deepCopyNestedMap(Map<BlockPos3, Map<ItemKey, Integer>> src) {
        Map<BlockPos3, Map<ItemKey, Integer>> out = new LinkedHashMap<>(src.size());
        src.forEach((k, v) -> out.put(k, new LinkedHashMap<>(v)));
        return out;
    }
}
