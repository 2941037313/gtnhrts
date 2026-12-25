package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.storage.*;
import java.util.*;

/**
 * Read-only reconciliation against new observations. Existing receipts are never modified; a derived
 * UNCONFIRMED receipt can be settled only when fresh OBSERVED endpoint data shows a real increment.
 */
public final class TransferReconciler {
    public TransferResult reconcile(TransferPlan plan, List<TransferReceipt> sealedReceipts,
            List<StorageSnapshot> newObservations, long tick) {
        Objects.requireNonNull(plan, "plan"); List<TransferReceipt> sealed = List.copyOf(Objects.requireNonNull(sealedReceipts, "receipts"));
        List<StorageSnapshot> observations = List.copyOf(Objects.requireNonNull(newObservations, "observations"));
        if (tick < 0L) throw new IllegalArgumentException("tick");
        Map<StorageId, StorageSnapshot> byStorage = new HashMap<>();
        for (StorageSnapshot observation : observations) {
            if (observation == null || observation.confidence() != Confidence.OBSERVED || observation.observedAt() > tick) continue;
            byStorage.putIfAbsent(observation.id(), observation);
        }
        List<TransferReceipt> derived = new ArrayList<>();
        for (TransferReceipt receipt : sealed) {
            if (receipt.stepIndex() >= plan.steps().size() || !receipt.receiptId().equals(plan.planId() + "@" + receipt.stepIndex()))
                throw new IllegalArgumentException("foreign receipt");
            derived.add(receipt.state() == ReceiptState.UNCONFIRMED
                    ? derive(plan, plan.steps().get(receipt.stepIndex()), receipt, byStorage, tick) : receipt);
        }
        TransferResult aggregate = TransferExecutionMachine.aggregate(plan, derived, tick);
        if (derived.isEmpty() && aggregate.status() == TransferStatus.FAILED) {
            return new TransferResult(plan.planId(), TransferStatus.UNCERTAIN, List.of(), "RTS-INT-009",
                    "rts.automation.storage.transfer.result.uncertain", tick);
        }
        return aggregate;
    }
    private static TransferReceipt derive(TransferPlan plan, TransferStep step, TransferReceipt old,
            Map<StorageId, StorageSnapshot> observations, long tick) {
        if (old.state() != ReceiptState.UNCONFIRMED) return old;
        Long beforeSource = number(old.evidence().get("before_source"));
        Long beforeDest = number(old.evidence().get("before_dest"));
        if (beforeSource == null || beforeDest == null) return old;
        StorageSnapshot from = observations.get(step.from().storageId()), to = observations.get(step.to().storageId());
        if (from == null || to == null) return old;
        long afterSource = amount(from, step.from().index()), afterDest = amount(to, step.to().index());
        long sourceDelta = Math.max(0L, beforeSource - afterSource), destDelta = Math.max(0L, afterDest - beforeDest);
        if (sourceDelta == 0L && destDelta == 0L) return old;
        long requested = step.amount();
        long confirmed = Math.min(requested, Math.min(sourceDelta, destDelta));
        long lost = Math.min(requested - confirmed, Math.max(0L, sourceDelta - destDelta));
        ReceiptState state;
        if (lost > 0L) state = ReceiptState.LOST; else if (confirmed >= requested) state = ReceiptState.CONFIRMED;
        else if (confirmed > 0L) state = ReceiptState.PARTIAL; else return old;
        String error = state == ReceiptState.LOST ? "RTS-RES-012" : state == ReceiptState.PARTIAL ? "RTS-INT-015" : null;
        LinkedHashMap<String,String> evidence = new LinkedHashMap<>(old.evidence());
        evidence.put("state", state.name()); evidence.put("reconciled", "true");
        evidence.put("after_source", Long.toString(afterSource)); evidence.put("after_dest", Long.toString(afterDest));
        evidence.put("source_delta", Long.toString(sourceDelta)); evidence.put("dest_delta", Long.toString(destDelta));
        evidence.put("confirmed", Long.toString(confirmed)); evidence.put("lost", Long.toString(lost));
        evidence.put("observed_at_tick", Long.toString(tick));
        if (error == null) evidence.remove("error_code"); else evidence.put("error_code", error);
        return new TransferReceipt(old.receiptId(), old.stepIndex(), old.key(), requested, confirmed, lost, state,
                Collections.unmodifiableMap(evidence), tick);
    }
    private static Long number(String value) { try { return value == null ? null : Long.parseLong(value); } catch (NumberFormatException invalid) { return null; } }
    private static long amount(StorageSnapshot snapshot, int slotIndex) {
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) if (entry.slot().index() == slotIndex) total += entry.amount();
        return total;
    }
}
