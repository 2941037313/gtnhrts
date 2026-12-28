package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.IJobScheduler;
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
import java.util.Set;

/**
 * 纯 Java 统一约束状态空间规划器（{@link IJobScheduler} 实现，零外部库依赖、零 Minecraft 依赖）。
 *
 * <p>核心理念：不再把“机器排班”“64 槽预掏空”“同箱取料拼单”“闲时提前备下游料”拆成彼此割裂的手工特判，
 * 而是统一表达为：
 * <pre>
 *   SchedulingSnapshot ──► PlanningState ──► 生成候选 PlannedAction
 *                                                │
 *                                                ▼ (全部经由 List&lt;SchedulingConstraint&gt; 硬约束过滤)
 *                                         有限深度 Beam Search 推演
 *                                                │
 *                                                ▼
 *                                   取出最优路径首步 ──► DispatchIntent
 * </pre>
 *
 * <p>对于尚未建模进极简约束的 GTNH 特殊边缘场景（如流体单元自举、匠魂炉多波次补投、粘性多箱取物锁定），
 * 自动委托给兜底 {@link IJobScheduler}（默认 {@link HeuristicJobScheduler}），保证稳定性和零回归。
 */
public final class ConstraintSpacePlanner implements IJobScheduler {
    public static final int DEFAULT_BEAM_WIDTH = 4;
    public static final int DEFAULT_MAX_DEPTH = 4;

    private final List<SchedulingConstraint> constraints;
    private final IJobScheduler fallback;
    private final int beamWidth;
    private final int maxDepth;

    public ConstraintSpacePlanner() {
        this(StandardConstraints.defaults(), new HeuristicJobScheduler(), DEFAULT_BEAM_WIDTH, DEFAULT_MAX_DEPTH);
    }

    public ConstraintSpacePlanner(List<SchedulingConstraint> constraints,
                                  IJobScheduler fallback,
                                  int beamWidth,
                                  int maxDepth) {
        this.constraints = List.copyOf(Objects.requireNonNull(constraints, "constraints"));
        this.fallback = Objects.requireNonNull(fallback, "fallback");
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

    @Override
    public DispatchIntent decide(SchedulingSnapshot snapshot) {
        if (shouldDelegateToFallback(snapshot)) {
            return fallback.decide(snapshot);
        }

        DecisionTrace.Builder trace = DecisionTrace.builder();
        PlanningState initial = PlanningState.fromSnapshot(snapshot);
        int totalStages = snapshot.plan().stages.size();

        // 若所有工序已完成，直接返回空等
        if (initial.completedStages.size() >= totalStages) {
            return new DispatchIntent.WaitIdle(
                    snapshot.jobTick() + 20L, null, "ALL_STAGES_COMPLETE", trace.build("ALL_STAGES_COMPLETE"));
        }

        // 最高优先级硬约束响应：若存在必须立即释放输出或 64 槽预掏空的机器，直接发工单，无需展开搜索树
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            if (r.readyForVisit() && r.prioritizeOutputRelease()) {
                boolean preEmpty = r.willSaturateOutputSlot() && !r.complete();
                PlannedAction.CollectMachine urgent = new PlannedAction.CollectMachine(
                        r.stageIndex(), r.station(), preEmpty, false, true);
                if (isActionLegal(initial, urgent, snapshot)) {
                    String rule = urgent.ruleTag();
                    trace.select(urgent.stageIndex(), rule);
                    return urgent.toDispatchIntent(null, trace.build(rule));
                }
            }
        }

        // 状态空间 Beam Search：在满足全部硬约束的前提下向前推演 maxDepth 步
        SearchNode best = searchBestPath(initial, snapshot);
        if (best == null) {
            return fallback.decide(snapshot);
        }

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

    private SearchNode searchBestPath(PlanningState initial, SchedulingSnapshot snapshot) {
        int totalStages = snapshot.plan().stages.size();
        List<SearchNode> beam = new ArrayList<>();
        beam.add(new SearchNode(initial, null, false, 0, evaluate(initial, snapshot, false)));
        SearchNode bestOverall = null;

        for (int depth = 0; depth < maxDepth; depth++) {
            List<SearchNode> nextBeam = new ArrayList<>();
            for (SearchNode node : beam) {
                if (node.state.completedStages.size() >= totalStages) {
                    if (bestOverall == null || node.score > bestOverall.score) {
                        bestOverall = node;
                    }
                    continue;
                }

                // 1. 尝试在当前时刻执行所有满足全部硬约束的合法动作
                List<PlannedAction> legalNow = generateLegalActions(node.state, snapshot);
                for (PlannedAction action : legalNow) {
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

        // 2. 前置已完成的工序：启动机器 / 执行合成，并汇总所有就绪工序缺失的固体原料用于统一多箱取货规划
        Map<ItemKey, Integer> readyMissingAgg = new LinkedHashMap<>();
        Map<ItemKey, Integer> keyToReadyStage = new LinkedHashMap<>();
        for (ProductionPlan.PlannedStage stage : snapshot.plan().stages) {
            int idx = stage.stageIndex;
            if (state.completedStages.contains(idx) || state.runningMachines.containsKey(idx)) continue;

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
                Map<ItemKey, Integer> deficits = computeMissingSolidAndToolDeficits(state.bagStock, stage);
                for (Map.Entry<ItemKey, Integer> e : deficits.entrySet()) {
                    readyMissingAgg.merge(e.getKey(), e.getValue(), Integer::sum);
                    keyToReadyStage.putIfAbsent(e.getKey(), idx);
                }
            }
        }

        // 2b. 多箱取货候选生成：对每只命中就绪工序缺口的箱子生成同箱拼单取货动作，由搜索统一决定多箱访问顺序
        if (!readyMissingAgg.isEmpty() && !state.chestStocks.isEmpty()) {
            for (BlockPos3 chestPos : state.chestStocks.keySet()) {
                Map<ItemKey, Integer> stock = state.chestStocks.get(chestPos);
                if (stock == null || stock.isEmpty()) continue;
                int primaryStage = -1;
                Map<ItemKey, Integer> matchedDeficits = new LinkedHashMap<>();
                for (Map.Entry<ItemKey, Integer> e : readyMissingAgg.entrySet()) {
                    if (PlanningState.countMatching(stock, e.getKey()) > 0) {
                        matchedDeficits.put(e.getKey(), e.getValue());
                        if (primaryStage < 0) primaryStage = keyToReadyStage.getOrDefault(e.getKey(), -1);
                    }
                }
                if (matchedDeficits.isEmpty()) continue;
                PlannedAction.FetchFromChest fetch = buildFetchForChest(
                        state, snapshot, chestPos, matchedDeficits, primaryStage, false);
                if (fetch != null && isActionLegal(state, fetch, snapshot)) {
                    candidates.add(fetch);
                }
            }
        }

        // 3. 机器全忙空档期：若存在下游工序所需的静态非在途原料躺在箱子里，生成提前备料候选（同样受全部约束校验！）
        if (snapshot.allowPrepareAhead() && !state.runningMachines.isEmpty() && !state.chestStocks.isEmpty()) {
            Set<ItemKey> inFlightOutputs = snapshot.inFlightOrFutureStageOutputs(state.completedStages);
            Map<ItemKey, Integer> downstreamStatic = new LinkedHashMap<>();
            int primaryDownstream = -1;
            for (ProductionPlan.PlannedStage stage : snapshot.plan().stages) {
                int idx = stage.stageIndex;
                if (state.completedStages.contains(idx) || state.runningMachines.containsKey(idx)) continue;
                if (areDepsComplete(state, stage)) continue;
                Map<ItemKey, Integer> missing = computeMissingSolidAndToolDeficits(state.bagStock, stage);
                for (Map.Entry<ItemKey, Integer> e : missing.entrySet()) {
                    if (!matchesAny(e.getKey(), inFlightOutputs)) {
                        downstreamStatic.merge(e.getKey(), e.getValue(), Integer::sum);
                        if (primaryDownstream < 0) primaryDownstream = idx;
                    }
                }
            }
            if (!downstreamStatic.isEmpty() && primaryDownstream >= 0) {
                PlannedAction.FetchFromChest prepareFetch = buildBestChestFetch(
                        state, snapshot, downstreamStatic, primaryDownstream, true);
                if (prepareFetch != null && isActionLegal(state, prepareFetch, snapshot)) {
                    candidates.add(prepareFetch);
                }
            }
        }

        // 4. 主动卸货腾槽候选：当背包空槽吃紧且快照存在已核验的安全可写箱与可卸非订单杂物时，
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
                        long perBatchTicks = Math.max(1L, WorldStation.estimateDurationTicksOn(running.station(), stage.recipe, 1));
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
                long machTicks = Math.max(1L, WorldStation.estimateDurationTicksOn(ws, stage.recipe, stage.batches));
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

    /**
     * 挑选最佳箱子并顺手拼单同箱内其他未完成工序的静态原料（拼单量严格受背包槽位约束约束）。
     */
    private static PlannedAction.FetchFromChest buildBestChestFetch(PlanningState state,
                                                                    SchedulingSnapshot snapshot,
                                                                    Map<ItemKey, Integer> primaryDeficits,
                                                                    int primaryStageIdx,
                                                                    boolean prepareAhead) {
        BlockPos3 bestChest = null;
        int bestMatches = 0;
        double bestDist = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : state.chestStocks.entrySet()) {
            BlockPos3 pos = entry.getKey();
            Map<ItemKey, Integer> stock = entry.getValue();
            if (pos == null || stock == null || stock.isEmpty()) continue;
            int matches = 0;
            for (ItemKey k : primaryDeficits.keySet()) {
                if (PlanningState.countMatching(stock, k) > 0) matches++;
            }
            if (matches <= 0) continue;
            double dist = state.playerPos == null ? 0.0D : Math.sqrt(pos.distSq(state.playerPos));
            if (matches > bestMatches || (matches == bestMatches && dist < bestDist - 1.0E-6D)) {
                bestMatches = matches;
                bestDist = dist;
                bestChest = pos;
            }
        }
        if (bestChest == null) return null;
        return buildFetchForChest(state, snapshot, bestChest, primaryDeficits, primaryStageIdx, prepareAhead);
    }

    /** 针对指定箱子构建取货清单（严格受背包槽位约束，自动拼单同箱内其余未完成工序的静态非在途原料）。 */
    private static PlannedAction.FetchFromChest buildFetchForChest(PlanningState state,
                                                                   SchedulingSnapshot snapshot,
                                                                   BlockPos3 chestPos,
                                                                   Map<ItemKey, Integer> primaryDeficits,
                                                                   int primaryStageIdx,
                                                                   boolean prepareAhead) {
        Map<ItemKey, Integer> stock = state.chestStocks.get(chestPos);
        if (stock == null || stock.isEmpty()) return null;
        int minSpare = prepareAhead
                ? StandardConstraints.PREPARE_AHEAD_MIN_SPARE_SLOTS
                : StandardConstraints.REGULAR_FETCH_MIN_SPARE_SLOTS;
        int slotBudget = state.freeBagSlots - minSpare;
        if (slotBudget < 0) return null;

        Map<ItemKey, Integer> take = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : primaryDeficits.entrySet()) {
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
        if (take.isEmpty()) return null;

        // 同箱跨工序顺手拼单：在剩余空槽预算内，自动打包同箱内其余工序所需的静态非在途原料
        if (!prepareAhead && state.freeBagSlots > StandardConstraints.PREPARE_AHEAD_MIN_SPARE_SLOTS
                && primaryDeficits.entrySet().stream().allMatch(e -> take.getOrDefault(e.getKey(), 0) >= e.getValue())) {
            Set<ItemKey> inFlight = snapshot.inFlightOrFutureStageOutputs(state.completedStages);
            for (ProductionPlan.PlannedStage s : snapshot.plan().stages) {
                if (s.stageIndex == primaryStageIdx
                        || state.completedStages.contains(s.stageIndex)
                        || state.runningMachines.containsKey(s.stageIndex)) continue;
                Map<ItemKey, Integer> extraMissing = computeMissingSolidAndToolDeficits(state.bagStock, s);
                for (Map.Entry<ItemKey, Integer> req : extraMissing.entrySet()) {
                    ItemKey key = req.getKey();
                    if (matchesAny(key, inFlight)) continue;
                    int avail = PlanningState.countMatching(stock, key);
                    int alreadyTaking = take.getOrDefault(key, 0);
                    int extraAvail = avail - alreadyTaking;
                    if (extraAvail <= 0) continue;
                    int addQty = Math.min(req.getValue(), extraAvail);
                    Map<ItemKey, Integer> probe = new LinkedHashMap<>(take);
                    probe.merge(key, addQty, Integer::sum);
                    if (PlanningState.estimateAddedSlots(snapshot, state.bagStock, probe)
                            <= state.freeBagSlots - StandardConstraints.PREPARE_AHEAD_MIN_SPARE_SLOTS) {
                        take.putAll(probe);
                    }
                }
            }
        }

        return new PlannedAction.FetchFromChest(chestPos, take, primaryStageIdx, prepareAhead);
    }

    private static boolean shouldDelegateToFallback(SchedulingSnapshot snapshot) {
        if (snapshot == null || snapshot.plan() == null) return true;
        if (snapshot.cellBootstrapPending()) return true;
        if (snapshot.stickyFetchStageIndex() >= 0) return true;
        if (snapshot.readySmelteryTopUpStageIndex() >= 0) return true;
        return false;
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
            if (fetch.prepareAhead()) {
                return SupplyBatchPlanner.findSoonestFinishingMachinePos(snapshot.runningMachines());
            }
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

    private static boolean matchesAny(ItemKey candidate, Set<ItemKey> set) {
        for (ItemKey k : set) {
            if (k != null && (candidate.matches(k) || k.matches(candidate))) return true;
        }
        return false;
    }
}
