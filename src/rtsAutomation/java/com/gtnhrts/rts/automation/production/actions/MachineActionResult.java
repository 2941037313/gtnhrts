package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import java.util.List;
import java.util.Objects;

/** Immutable receipt-driven action result; outcome is never inferred from a bare boolean. */
public record MachineActionResult(MachineActionKind kind, String actionId, ActionOutcome outcome,
        List<Receipt> receipts, String code, String messageKey, ActionEvidence evidence, long observedTick) {
    public MachineActionResult {
        Objects.requireNonNull(kind, "kind");
        if (actionId == null || actionId.isBlank()) throw new IllegalArgumentException("actionId");
        Objects.requireNonNull(outcome, "outcome");
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
        if (code == null) throw new IllegalArgumentException("code");
        if (messageKey == null || messageKey.isBlank()) throw new IllegalArgumentException("messageKey");
        Objects.requireNonNull(evidence, "evidence");
        if (observedTick < 0) throw new IllegalArgumentException("observedTick");
        if (outcome == ActionOutcome.CONFIRMED && !code.isEmpty()) {
            throw new IllegalArgumentException("confirmed outcome uses empty code");
        }
        if (outcome != ActionOutcome.CONFIRMED && code.isEmpty()) {
            throw new IllegalArgumentException("non-confirmed outcome needs a C05 code");
        }
        for (Receipt receipt : receipts) {
            if (receipt.status() == ReceiptStatus.CONFIRMED
                    && (outcome == ActionOutcome.FAILED || outcome == ActionOutcome.STALE
                    || outcome == ActionOutcome.UNCONFIRMED) && receipt.receiptId().isBlank()) {
                throw new IllegalArgumentException("receipt identity");
            }
        }
    }

    public boolean confirmed() { return outcome == ActionOutcome.CONFIRMED; }
}
