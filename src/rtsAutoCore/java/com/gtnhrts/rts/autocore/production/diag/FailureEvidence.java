package com.gtnhrts.rts.autocore.production.diag;

import java.util.Objects;

/** Internal read-only evidence row; distinct from P057 {@code autocore.plan.core.FailureEvidence}. */
public record FailureEvidence(String orderId, int stageIndex, String stageId, String stationId, String machineRunId,
        String receiptId, String action, String code, FailureClassifier.Category category, String evidenceRef,
        long tick, String state, String dedupeKey) {
    public FailureEvidence {
        orderId = orderId == null ? "" : orderId;
        stageId = stageId == null ? "" : stageId;
        stationId = stationId == null ? "" : stationId;
        machineRunId = machineRunId == null ? "" : machineRunId;
        receiptId = receiptId == null ? "" : receiptId;
        action = action == null ? "" : action;
        code = code == null ? "" : code;
        Objects.requireNonNull(category, "category");
        evidenceRef = evidenceRef == null ? "" : evidenceRef;
        state = state == null ? "" : state;
        dedupeKey = dedupeKey == null || dedupeKey.isBlank()
                ? orderId + "|" + stageIndex + "|" + receiptId + "|" + code : dedupeKey;
        if (tick < -1) throw new IllegalArgumentException("tick");
    }
    public static FailureEvidence of(String orderId, int stageIndex, String stageId, String stationId,
            String machineRunId, String receiptId, String action, String code, String evidenceRef, long tick,
            String state) {
        return new FailureEvidence(orderId, stageIndex, stageId, stationId, machineRunId, receiptId, action,
                code, FailureClassifier.classify(code), evidenceRef, tick, state, "");
    }
}
