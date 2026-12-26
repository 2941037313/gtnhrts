package com.gtnhrts.rts.autocore.transfer.recovery;

import com.gtnhrts.rts.api.storage.*;
import java.util.*;

/** Immutable recovery evidence supplied by a durable P042/P043 owner; absent facts stay absent. */
public record TransferRecoveryRecord(String intentId, TransferPlan plan, TransferRecoveryBaseline baseline,
        List<TransferReceipt> receipts, Set<Integer> sentSteps, long lastProgressTick) {
    public TransferRecoveryRecord {
        Objects.requireNonNull(intentId, "intentId");
        if (intentId.isBlank() || intentId.length() > 128) throw new IllegalArgumentException("intentId");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(receipts, "receipts");
        Objects.requireNonNull(sentSteps, "sentSteps");
        if (lastProgressTick < 0L) throw new IllegalArgumentException("lastProgressTick");
        LinkedHashSet<Integer> sent = new LinkedHashSet<>();
        for (Integer step : sentSteps) {
            if (step == null || step < 0 || step >= plan.steps().size()) throw new IllegalArgumentException("sent step");
            sent.add(step);
        }
        sentSteps = Collections.unmodifiableSet(sent);
        List<TransferReceipt> receiptCopy = new ArrayList<>();
        Set<Integer> receiptSteps = new HashSet<>();
        for (TransferReceipt receipt : receipts) {
            if (receipt == null) throw new IllegalArgumentException("receipt");
            int index = receipt.stepIndex();
            if (index < 0 || index >= plan.steps().size() || !sent.contains(index)
                    || !receiptSteps.add(index)) throw new IllegalArgumentException("receipt step/sent or duplicate");
            TransferStep step = plan.steps().get(index);
            if (!receipt.key().equals(step.key()) || receipt.requestedAmount() != step.amount()
                    || receipt.key().unit() != step.unit()) throw new IllegalArgumentException("receipt does not match plan step");
            receiptCopy.add(receipt);
        }
        receiptCopy.sort(Comparator.comparingInt(TransferReceipt::stepIndex));
        receipts = List.copyOf(receiptCopy);
        if (baseline != null) {
            if (baseline.source() != null && !baseline.source().id().equals(plan.from().id())) throw new IllegalArgumentException("baseline source storage");
            if (baseline.dest() != null && !baseline.dest().id().equals(plan.to().id())) throw new IllegalArgumentException("baseline dest storage");
        }
    }
}
