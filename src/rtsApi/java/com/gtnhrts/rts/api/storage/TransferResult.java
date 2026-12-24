package com.gtnhrts.rts.api.storage;

import java.util.List;
import java.util.Objects;

/** Receipt aggregate; confirmed parts are never rolled back, any UNCONFIRMED receipt makes it UNCERTAIN. */
public record TransferResult(
        String planId,
        TransferStatus status,
        List<TransferReceipt> receipts,
        String errorCode,
        String messageKey,
        long observedAtTick) {

    public TransferResult {
        Objects.requireNonNull(planId, "planId");
        if (planId.isEmpty()) {
            throw new IllegalArgumentException("planId must not be empty");
        }
        Objects.requireNonNull(status, "status");
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
        Objects.requireNonNull(messageKey, "messageKey");
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        for (TransferReceipt receipt : receipts) {
            if (receipt.state() == ReceiptState.UNCONFIRMED && status != TransferStatus.UNCERTAIN) {
                throw new IllegalArgumentException("an UNCONFIRMED receipt requires UNCERTAIN status");
            }
        }
    }
}
