package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;

import java.util.Map;

/**
 * 调度意图装配器：把 {@link com.gtnhrts.production.scheduling.IJobScheduler} 输出的纯数据工单 {@link DispatchIntent}
 * 转换为可执行的 {@link IExecutionStep}，并同步将 {@link DecisionTrace} 转录至 {@link ProductionRecorder}。
 */
final class ActionAssembler {
    private ActionAssembler() {}

    static void recordTrace(ProductionRecorder recorder, DecisionTrace trace) {
        if (recorder == null || trace == null) return;
        recorder.guard(() -> {
            for (DecisionTrace.ChoiceNote note : trace.choices()) {
                if ("SELECTED".equals(note.reason())) continue;
                recorder.choice(note.stageIndex(), note.reason(),
                        note.detail().isEmpty() ? null : note.detail());
            }
            if (!trace.selectedRule().isEmpty()) {
                recorder.selected(trace.selectedStageIndex(), trace.selectedRule());
            }
        });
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
