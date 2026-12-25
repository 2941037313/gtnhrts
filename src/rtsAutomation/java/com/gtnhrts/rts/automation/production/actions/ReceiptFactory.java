package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import java.util.Objects;

/** Deterministic C05 receipt construction; no receipt is marked CONFIRMED without observed evidence. */
public final class ReceiptFactory {
    private ReceiptFactory() { }

    public static String receiptId(String orderId, int stageIndex, String runId, ReceiptKind kind, String keyOrSeq) {
        require(orderId, "orderId");
        require(runId, "runId");
        Objects.requireNonNull(kind, "kind");
        require(keyOrSeq, "keyOrSeq");
        if (stageIndex < 0) throw new IllegalArgumentException("stageIndex");
        return orderId + ":" + stageIndex + ":" + runId + ":" + kind.name() + ":" + keyOrSeq;
    }

    public static Receipt receipt(MachineActionRequest request, ReceiptKind kind, String key, int expected,
            int observed, ReceiptStatus status, String sourceRef, long observedTick, ActionEvidence evidence) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(kind, "kind");
        require(key, "key");
        require(sourceRef, "sourceRef");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(evidence, "evidence");
        if (expected < 0 || observed < 0 || observed > expected) {
            throw new IllegalArgumentException("observed must be within [0, expected]");
        }
        if (observedTick < 0) throw new IllegalArgumentException("observedTick");
        String id = receiptId(request.orderId(), request.stageIndex(), request.runId(), kind, key);
        return new Receipt(id, kind, key, expected, observed, status, sourceRef, observedTick, evidence.encode());
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name);
    }
}
