package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.world.BlockPos3;

import java.util.Map;

/**
 * 调度意图装配器：把 {@link com.gtnhrts.production.scheduling.IJobScheduler} 输出的纯数据工单 {@link DispatchIntent}
 * 转换为可执行的 {@link IExecutionStep} 派发动作，并同步将 {@link DecisionTrace} 的最终选择落盘至 {@link ProductionRecorder}。
 */
final class ActionAssembler {
    private ActionAssembler() {}

    /** 外层执行协调器（{@link ProductionJob}）提供的动作执行回调，保持装配层轻薄且无状态。 */
    interface Callbacks {
        void launchStage(int stageIndex);

        void visitRunningMachine(int stageIndex, boolean releaseOutput);

        void topUpSmeltery(int stageIndex, BlockPos3 smelteryPos);

        void executePrepareAheadFetch(DispatchIntent.FetchSupplies intent);

        void executeDeposit(StorageDepositAction deposit);

        void recycleCells();

        void onWaitIdle(DispatchIntent.WaitIdle wait);

        void abortBlocked(String reason);
    }

    /** 记录调度器的最终决策规则；详细候选淘汰原因由快照构建期或纯调度器轨迹补齐。 */
    static void recordSelection(ProductionRecorder recorder, DecisionTrace trace) {
        if (recorder == null || trace == null || trace.selectedRule().isEmpty()) return;
        recorder.guard(() -> recorder.selected(trace.selectedStageIndex(), trace.selectedRule()));
    }

    /** 穷举 7 种 {@link DispatchIntent} 密封工单并派发至执行协调器。 */
    static void dispatch(DispatchIntent intent, ProductionRecorder recorder, Callbacks callbacks) {
        if (intent == null || callbacks == null) return;
        DecisionTrace trace = intent.trace();
        String rule = trace != null ? trace.selectedRule() : "";
        if (intent instanceof DispatchIntent.VisitMachine visit) {
            recordSelection(recorder, trace);
            if (visit.mode() == DispatchIntent.VisitMode.LOAD) {
                callbacks.launchStage(visit.stageIndex());
            } else if (visit.mode() == DispatchIntent.VisitMode.REFILL && "SMELTERY_TOP_UP".equals(rule)) {
                callbacks.topUpSmeltery(visit.stageIndex(), visit.nextTargetHint());
            } else {
                boolean release = "RELEASE_OUTPUT".equals(rule) || "PRE_EMPTY_OUTPUT".equals(rule);
                callbacks.visitRunningMachine(visit.stageIndex(), release);
            }
        } else if (intent instanceof DispatchIntent.CraftStage craft) {
            recordSelection(recorder, trace);
            callbacks.launchStage(craft.stageIndex());
        } else if (intent instanceof DispatchIntent.FetchSupplies fetch) {
            recordSelection(recorder, trace);
            if (fetch.prepareAhead()) {
                callbacks.executePrepareAheadFetch(fetch);
            } else {
                callbacks.launchStage(fetch.primaryStageIndex());
            }
        } else if (intent instanceof DispatchIntent.DepositBag deposit) {
            recordSelection(recorder, trace);
            StorageDepositAction step = assembleDeposit(deposit);
            if (step != null) callbacks.executeDeposit(step);
        } else if (intent instanceof DispatchIntent.RecycleCells) {
            recordSelection(recorder, trace);
            callbacks.recycleCells();
        } else if (intent instanceof DispatchIntent.WaitIdle wait) {
            callbacks.onWaitIdle(wait);
        } else if (intent instanceof DispatchIntent.AbortBlocked abort) {
            recordSelection(recorder, trace);
            callbacks.abortBlocked(abort.failureReason());
        }
    }

    static StorageFetchAction assembleFetch(DispatchIntent.FetchSupplies intent,
                                            Map<ItemKey, Integer> localChestSolidReserve) {
        if (intent == null || intent.itemsToTake().isEmpty()) return null;
        StorageFetchAction fetch = new StorageFetchAction(
                intent.storagePos(), intent.itemsToTake(), intent.nextTargetHint());
        if (intent.primaryStageIndex() >= 0) {
            fetch = fetch.forStage(intent.primaryStageIndex());
        }
        if (localChestSolidReserve != null && !localChestSolidReserve.isEmpty()) {
            fetch = fetch.withReservedSolidItems(localChestSolidReserve);
        }
        return fetch;
    }

    static StorageDepositAction assembleDeposit(DispatchIntent.DepositBag intent) {
        if (intent == null) return null;
        return new StorageDepositAction(intent.storagePos(), intent.keepItems(), intent.targetFreeSlots());
    }
}
