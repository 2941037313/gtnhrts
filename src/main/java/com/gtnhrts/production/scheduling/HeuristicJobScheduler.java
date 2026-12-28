package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 模块化启发式订单调度器（{@link IJobScheduler} 默认实现，100% 纯 Java 零副作用）。
 *
 * <p>将原本混杂在 {@code ProductionJob.dispatchNextAction} 中的多级分支收敛为清晰的确定性决策流水线：
 * <ol>
 *   <li>释放已停机或即将满 64 堵死的机器输出（{@code RELEASE_OUTPUT} / {@code PRE_EMPTY}）；</li>
 *   <li>前置流体空单元自举（{@code CELL_BOOTSTRAP}）；</li>
 *   <li>关键路径长耗时机器启动 vs 到期机器续料（{@code REFILL_PRIORITY} vs {@code CRITICAL_PATH}）；</li>
 *   <li>已打开工作台零走位连续复用（{@code REUSE_OPEN_GRID}）；</li>
 *   <li>邻近已完工机器顺路收取（{@code NEARBY_COLLECT}）；</li>
 *   <li>常规就绪工序派发（缺料则发 {@link DispatchIntent.FetchSupplies}，齐料则发 {@link DispatchIntent.CraftStage} 或 {@link DispatchIntent.VisitMachine}）；</li>
 *   <li>常规运行中机器到点访问（{@code COLLECT}）；</li>
 *   <li>机器全忙空档期提前备齐下游静态原料（{@code PREPARE_AHEAD}）；</li>
 *   <li>返回精确带下次唤醒时刻的 {@link DispatchIntent.WaitIdle}。</li>
 * </ol>
 */
public final class HeuristicJobScheduler implements IJobScheduler {
    public static final int LONG_OPERATION_TICKS = 160;

    @Override
    public DispatchIntent decide(SchedulingSnapshot snapshot) {
        DecisionTrace.Builder trace = DecisionTrace.builder();

        // 1. 优先处理已完工或即将塞满 64 输出槽（PRE_EMPTY）的机器，避免端口阻塞或满槽停火
        SchedulingSnapshot.RunningMachineView bestVisit = pickBestVisit(snapshot, trace);
        if (bestVisit != null && bestVisit.prioritizeOutputRelease()) {
            DispatchIntent.VisitMode mode = bestVisit.willSaturateOutputSlot() && !bestVisit.complete()
                    ? DispatchIntent.VisitMode.PRE_EMPTY
                    : DispatchIntent.VisitMode.COLLECT;
            String rule = mode == DispatchIntent.VisitMode.PRE_EMPTY ? "PRE_EMPTY_OUTPUT" : "RELEASE_OUTPUT";
            trace.select(bestVisit.stageIndex(), rule);
            return new DispatchIntent.VisitMachine(
                    bestVisit.stageIndex(), bestVisit.station(), mode, null, trace.build(rule));
        }

        boolean canDispatchNew = !snapshot.pauseNewDispatches()
                && snapshot.runningMachines().size() < snapshot.maxConcurrentMachines();

        // 2. 空流体单元自举优先：避免附近储罐反复抢占制造排液单元本身的前置工序
        if (canDispatchNew && snapshot.cellBootstrapPending()
                && snapshot.stickyFetchStageIndex() <= snapshot.plan().fluidCellBootstrapStageIndex
                && bestVisit != null
                && bestVisit.stageIndex() > snapshot.plan().fluidCellBootstrapStageIndex
                && bestVisit.stage().recipe.primaryOutput != null
                && bestVisit.stage().recipe.primaryOutput.isFluid()
                && !bestVisit.complete()) {
            SchedulingSnapshot.PendingStageView boot = pickBestReadyStage(snapshot, true, trace);
            if (boot != null) {
                return buildStageIntent(snapshot, boot, "CELL_BOOTSTRAP", trace);
            }
        }

        // 3. 检查是否可零走位复用当前已打开的工作台窗口
        SchedulingSnapshot.PendingStageView openGridStage = findOpenCraftingGridStage(snapshot);

        boolean canLaunchMachine = canDispatchNew && snapshot.freeBagSlots() > 4;
        SchedulingSnapshot.PendingStageView bestPending = canDispatchNew
                ? pickBestReadyStage(snapshot, false, trace)
                : null;
        long pendingCriticalTicks = (canLaunchMachine && bestPending != null && bestPending.bucketOrder() <= 0)
                ? bestPending.criticalPathTicks()
                : 0L;

        // 4. 关键路径续料（REFILL_PRIORITY） vs 关键路径新机器启动（CRITICAL_PATH）
        if (!snapshot.pauseNewDispatches() && !snapshot.cellBootstrapPending()
                && snapshot.stickyFetchStageIndex() < 0 && openGridStage == null) {
            if (bestVisit != null && shouldRefillBeforePending(bestVisit, canLaunchMachine ? bestPending : null)) {
                trace.select(bestVisit.stageIndex(), "REFILL_PRIORITY");
                return new DispatchIntent.VisitMachine(
                        bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.REFILL,
                        null, trace.build("REFILL_PRIORITY"));
            }
            if (bestPending != null && pendingCriticalTicks >= LONG_OPERATION_TICKS
                    && hasEnoughFluidCellsToStart(snapshot, bestPending)) {
                return buildStageIntent(snapshot, bestPending, "CRITICAL_PATH", trace);
            }
        }

        // 5. 复用已打开工作台
        if (openGridStage != null) {
            return buildStageIntent(snapshot, openGridStage, "REUSE_OPEN_GRID", trace);
        }

        // 6. 顺路收取邻近就绪机器（避免舍近求远横跨基地）
        if (bestVisit != null) {
            double collectDist = bestVisit.distanceFrom(snapshot.playerFeet());
            if (TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(collectDist, bestVisit.workingInWorld())) {
                trace.select(bestVisit.stageIndex(), "NEARBY_COLLECT");
                return new DispatchIntent.VisitMachine(
                        bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.COLLECT,
                        null, trace.build("NEARBY_COLLECT"));
            }
            double pendingDist = (bestPending != null && bestPending.freeStation() != null && snapshot.playerFeet() != null)
                    ? Math.sqrt(bestPending.freeStation().pos.distSq(snapshot.playerFeet()))
                    : Double.POSITIVE_INFINITY;
            if (TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                    bestVisit.readyToCollectNow(), collectDist, pendingDist)) {
                trace.select(bestVisit.stageIndex(), "CHAIN_COLLECT");
                return new DispatchIntent.VisitMachine(
                        bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.COLLECT,
                        null, trace.build("CHAIN_COLLECT"));
            }
        }

        // 7. 启动最佳常规就绪工序
        if (bestPending != null) {
            return buildStageIntent(snapshot, bestPending, "READY_STAGE", trace);
        }

        // 8. 访问到期的运行中机器
        if (bestVisit != null) {
            DispatchIntent.VisitMode mode = bestVisit.needsTopUp()
                    ? DispatchIntent.VisitMode.REFILL
                    : (bestVisit.willSaturateOutputSlot() && !bestVisit.complete()
                            ? DispatchIntent.VisitMode.PRE_EMPTY
                            : DispatchIntent.VisitMode.COLLECT);
            String rule = mode == DispatchIntent.VisitMode.PRE_EMPTY ? "PRE_EMPTY_OUTPUT" : "COLLECT_DUE";
            trace.select(bestVisit.stageIndex(), rule);
            return new DispatchIntent.VisitMachine(
                    bestVisit.stageIndex(), bestVisit.station(), mode, null, trace.build(rule));
        }

        // 9. 机器全忙空档期：提前前往箱子备好下游工序的静态非在途原料（Prepare-Ahead）
        Set<Integer> completedIndices = collectCompletedIndices(snapshot);
        DispatchIntent.FetchSupplies prepareAhead = SupplyBatchPlanner.planIdlePrepareAhead(
                snapshot, completedIndices, trace);
        if (prepareAhead != null) {
            return prepareAhead;
        }

        // 10. 无可派发动作 -> 进入精确等待（附最近完工机器坐标与下次检查 Tick）
        long nextWake = computeNextWakeTick(snapshot);
        BlockPos3 standby = SupplyBatchPlanner.findSoonestFinishingMachinePos(snapshot.runningMachines());
        String waitReason = snapshot.runningMachines().isEmpty() ? "NO_READY_WORK" : "WAITING_MACHINES";
        return new DispatchIntent.WaitIdle(nextWake, standby, waitReason, trace.build(waitReason));
    }

    private static DispatchIntent buildStageIntent(SchedulingSnapshot snapshot,
                                                   SchedulingSnapshot.PendingStageView stageView,
                                                   String rule,
                                                   DecisionTrace.Builder trace) {
        trace.select(stageView.stageIndex(), rule);
        DecisionTrace builtTrace = trace.build(rule);
        WorldStation station = stageView.freeStation() != null ? stageView.freeStation() : stageView.stage().station;
        boolean readyInBag = stageView.inputsInBag() || stageView.canStreamWaveFromBag();

        if (!readyInBag && !stageView.missingDeficits().isEmpty()) {
            BlockPos3 chest = selectBestChestForDeficits(snapshot, stageView.missingDeficits());
            if (chest != null) {
                BlockPos3 hint = station != null ? station.pos : null;
                return new DispatchIntent.FetchSupplies(
                        chest, stageView.missingDeficits(), stageView.stageIndex(), false, hint, builtTrace);
            }
        }
        if (stageView.stage().recipe.isCraftingRecipe()) {
            boolean reuse = snapshot.openCraftingStationPos() != null
                    && station != null
                    && snapshot.openCraftingStationPos().equals(station.pos);
            return new DispatchIntent.CraftStage(stageView.stageIndex(), station, reuse, null, builtTrace);
        }
        return new DispatchIntent.VisitMachine(
                stageView.stageIndex(), station, DispatchIntent.VisitMode.LOAD, null, builtTrace);
    }

    private static SchedulingSnapshot.RunningMachineView pickBestVisit(SchedulingSnapshot snapshot,
                                                                       DecisionTrace.Builder trace) {
        SchedulingSnapshot.RunningMachineView best = null;
        for (SchedulingSnapshot.RunningMachineView run : snapshot.runningMachines()) {
            if (!run.readyForVisit()) {
                trace.choice(run.stageIndex(), "VISIT_NOT_DUE");
                continue;
            }
            if (run.prioritizeOutputRelease()) {
                return run;
            }
            trace.choice(run.stageIndex(), "VISIT_CANDIDATE",
                    "score=" + run.collectPriorityScore() + ",refill=" + run.refillBranchTicks());
            if (best == null || isBetterVisit(run, best)) {
                best = run;
            }
        }
        return best;
    }

    private static boolean isBetterVisit(SchedulingSnapshot.RunningMachineView cand,
                                         SchedulingSnapshot.RunningMachineView cur) {
        if (cand.stoppedRefill() != cur.stoppedRefill()) return cand.stoppedRefill();
        if (cand.refillBranchTicks() != cur.refillBranchTicks()) return cand.refillBranchTicks() > cur.refillBranchTicks();
        return cand.collectPriorityScore() < cur.collectPriorityScore();
    }

    private static SchedulingSnapshot.PendingStageView pickBestReadyStage(SchedulingSnapshot snapshot,
                                                                          boolean bootstrapOnly,
                                                                          DecisionTrace.Builder trace) {
        SchedulingSnapshot.PendingStageView best = null;
        for (SchedulingSnapshot.PendingStageView cand : snapshot.pendingStages()) {
            if (!cand.dependenciesComplete()) continue;
            if (bootstrapOnly && !cand.isBootstrap(snapshot.plan())) continue;
            if (cand.blockedByPowerOrTool()) {
                trace.choice(cand.stageIndex(), cand.blockReason().isEmpty() ? "BLOCKED" : cand.blockReason());
                continue;
            }
            if (cand.stage().station != null && cand.freeStation() == null) {
                trace.choice(cand.stageIndex(), "NO_STATION");
                continue;
            }
            if (!cand.inputsPhysicallyAvailable()) {
                trace.choice(cand.stageIndex(), "MISSING_STOCK");
                continue;
            }
            trace.choice(cand.stageIndex(), "STAGE_CANDIDATE", "cp=" + cand.criticalPathTicks());
            if (best == null || isHigherPriorityStage(cand, best)) {
                best = cand;
            }
        }
        return best;
    }

    private static boolean isHigherPriorityStage(SchedulingSnapshot.PendingStageView a,
                                                 SchedulingSnapshot.PendingStageView b) {
        if (a.bucketOrder() != b.bucketOrder()) return a.bucketOrder() < b.bucketOrder();
        if (a.essential() != b.essential()) return a.essential();
        long aReady = (a.inputsInBag() || a.canStreamWaveFromBag()) ? a.criticalPathTicks() : 0L;
        long bReady = (b.inputsInBag() || b.canStreamWaveFromBag()) ? b.criticalPathTicks() : 0L;
        if (aReady != bReady) return aReady > bReady;
        if (a.criticalPathTicks() != b.criticalPathTicks()) return a.criticalPathTicks() > b.criticalPathTicks();
        long aOwn = a.stage().runsIndependently() ? a.estimatedDurationTicks() : 0L;
        long bOwn = b.stage().runsIndependently() ? b.estimatedDurationTicks() : 0L;
        if (aOwn != bOwn) return aOwn > bOwn;
        if (a.dependencyLayer() != b.dependencyLayer()) return a.dependencyLayer() < b.dependencyLayer();
        return a.candidateCost() < b.candidateCost();
    }

    private static boolean shouldRefillBeforePending(SchedulingSnapshot.RunningMachineView visit,
                                                     SchedulingSnapshot.PendingStageView pending) {
        if (visit.refillBranchTicks() <= 0L) return false;
        if (pending == null) return true;
        if (visit.stoppedRefill()) return true;
        long pendingReady = (pending.inputsInBag() || pending.canStreamWaveFromBag())
                ? pending.criticalPathTicks() : 0L;
        return visit.refillBranchTicks() >= Math.max(pendingReady, pending.criticalPathTicks());
    }

    private static boolean hasEnoughFluidCellsToStart(SchedulingSnapshot snapshot,
                                                      SchedulingSnapshot.PendingStageView pending) {
        if (!pending.stage().recipe.producesFluid()) return true;
        boolean consumesFluid = pending.stage().consumedInputs.keySet().stream().anyMatch(k -> k != null && k.isFluid());
        return consumesFluid || snapshot.emptyUniversalCells() >= snapshot.cellTarget();
    }

    private static SchedulingSnapshot.PendingStageView findOpenCraftingGridStage(SchedulingSnapshot snapshot) {
        BlockPos3 openPos = snapshot.openCraftingStationPos();
        if (openPos == null || snapshot.pauseNewDispatches()) return null;
        return snapshot.pendingStages().stream()
                .filter(p -> p.dependenciesComplete()
                        && p.inputsInBag()
                        && p.stage().recipe.isCraftingRecipe()
                        && p.freeStation() != null
                        && openPos.equals(p.freeStation().pos))
                .min(Comparator.comparingDouble(SchedulingSnapshot.PendingStageView::candidateCost))
                .orElse(null);
    }

    private static BlockPos3 selectBestChestForDeficits(SchedulingSnapshot snapshot,
                                                        java.util.Map<com.gtnhrts.production.recipe.ItemKey, Integer> deficits) {
        BlockPos3 best = null;
        int bestMatches = 0;
        double bestDist = Double.MAX_VALUE;
        for (var entry : snapshot.storageSnapshots().entrySet()) {
            BlockPos3 pos = entry.getKey();
            var stock = entry.getValue();
            int matches = 0;
            for (var req : deficits.entrySet()) {
                if (req.getValue() != null && req.getValue() > 0
                        && stock.entrySet().stream().anyMatch(s -> s.getValue() > 0 && s.getKey().matches(req.getKey()))) {
                    matches++;
                }
            }
            if (matches <= 0) continue;
            double dist = (snapshot.playerFeet() == null || WorldStation.isZeroWalkVirtualStorage(pos))
                    ? 0.0D : Math.sqrt(pos.distSq(snapshot.playerFeet()));
            if (matches > bestMatches || (matches == bestMatches && dist < bestDist - 1.0E-6D)) {
                bestMatches = matches;
                bestDist = dist;
                best = pos;
            }
        }
        return best;
    }

    private static Set<Integer> collectCompletedIndices(SchedulingSnapshot snapshot) {
        Set<Integer> activeOrPending = new HashSet<>();
        for (var r : snapshot.runningMachines()) activeOrPending.add(r.stageIndex());
        for (var p : snapshot.pendingStages()) activeOrPending.add(p.stageIndex());
        Set<Integer> completed = new HashSet<>();
        for (ProductionPlan.PlannedStage s : snapshot.plan().stages) {
            if (!activeOrPending.contains(s.stageIndex)) completed.add(s.stageIndex);
        }
        return completed;
    }

    private static long computeNextWakeTick(SchedulingSnapshot snapshot) {
        long earliest = snapshot.jobTick() + 20L;
        boolean any = false;
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            long candidate = Math.max(snapshot.jobTick() + 1L, r.nextCheckTick());
            if (!any || candidate < earliest) {
                earliest = candidate;
                any = true;
            }
        }
        return earliest;
    }
}
