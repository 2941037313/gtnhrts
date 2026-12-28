package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.HashSet;
import java.util.Set;

/**
 * 模块化启发式订单调度器（{@link IJobScheduler} 默认实现，100% 纯 Java 零副作用）。
 *
 * <p>统一承载主调度循环的全部确定性决策逻辑：
 * <ol>
 *   <li>释放已停机或即将满 64 堵死的机器输出（{@code PRE_EMPTY_OUTPUT} / {@code RELEASE_OUTPUT}）；</li>
 *   <li>前置流体空单元自举（{@code CELL_BOOTSTRAP}）；</li>
 *   <li>关键路径机器续料（{@code REFILL_PRIORITY}） vs 关键路径新工序启动（{@code CRITICAL_PATH}）；</li>
 *   <li>已打开工作台零走位连续复用（{@code REUSE_OPEN_GRID}）；</li>
 *   <li>邻近就绪机器顺路收取（{@code NEARBY_COLLECT}）；</li>
 *   <li>粘性多箱连续取物工序锁定（{@code CONTINUE_FETCH}）；</li>
 *   <li>并行慢速机器优先启动与顺路收货（{@code ON_ROUTE_COLLECT} / {@code PARALLEL_START}）；</li>
 *   <li>到期运行中机器收取或补料（{@code COLLECT_OR_TOP_UP}）；</li>
 *   <li>异步多波次匠魂冶炼炉补投（{@code SMELTERY_TOP_UP}）；</li>
 *   <li>其余就绪工序派发（{@code BEST_REMAINING}）；</li>
 *   <li>机器全忙空档期提前备齐下游静态非在途原料（{@code PREPARE_AHEAD}）；</li>
 *   <li>精确等待工单（{@link DispatchIntent.WaitIdle}，附高亮候命坐标与下次唤醒时刻）。</li>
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
                && snapshot.runningMachineCount() < snapshot.maxConcurrentMachines();

        // 2. 空流体单元自举优先：避免附近储罐反复抢占制造排液单元本身的前置工序
        if (canDispatchNew && snapshot.cellBootstrapPending()
                && snapshot.stickyFetchStageIndex() <= snapshot.plan().fluidCellBootstrapStageIndex
                && bestVisit != null
                && !isBootstrap(snapshot.plan(), bestVisit.stageIndex())
                && bestVisit.stage().recipe.primaryOutput != null
                && bestVisit.stage().recipe.primaryOutput.isFluid()
                && !bestVisit.complete()) {
            SchedulingSnapshot.PendingStageView boot = pickBestReadyStage(snapshot, true, trace).first;
            if (boot != null) {
                return buildStageIntent(snapshot, boot, "CELL_BOOTSTRAP", trace);
            }
        }

        // 3. 查找已打开工作台可复用的手头工序 + 单次扫描选出全局最佳就绪工序与最佳可并行机器工序
        SchedulingSnapshot.PendingStageView openCraftStage = findOpenCraftingGridStage(snapshot);
        boolean canLaunchMachine = canDispatchNew && snapshot.freeBagSlots() > 4;
        ReadySelection selection = canDispatchNew
                ? pickBestReadyStage(snapshot, false, trace)
                : ReadySelection.EMPTY;
        SchedulingSnapshot.PendingStageView bestPending = selection.first;
        SchedulingSnapshot.PendingStageView bestMachine = selection.machine;
        long startTicks = (canLaunchMachine && bestPending != null && bestPending.bucketOrder() <= 0)
                ? bestPending.criticalPathTicks()
                : 0L;

        // 4. 关键路径续料（REFILL_PRIORITY） vs 关键路径新工序启动（CRITICAL_PATH）
        if (!snapshot.pauseNewDispatches() && !snapshot.cellBootstrapPending()
                && snapshot.stickyFetchStageIndex() < 0
                && (openCraftStage == null || openCraftStage.bucketSlotGrowth() >= 0)) {
            if (bestVisit != null && shouldRefillBeforePending(
                    bestVisit,
                    canLaunchMachine ? bestPending : null,
                    canLaunchMachine ? bestMachine : null)) {
                trace.select(bestVisit.stageIndex(), "REFILL_PRIORITY");
                return new DispatchIntent.VisitMachine(
                        bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.REFILL,
                        null, trace.build("REFILL_PRIORITY"));
            }
            if (startTicks > 0L && bestPending != null && hasEnoughFluidCellsToStart(snapshot, bestPending)) {
                return buildStageIntent(snapshot, bestPending, "CRITICAL_PATH", trace);
            }
        }

        // 5. 复用已打开的工作台窗口
        if (openCraftStage != null) {
            return buildStageIntent(snapshot, openCraftStage, "REUSE_OPEN_GRID", trace);
        }

        // 6. 顺路收取邻近就绪机器（避免舍近求远横跨基地）
        boolean deferProbe = bestVisit != null && canLaunchMachine && bestMachine != null && bestVisit.retryingProbe();
        double collectDist = bestVisit != null ? bestVisit.distanceFrom(snapshot.playerFeet()) : Double.POSITIVE_INFINITY;
        boolean readyCollectNow = bestVisit != null && !deferProbe && bestVisit.readyToCollectNow();
        if (bestVisit != null && !deferProbe) {
            if (TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(collectDist, bestVisit.workingInWorld())
                    || (snapshot.stickyFetchStageIndex() < 0
                            && TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                                    readyCollectNow, collectDist, Double.POSITIVE_INFINITY))) {
                trace.select(bestVisit.stageIndex(), "NEARBY_COLLECT");
                return new DispatchIntent.VisitMachine(
                        bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.COLLECT,
                        null, trace.build("NEARBY_COLLECT"));
            }
        }

        // 7. 粘性多箱连续取物工序锁定（CONTINUE_FETCH）
        if (canDispatchNew && snapshot.stickyFetchStageIndex() >= 0) {
            SchedulingSnapshot.PendingStageView sticky = findEligiblePendingByIndex(
                    snapshot, snapshot.stickyFetchStageIndex());
            if (sticky != null) {
                return buildStageIntent(snapshot, sticky, "CONTINUE_FETCH", trace);
            }
        }

        // 8. 优先启动并行慢速机器（含顺路零等待收货 ON_ROUTE_COLLECT）
        if (canLaunchMachine && bestMachine != null) {
            boolean consumesFluid = stageConsumesFluid(bestMachine.stage());
            boolean pureFluidProducer = bestMachine.stage().recipe.producesFluid() && !consumesFluid;
            int cpTicks = snapshot.plan().getCriticalPathTicks(bestMachine.stageIndex());
            boolean allowedPreempt = !(snapshot.emptyUniversalCells() < snapshot.cellTarget()
                    && pureFluidProducer && cpTicks < 600);
            boolean highPriorityStart = isHighPriorityParallelStage(snapshot.plan(), bestMachine.stage())
                    || bestMachine.isBootstrap(snapshot.plan())
                    || consumesFluid
                    || snapshot.runningMachineCount() < 28;
            if (allowedPreempt && highPriorityStart) {
                if (bestVisit != null && !bestMachine.isBootstrap(snapshot.plan())) {
                    double pendingDist = (bestMachine.freeStation() != null
                            && bestMachine.freeStation().pos != null
                            && snapshot.playerFeet() != null)
                            ? Math.sqrt(bestMachine.freeStation().pos.distSq(snapshot.playerFeet()))
                            : 0.0D;
                    if (TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                            readyCollectNow, collectDist, pendingDist)) {
                        trace.select(bestVisit.stageIndex(), "ON_ROUTE_COLLECT");
                        return new DispatchIntent.VisitMachine(
                                bestVisit.stageIndex(), bestVisit.station(), DispatchIntent.VisitMode.COLLECT,
                                null, trace.build("ON_ROUTE_COLLECT"));
                    }
                }
                return buildStageIntent(snapshot, bestMachine, "PARALLEL_START", trace);
            }
        }

        // 9. 访问到期的运行中机器收取成品或补料
        if (bestVisit != null) {
            DispatchIntent.VisitMode mode = bestVisit.needsTopUp()
                    ? DispatchIntent.VisitMode.REFILL
                    : (bestVisit.willSaturateOutputSlot() && !bestVisit.complete()
                            ? DispatchIntent.VisitMode.PRE_EMPTY
                            : DispatchIntent.VisitMode.COLLECT);
            trace.select(bestVisit.stageIndex(), "COLLECT_OR_TOP_UP");
            return new DispatchIntent.VisitMachine(
                    bestVisit.stageIndex(), bestVisit.station(), mode, null, trace.build("COLLECT_OR_TOP_UP"));
        }

        // 10. 异步多波次匠魂冶炼炉补投下一波原料
        if (!snapshot.pauseNewDispatches() && snapshot.readySmelteryTopUpStageIndex() >= 0) {
            trace.select(snapshot.readySmelteryTopUpStageIndex(), "SMELTERY_TOP_UP");
            return new DispatchIntent.VisitMachine(
                    snapshot.readySmelteryTopUpStageIndex(),
                    null,
                    DispatchIntent.VisitMode.REFILL,
                    snapshot.readySmelteryTopUpPos(),
                    trace.build("SMELTERY_TOP_UP"));
        }

        // 11. 派发其余已就绪工序
        if (bestPending != null) {
            return buildStageIntent(snapshot, bestPending, "BEST_REMAINING", trace);
        }

        // 12. 机器全忙空档期：提前前往箱子备好下游工序的静态非在途原料（Prepare-Ahead）
        if (!snapshot.pauseNewDispatches() && snapshot.allowPrepareAhead() && !snapshot.runningMachines().isEmpty()) {
            Set<Integer> completedIndices = collectCompletedIndices(snapshot);
            DispatchIntent.FetchSupplies prepareAhead = SupplyBatchPlanner.planIdlePrepareAhead(
                    snapshot, completedIndices, trace);
            if (prepareAhead != null) {
                return prepareAhead;
            }
        }

        // 13. 无可派发动作 -> 进入精确等待（附最近运行中机器高亮坐标与下次唤醒时刻）
        long nextWake = computeNextWakeTick(snapshot);
        BlockPos3 standby = SupplyBatchPlanner.findNearestRunningMachinePos(
                snapshot.runningMachines(), snapshot.playerFeet());
        if (standby == null) {
            standby = snapshot.readySmelteryTopUpPos();
        }
        String waitReason = snapshot.runningMachines().isEmpty() ? "NO_READY_WORK" : "WAITING_MACHINES";
        return new DispatchIntent.WaitIdle(nextWake, standby, waitReason, trace.build(waitReason));
    }

    private record ReadySelection(
            SchedulingSnapshot.PendingStageView first,
            SchedulingSnapshot.PendingStageView machine
    ) {
        static final ReadySelection EMPTY = new ReadySelection(null, null);
    }

    private static DispatchIntent buildStageIntent(SchedulingSnapshot snapshot,
                                                   SchedulingSnapshot.PendingStageView stageView,
                                                   String rule,
                                                   DecisionTrace.Builder trace) {
        trace.select(stageView.stageIndex(), rule);
        DecisionTrace builtTrace = trace.build(rule);
        WorldStation station = stageView.freeStation() != null ? stageView.freeStation() : stageView.stage().station;
        boolean readyInBag = stageView.canLoadNow();

        if (!readyInBag && !stageView.missingDeficits().isEmpty()) {
            BlockPos3 chest = selectBestChestForDeficits(snapshot, stageView.missingDeficits());
            if (chest != null) {
                BlockPos3 hint = station != null ? station.pos : null;
                return new DispatchIntent.FetchSupplies(
                        chest, stageView.missingDeficits(), stageView.stageIndex(), false, hint, builtTrace);
            }
        }
        if (stageView.stage().recipe.isCraftingRecipe()) {
            boolean reuse = stageView.openCraftingGridCandidate()
                    || (snapshot.openCraftingStationPos() != null
                            && station != null
                            && snapshot.openCraftingStationPos().equals(station.pos));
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
                continue;
            }
            if (run.prioritizeOutputRelease()) {
                return run;
            }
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

    private static ReadySelection pickBestReadyStage(SchedulingSnapshot snapshot,
                                                     boolean bootstrapOnly,
                                                     DecisionTrace.Builder trace) {
        SchedulingSnapshot.PendingStageView best = null;
        SchedulingSnapshot.PendingStageView bestMachine = null;
        for (SchedulingSnapshot.PendingStageView cand : snapshot.pendingStages()) {
            if (!cand.dependenciesComplete()) continue;
            if (bootstrapOnly && !cand.isBootstrap(snapshot.plan())) continue;
            if (cand.blockedByPowerOrTool()) continue;
            if (cand.stage().station != null && cand.freeStation() == null) continue;
            if (!cand.inputsPhysicallyAvailable()) continue;

            if (best == null || isHigherPriorityStage(cand, best)) {
                best = cand;
            }
            if (cand.stage().runsIndependently()
                    && (bestMachine == null || isHigherPriorityStage(cand, bestMachine))) {
                bestMachine = cand;
            }
        }
        return new ReadySelection(best, bestMachine);
    }

    private static SchedulingSnapshot.PendingStageView findEligiblePendingByIndex(SchedulingSnapshot snapshot,
                                                                                  int stageIndex) {
        for (SchedulingSnapshot.PendingStageView cand : snapshot.pendingStages()) {
            if (cand.stageIndex() != stageIndex) continue;
            if (!cand.dependenciesComplete()) return null;
            if ("TOOL_LOCKED".equals(cand.blockReason())) return null;
            if (cand.stage().station != null && cand.freeStation() == null) return null;
            if (!cand.inputsPhysicallyAvailable()) return null;
            return cand;
        }
        return null;
    }

    private static boolean isHigherPriorityStage(SchedulingSnapshot.PendingStageView a,
                                                 SchedulingSnapshot.PendingStageView b) {
        if (a.bucketOrder() != b.bucketOrder()) return a.bucketOrder() < b.bucketOrder();
        if (a.essential() != b.essential()) return a.essential();
        if (a.readyBranchTicks() != b.readyBranchTicks()) return a.readyBranchTicks() > b.readyBranchTicks();
        if (a.criticalPathTicks() != b.criticalPathTicks()) return a.criticalPathTicks() > b.criticalPathTicks();
        if (a.machineTicks() != b.machineTicks()) return a.machineTicks() > b.machineTicks();
        if (a.dependencyLayer() != b.dependencyLayer()) return a.dependencyLayer() < b.dependencyLayer();
        return a.candidateCost() < b.candidateCost();
    }

    private static boolean shouldRefillBeforePending(SchedulingSnapshot.RunningMachineView visit,
                                                     SchedulingSnapshot.PendingStageView bestPending,
                                                     SchedulingSnapshot.PendingStageView bestMachine) {
        if (visit.refillBranchTicks() <= 0L) return false;
        if (bestPending == null) return true;
        // 正在运转且未到炉波续料点的机器可稍候，先让另一台已备齐原料的空闲机器开机并行
        if (visit.activeControllers() > 0 && !visit.furnaceWaveDue()
                && bestMachine != null && bestMachine.canLoadNow()) {
            return false;
        }
        long pendingCritical = bestPending.bucketOrder() <= 0 ? bestPending.criticalPathTicks() : 0L;
        return visit.refillBranchTicks() >= pendingCritical;
    }

    private static boolean hasEnoughFluidCellsToStart(SchedulingSnapshot snapshot,
                                                      SchedulingSnapshot.PendingStageView pending) {
        if (!pending.stage().recipe.producesFluid()) return true;
        return stageConsumesFluid(pending.stage()) || snapshot.emptyUniversalCells() >= snapshot.cellTarget();
    }

    private static boolean stageConsumesFluid(ProductionPlan.PlannedStage stage) {
        if (stage == null || stage.consumedInputs == null) return false;
        for (var k : stage.consumedInputs.keySet()) {
            if (k != null && k.isFluid()) return true;
        }
        return false;
    }

    private static boolean isBootstrap(ProductionPlan plan, int stageIndex) {
        return plan != null && plan.fluidCellBootstrapStageIndex >= 0
                && stageIndex <= plan.fluidCellBootstrapStageIndex;
    }

    private static boolean isHighPriorityParallelStage(ProductionPlan plan, ProductionPlan.PlannedStage s) {
        if (s == null || !s.recipe.isMachineRecipe()) return false;
        if (s.station != null && s.station.type == StationType.GT_MULTIBLOCK) return true;
        return s.estimatedDurationTicks() >= LONG_OPERATION_TICKS
                || (plan != null && plan.getCriticalPathTicks(s.stageIndex) >= 400);
    }

    private static SchedulingSnapshot.PendingStageView findOpenCraftingGridStage(SchedulingSnapshot snapshot) {
        if (snapshot.openCraftingStationPos() == null || snapshot.pauseNewDispatches()) return null;
        for (SchedulingSnapshot.PendingStageView p : snapshot.pendingStages()) {
            if (p.openCraftingGridCandidate()) {
                return p;
            }
        }
        return null;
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
