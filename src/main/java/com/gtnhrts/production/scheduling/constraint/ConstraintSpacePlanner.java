package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.SupplyBatchPlanner;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 对已筛选的候选做短程推演。只建议第一步，找不到可行路线或预算耗尽时不提供建议。
 * 依赖实收、设备占用和本趟缺口以执行层快照为准，模拟库存不回写订单。
 */
public final class ConstraintSpacePlanner {
    public static final int DEFAULT_BEAM_WIDTH = 4;
    public static final int DEFAULT_MAX_DEPTH = 4;

    private final List<SchedulingConstraint> constraints;
    private final int beamWidth;
    private final int maxDepth;

    public ConstraintSpacePlanner() {
        this(StandardConstraints.defaults(), DEFAULT_BEAM_WIDTH, DEFAULT_MAX_DEPTH);
    }

    public ConstraintSpacePlanner(List<SchedulingConstraint> constraints,
                                  int beamWidth,
                                  int maxDepth) {
        this.constraints = List.copyOf(Objects.requireNonNull(constraints, "constraints"));
        this.beamWidth = Math.max(1, beamWidth);
        this.maxDepth = Math.max(1, maxDepth);
    }

    public List<SchedulingConstraint> constraints() {
        return constraints;
    }

    /** 校验某个动作在给定状态下是否满足所有已注册硬约束。 */
    public boolean isActionLegal(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
        for (SchedulingConstraint constraint : constraints) {
            if (!constraint.isSatisfied(state, action, snapshot)) {
                return false;
            }
        }
        return true;
    }

    public DispatchIntent propose(SchedulingSnapshot snapshot, long maxNanos) {
        if (maxNanos <= 0 || !withinBudget(snapshot.plan().stages.size(), snapshot.pendingStages().size(),
                snapshot.storageSnapshots().size())) return null;
        long started = System.nanoTime();
        PlanningState initial = PlanningState.fromSnapshot(snapshot);
        SearchNode best = searchBestPath(initial, snapshot, started, maxNanos);
        if (best == null || System.nanoTime() - started >= maxNanos) return null;
        DecisionTrace.Builder trace = DecisionTrace.builder();

        if (best.firstImmediateAction != null) {
            PlannedAction chosen = best.firstImmediateAction;
            String rule = chosen.ruleTag();
            trace.select(chosen.stageIndex(), rule);
            BlockPos3 hint = resolveNextTargetHint(chosen, snapshot);
            return chosen.toDispatchIntent(hint, trace.build(rule));
        }

        // 当前时刻无任何合法即时动作（全部依赖都在等运行中机器），进入精确休眠等待
        long nextDue = initial.nextMachineDueTick();
        long wakeTick = nextDue > snapshot.jobTick() ? nextDue : snapshot.jobTick() + 20L;
        BlockPos3 standby = SupplyBatchPlanner.findNearestRunningMachinePos(
                snapshot.runningMachines(), snapshot.playerFeet());
        String waitReason = snapshot.runningMachines().isEmpty() ? "NO_READY_WORK" : "WAITING_MACHINES";
        return new DispatchIntent.WaitIdle(wakeTick, standby, waitReason, trace.build(waitReason));
    }

    private record SearchNode(
            PlanningState state,
            PlannedAction firstImmediateAction,
            boolean waitedFirst,
            int depth,
            double score
    ) {}

    /** 限制一次派工的搜索量。未展开完的分支不作为更改原决定的依据。 */
    public static boolean withinBudget(int stages, int ready, int storages) {
        return stages <= 80 && ready <= 16 && storages <= 24;
    }

    private SearchNode searchBestPath(PlanningState initial, SchedulingSnapshot snapshot, long started, long maxNanos) {
        int totalStages = snapshot.plan().stages.size();
        int remaining = 160;
        List<SearchNode> beam = new ArrayList<>();
        beam.add(new SearchNode(initial, null, false, 0, evaluate(initial, snapshot, false)));
        SearchNode bestOverall = null;

        for (int depth = 0; depth < maxDepth; depth++) {
            List<SearchNode> nextBeam = new ArrayList<>();
            for (SearchNode node : beam) {
                if (System.nanoTime() - started >= maxNanos) return null;
                if (node.state.completedStages.size() >= totalStages) {
                    if (bestOverall == null || node.score > bestOverall.score) {
                        bestOverall = node;
                    }
                    continue;
                }

                // 1. 尝试在当前时刻执行所有满足全部硬约束的合法动作
                List<PlannedAction> legalNow = generateLegalActions(node.state, snapshot);
                for (PlannedAction action : legalNow) {
                    if (--remaining < 0 || System.nanoTime() - started >= maxNanos) return null;
                    PlanningState nextState = node.state.apply(action, snapshot);
                    PlannedAction firstAction = node.depth == 0 ? action : node.firstImmediateAction;
                    boolean waited = node.waitedFirst;
                    double s = evaluate(nextState, snapshot, waited);
                    SearchNode child = new SearchNode(nextState, firstAction, waited, depth + 1, s);
                    nextBeam.add(child);
                    if (bestOverall == null || child.score > bestOverall.score) {
                        bestOverall = child;
                    }
                }

                // 2. 同时允许“等待至下一台机器到期”作为合法时间推进分支（让等待与闲时提前备料公平竞争）
                long nextDue = node.state.nextMachineDueTick();
                if (nextDue > node.state.currentTick) {
                    PlanningState waitedState = node.state.advanceTimeTo(nextDue);
                    List<PlannedAction> legalAfterWait = generateLegalActions(waitedState, snapshot);
                    if (legalAfterWait.isEmpty()) {
                        SearchNode waitOnly = new SearchNode(
                                waitedState,
                                node.firstImmediateAction,
                                node.depth == 0 || node.waitedFirst,
                                depth + 1,
                                evaluate(waitedState, snapshot, node.depth == 0 || node.waitedFirst));
                        nextBeam.add(waitOnly);
                        if (bestOverall == null || waitOnly.score > bestOverall.score) {
                            bestOverall = waitOnly;
                        }
                    } else {
                        for (PlannedAction afterAction : legalAfterWait) {
                            if (--remaining < 0 || System.nanoTime() - started >= maxNanos) return null;
                            // 收货动作在机器运行空档内可边走边等，直接从 node.state 推演避免把等待期与步行时间串行叠加
                            PlanningState base = (afterAction instanceof PlannedAction.CollectMachine)
                                    ? node.state : waitedState;
                            PlanningState afterState = base.apply(afterAction, snapshot);
                            boolean waitedFirst = node.depth == 0 || node.waitedFirst;
                            PlannedAction firstAction = waitedFirst ? null : node.firstImmediateAction;
                            double s = evaluate(afterState, snapshot, waitedFirst);
                            SearchNode child = new SearchNode(afterState, firstAction, waitedFirst, depth + 1, s);
                            nextBeam.add(child);
                            if (bestOverall == null || child.score > bestOverall.score) {
                                bestOverall = child;
                            }
                        }
                    }
                }
            }

            if (nextBeam.isEmpty()) break;
            nextBeam.sort(Comparator.comparingDouble(SearchNode::score).reversed());
            beam = nextBeam.size() > beamWidth ? new ArrayList<>(nextBeam.subList(0, beamWidth)) : nextBeam;
        }
        return bestOverall;
    }

    /** 生成当前状态下所有通过全部 {@link SchedulingConstraint} 校验的候选动作。 */
    List<PlannedAction> generateLegalActions(PlanningState state, SchedulingSnapshot snapshot) {
        List<PlannedAction> candidates = new ArrayList<>();

        // 1. 运行中机器：收货 / 预掏空 / 续料
        for (PlanningState.ActiveMachine m : state.runningMachines.values()) {
            boolean preEmpty = m.willSaturateOutputSlot() && !m.complete();
            PlannedAction.CollectMachine collect = new PlannedAction.CollectMachine(
                    m.stageIndex(), m.station(), preEmpty, m.needsTopUp(), false);
            if (isActionLegal(state, collect, snapshot)) {
                candidates.add(collect);
            }
        }

        // 2. 逐工序计算缺口。同箱搭载留给执行时的背包与收货容量核对。
        for (ProductionPlan.PlannedStage stage : snapshot.plan().stages) {
            int idx = stage.stageIndex;
            if (state.completedStages.contains(idx) || state.runningMachines.containsKey(idx)) continue;

            // 真正要执行的首步必须出现在本刻就绪清单中，不得补回被功耗、工具、占机等筛掉的工序。
            var view = state.currentTick == snapshot.jobTick() ? snapshot.pending(idx) : null;
            if (state.currentTick == snapshot.jobTick() && snapshot.completedStageIndices() != null
                    && (view == null || !view.dependenciesComplete() || !view.inputsPhysicallyAvailable()
                    || view.blockedByPowerOrTool() || stage.station != null && view.freeStation() == null)) continue;
            WorldStation station = resolveStation(snapshot, stage);
            if (stage.recipe.isCraftingRecipe()) {
                boolean reuseOpen = state.openCraftingPos != null
                        && ((station != null && state.openCraftingPos.equals(station.pos))
                                || (state.currentTick == snapshot.jobTick() && isOpenCraftingGridCandidate(snapshot, idx)));
                PlannedAction.CraftAtStation craft = new PlannedAction.CraftAtStation(idx, station, reuseOpen);
                if (isActionLegal(state, craft, snapshot)) {
                    candidates.add(craft);
                }
            } else {
                PlannedAction.LoadMachine load = new PlannedAction.LoadMachine(idx, station);
                if (isActionLegal(state, load, snapshot)) {
                    candidates.add(load);
                }
            }

            if (!state.chestStocks.isEmpty() && areDepsComplete(state, stage)) {
                // 执行层已扣除了在途、预留及本趟装不下的数量。只有未来的模拟动作才按模拟背包重算。
                var deficits = view != null ? view.missingDeficits()
                        : computeMissingSolidAndToolDeficits(state.bagStock, stage);
                if (deficits.isEmpty()) continue;
                for (BlockPos3 pos : state.chestStocks.keySet()) {
                    var fetch = buildFetchForChest(state, snapshot, pos, deficits, idx);
                    if (fetch != null && isActionLegal(state, fetch, snapshot)) candidates.add(fetch);
                }
            }
        }

        // 3. 主动卸货腾槽候选：当背包空槽吃紧且快照存在已核验的安全可写箱与可卸非订单杂物时，
        // 将 DepositToChest 纳入状态空间，使 Beam Search 可连贯规划出 “先卸货腾槽 -> 再取货/收货/合成” 多步链路
        if (snapshot.depositChestPos() != null && state.depositableBagSlots > 0 && state.freeBagSlots <= 8) {
            int targetFree = Math.min(12, state.freeBagSlots + state.depositableBagSlots);
            int expectedFreed = Math.min(state.depositableBagSlots, Math.max(0, targetFree - state.freeBagSlots));
            if (expectedFreed > 0) {
                PlannedAction.DepositToChest deposit = new PlannedAction.DepositToChest(
                        snapshot.depositChestPos(), targetFree, expectedFreed);
                if (isActionLegal(state, deposit, snapshot)) {
                    candidates.add(deposit);
                }
            }
        }

        return candidates;
    }

    /**
     * 计算当前状态的全局完工时间下界（单位：tick），融合两项经典调度下界：
     * <ol>
     *   <li><b>DAG 关键路径前向推算</b>：按拓扑序递推所有未完成工序的最早完工时刻；</li>
     *   <li><b>单机瓶颈串行负载下界（Jackson 释放时间 + 下游尾部链）</b>：对共享同一物理坐标的多道机器工序
     *       （如 3 波耐火砖共用 1 台青铜蒸汽压缩机），按最早就绪时刻串行排班，防止把串行瓶颈误判为可并行。</li>
     * </ol>
     */
    static long estimateMakespanTicks(PlanningState state, SchedulingSnapshot snapshot) {
        List<ProductionPlan.PlannedStage> stages = snapshot.plan().stages;
        int n = stages.size();
        long now = state.currentTick;
        long[] estStart = new long[n];
        long[] estFinish = new long[n];
        long[] stageDur = new long[n];
        long dagBound = now;

        Map<BlockPos3, List<Integer>> unstartedByMachine = new LinkedHashMap<>();
        Map<BlockPos3, Long> runningFinishByMachine = new LinkedHashMap<>();

        for (int i = 0; i < n; i++) {
            ProductionPlan.PlannedStage stage = stages.get(i);
            if (state.completedStages.contains(i)) {
                estStart[i] = now;
                estFinish[i] = now;
                stageDur[i] = 0L;
                continue;
            }
            PlanningState.ActiveMachine running = state.runningMachines.get(i);
            if (running != null) {
                long remFinish = Math.max(now, running.readyTick());
                if (running.willSaturateOutputSlot() && !running.complete()) {
                    int remainingAfterWave = Math.max(0, running.expectedOutput() - running.collectedOutput()
                            - com.gtnhrts.production.scheduling.MachineTimingModel.SINGLEBLOCK_OUTPUT_SLOT_CAP);
                    if (remainingAfterWave > 0) {
                        int perBatchOut = Math.max(1, stage.recipe.primaryOutputCount);
                        int remBatches = (remainingAfterWave + perBatchOut - 1) / perBatchOut;
                        long perBatchTicks = PlanningState.perBatch(snapshot, stage, running.station());
                        remFinish += remBatches * perBatchTicks + PlanningState.INTERACTION_OVERHEAD_TICKS;
                    }
                }
                estStart[i] = now;
                estFinish[i] = remFinish + PlanningState.INTERACTION_OVERHEAD_TICKS;
                stageDur[i] = Math.max(0L, estFinish[i] - now);
                dagBound = Math.max(dagBound, estFinish[i]);
                if (running.station() != null && running.station().pos != null) {
                    runningFinishByMachine.merge(running.station().pos, estFinish[i], Math::max);
                }
                continue;
            }

            long ready = now;
            for (int dep : stage.dependsOn) {
                if (dep >= 0 && dep < n) {
                    ready = Math.max(ready, estFinish[dep]);
                }
            }
            if (!state.chestStocks.isEmpty() && !computeMissingSolidAndToolDeficits(state.bagStock, stage).isEmpty()) {
                ready += PlanningState.INTERACTION_OVERHEAD_TICKS;
            }
            WorldStation ws = resolveStation(snapshot, stage);
            if (ready == now && ws != null && ws.pos != null
                    && !(stage.recipe.isCraftingRecipe() && ws.pos.equals(state.openCraftingPos))) {
                ready += state.travelTicksTo(ws.pos);
            }
            long dur;
            if (stage.runsIndependently()) {
                long machTicks = PlanningState.duration(snapshot, stage, ws);
                dur = machTicks + 2L * PlanningState.INTERACTION_OVERHEAD_TICKS;
            } else {
                boolean openReuse = stage.recipe.isCraftingRecipe() && ws != null && ws.pos != null
                        && ws.pos.equals(state.openCraftingPos);
                dur = openReuse ? (PlanningState.INTERACTION_OVERHEAD_TICKS / 2L)
                        : (2L * PlanningState.INTERACTION_OVERHEAD_TICKS);
            }
            estStart[i] = ready;
            estFinish[i] = ready + dur;
            stageDur[i] = dur;
            dagBound = Math.max(dagBound, estFinish[i]);

            if (stage.runsIndependently() && ws != null && ws.pos != null) {
                unstartedByMachine.computeIfAbsent(ws.pos, k -> new ArrayList<>()).add(i);
            }
        }

        // 单机瓶颈串行负载下界（Jackson 释放时间 + 尾部链）
        long bottleneckBound = dagBound;
        for (Map.Entry<BlockPos3, List<Integer>> entry : unstartedByMachine.entrySet()) {
            BlockPos3 pos = entry.getKey();
            List<Integer> list = entry.getValue();
            boolean hasRunning = runningFinishByMachine.containsKey(pos);
            if (list.size() < 2 && !hasRunning) continue;

            list.sort(Comparator.comparingLong((Integer idx) -> estStart[idx])
                    .thenComparing(Comparator.comparingLong((Integer idx) ->
                            snapshot.plan().criticalPathTicks(idx, 0L)).reversed()));

            long machineClock = runningFinishByMachine.getOrDefault(pos, now);
            for (int idx : list) {
                long sStart = Math.max(machineClock, estStart[idx]);
                long sEnd = sStart + stageDur[idx];
                machineClock = sEnd;
                long tail = snapshot.plan().criticalPathTicks(idx, 0L);
                bottleneckBound = Math.max(bottleneckBound, sEnd + tail);
            }
        }
        return bottleneckBound;
    }

    /**
     * 全局完工时间下界导向的状态评价函数（越高越好）：
     * <ol>
     *   <li><b>首要目标</b>：最小化 {@link #estimateMakespanTicks}（直接穿透整张 60+ 步 DAG 与单机瓶颈负载）；</li>
     *   <li><b>次要引导</b>：相同完工下界下，优先推进关键路径剩余权重大的未启动工序（鼓励在瓶颈机加工空档内
     *       主动启动并行机器、备齐下一波瓶颈前置链与静态原料）；</li>
     *   <li><b>末级平局打破</b>：偏好完成更多工序、经过更少走位耗时。</li>
     * </ol>
     */
    private static double evaluate(PlanningState state, SchedulingSnapshot snapshot, boolean waitedFirst) {
        List<ProductionPlan.PlannedStage> stages = snapshot.plan().stages;
        int totalStages = stages.size();
        int completed = state.completedStages.size();
        long estMakespan = estimateMakespanTicks(state, snapshot);
        double goalBonus = completed >= totalStages ? 1_000_000.0D : 0.0D;

        // 统计剩余工作加权量：未启动的高关键路径工序权重高，一旦开机即大幅减重，完工归零
        double remainingWorkWeight = 0.0D;
        int satisfiedStaticInputs = 0;
        for (ProductionPlan.PlannedStage s : stages) {
            if (state.completedStages.contains(s.stageIndex)) continue;
            long cp = Math.max(20L, snapshot.plan().getCriticalPathTicks(s.stageIndex));
            if (state.runningMachines.containsKey(s.stageIndex)) {
                remainingWorkWeight += cp * 0.25D;
            } else {
                remainingWorkWeight += cp + 60.0D;
                for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                    if (req.getKey() == null || req.getValue() == null || req.getValue() <= 0) continue;
                    if (PlanningState.countMatching(state.bagStock, req.getKey()) >= req.getValue()) {
                        satisfiedStaticInputs++;
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null && PlanningState.countMatching(state.bagStock, tool) >= 1) {
                        satisfiedStaticInputs++;
                    }
                }
            }
        }

        long elapsed = Math.max(0L, state.currentTick - snapshot.jobTick());
        double waitPenalty = waitedFirst ? 150.0D : 0.0D;
        return goalBonus
                - estMakespan * 100.0D
                - remainingWorkWeight * 0.25D
                + satisfiedStaticInputs * 40.0D
                - elapsed * 0.1D
                - waitPenalty;
    }

    private static PlannedAction.FetchFromChest buildFetchForChest(PlanningState state, SchedulingSnapshot snapshot,
            BlockPos3 chestPos, Map<ItemKey, Integer> primaryDeficits, int primaryStageIdx) {
        Map<ItemKey, Integer> stock = state.chestStocks.get(chestPos);
        if (stock == null || stock.isEmpty()) return null;
        int slotBudget = state.freeBagSlots - StandardConstraints.REGULAR_FETCH_MIN_SPARE_SLOTS;
        if (slotBudget < 0) return null;

        Map<ItemKey, Integer> take = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : primaryDeficits.entrySet()) {
            if (req.getKey().isFluid() || req.getKey().isSmelteryFluid()) continue;
            int avail = PlanningState.countMatching(stock, req.getKey());
            if (avail <= 0) continue;
            int want = Math.min(req.getValue(), avail);
            int spare = slotBudget - PlanningState.estimateAddedSlots(snapshot, state.bagStock, take);
            var space = snapshot.spaceFor(req.getKey(), 64);
            want = space.fit(want, spare);
            if (want <= 0) continue;
            Map<ItemKey, Integer> probe = new LinkedHashMap<>(take);
            probe.merge(req.getKey(), want, Integer::sum);
            if (PlanningState.estimateAddedSlots(snapshot, state.bagStock, probe) <= slotBudget) {
                take.putAll(probe);
            }
        }
        return take.isEmpty() ? null : new PlannedAction.FetchFromChest(chestPos, take, primaryStageIdx, false);
    }

    private static boolean isOpenCraftingGridCandidate(SchedulingSnapshot snapshot, int stageIndex) {
        for (SchedulingSnapshot.PendingStageView v : snapshot.pendingStages()) {
            if (v.stageIndex() == stageIndex && v.openCraftingGridCandidate()) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos3 resolveNextTargetHint(PlannedAction chosen, SchedulingSnapshot snapshot) {
        if (chosen instanceof PlannedAction.FetchFromChest fetch) {
            if (fetch.primaryStageIndex() >= 0 && fetch.primaryStageIndex() < snapshot.plan().stages.size()) {
                WorldStation ws = resolveStation(snapshot, snapshot.plan().stages.get(fetch.primaryStageIndex()));
                return ws != null ? ws.pos : null;
            }
        }
        return null;
    }

    private static WorldStation resolveStation(SchedulingSnapshot snapshot, ProductionPlan.PlannedStage stage) {
        for (SchedulingSnapshot.PendingStageView v : snapshot.pendingStages()) {
            if (v.stageIndex() == stage.stageIndex && v.freeStation() != null) {
                return v.freeStation();
            }
        }
        return stage.station;
    }

    private static boolean areDepsComplete(PlanningState state, ProductionPlan.PlannedStage stage) {
        for (int dep : stage.dependsOn) {
            if (!state.completedStages.contains(dep)) return false;
        }
        return true;
    }

    private static Map<ItemKey, Integer> computeMissingSolidAndToolDeficits(Map<ItemKey, Integer> bag,
                                                                            ProductionPlan.PlannedStage stage) {
        Map<ItemKey, Integer> missing = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            ItemKey k = req.getKey();
            int need = req.getValue() == null ? 0 : req.getValue();
            if (k == null || need <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
            int have = PlanningState.countMatching(bag, k);
            if (have < need) missing.put(k, need - have);
        }
        for (ItemKey tool : stage.requiredTools) {
            if (tool == null || tool.isFluid() || tool.isSmelteryFluid()) continue;
            if (PlanningState.countMatching(bag, tool) < 1) missing.putIfAbsent(tool, 1);
        }
        return missing;
    }
}
