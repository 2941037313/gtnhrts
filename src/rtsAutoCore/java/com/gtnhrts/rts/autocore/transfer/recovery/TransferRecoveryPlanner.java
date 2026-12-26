package com.gtnhrts.rts.autocore.transfer.recovery;

import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/**
 * Stateless deterministic recovery reconciler. Final receipts take precedence, unknown observations
 * never imply zero, and unconfirmed residual is never offered as retryable work.
 */
public final class TransferRecoveryPlanner {
    private static final String KEY_PREFIX = "rts.automation.storage.recovery.";
    public TransferRecoveryReport reconcile(TransferRecoveryRequest request) {
        Objects.requireNonNull(request, "request");
        return reconcile(request.record(), request.sourceNow(), request.destNow(), request.nowTick(), TransferRecoveryPolicy.standard());
    }
    public TransferRecoveryReport reconcile(TransferRecoveryRequest request, TransferRecoveryPolicy policy) {
        Objects.requireNonNull(request, "request"); Objects.requireNonNull(policy, "policy");
        return reconcile(request.record(), request.sourceNow(), request.destNow(), request.nowTick(), policy);
    }
    public TransferRecoveryReport reconcile(TransferRecoveryRecord record, StorageSnapshot sourceNow,
            StorageSnapshot destNow, long nowTick, TransferRecoveryPolicy policy) {
        Objects.requireNonNull(record, "record"); Objects.requireNonNull(policy, "policy");
        if (nowTick < record.lastProgressTick()) throw new IllegalArgumentException("clock rewind");
        TransferPlan plan = record.plan();
        String recoveryId = record.intentId() + "@" + nowTick + ":" + (sourceNow == null ? 0L : sourceNow.observedAt())
                + "/" + (destNow == null ? 0L : destNow.observedAt());
        if (plan.steps().size() > policy.maxSteps()) {
            TransferRecoveryDiagnostic diag = new TransferRecoveryDiagnostic("RTS-RES-015", KEY_PREFIX + "diag.recordLimit",
                    Map.of("limit", Integer.toString(policy.maxSteps())));
            return new TransferRecoveryReport(recoveryId, record.intentId(), TransferRecoveryStatus.NEEDS_ATTENTION, List.of(),
                    List.of(diag), RecoveryNextAction.AWAIT_PLAYER_ATTENTION, false, List.of(), nowTick);
        }
        String srcIssue = snapshotIssue(sourceNow, plan.from().id(), record.lastProgressTick(), nowTick);
        String dstIssue = snapshotIssue(destNow, plan.to().id(), record.lastProgressTick(), nowTick);
        boolean freshGood = srcIssue == null && dstIssue == null;
        TransferRecoveryBaseline baseline = record.baseline();
        String baselineIssue = null;
        if (baseline == null || baseline.source() == null || baseline.dest() == null) baselineIssue = "RTS-RES-001";
        else {
            if (baseline.capturedAtTick() > record.lastProgressTick()) baselineIssue = "RTS-RES-001";
            else {
                String bs = baselineSnapshotIssue(baseline.source(), plan.from().id(), record.lastProgressTick());
                String bd = baselineSnapshotIssue(baseline.dest(), plan.to().id(), record.lastProgressTick());
                baselineIssue = bs != null ? bs : bd;
            }
        }
        boolean baselineGood = baselineIssue == null;
        Map<Integer, TransferReceipt> receiptByStep = new HashMap<>();
        for (TransferReceipt r : record.receipts()) receiptByStep.put(r.stepIndex(), r);
        Map<String, Long> remainingSource = new HashMap<>(), remainingDest = new HashMap<>();
        List<TransferStepVerdict> verdicts = new ArrayList<>();
        List<TransferRecoveryDiagnostic> diagnostics = new ArrayList<>();
        Set<String> seenDiagnostics = new HashSet<>();
        List<Integer> retryableIndexes = new ArrayList<>();
        boolean lostAny = false, unconfirmedAny = false, retryableAny = false, allConfirmed = true;
        for (int i = 0; i < plan.steps().size(); i++) {
            TransferStep step = plan.steps().get(i);
            long requested = step.amount();
            if (!record.sentSteps().contains(i)) {
                allConfirmed = false;
                Map<String,String> ev = baseEvidence(i, requested, 0L, 0L, 0L, requested, "NOT_SENT");
                TransferStepVerdict verdict = new TransferStepVerdict(i, StepReconciliation.NOT_SENT, requested, 0L, 0L, 0L, requested, null, ev);
                verdicts.add(verdict); retryableAny = true; retryableIndexes.add(i); continue;
            }
            TransferReceipt receipt = receiptByStep.get(i);
            if (receipt != null && receipt.state() == ReceiptState.CONFIRMED) {
                if (freshGood && baselineGood) { consumeSource(remainingSource, baseline.source(), sourceNow, step, requested); consumeDest(remainingDest, baseline.dest(), destNow, step, requested); }
                Map<String,String> ev = withReceipt(baseEvidence(i, requested, requested, 0L, 0L, 0L, "CONFIRMED", receipt), receipt);
                verdicts.add(new TransferStepVerdict(i, StepReconciliation.CONFIRMED, requested, requested, 0L, 0L, 0L, null, ev)); continue;
            }
            allConfirmed = false;
            if (receipt != null && receipt.state() == ReceiptState.CANCELLED) {
                String code = evidenceCode(receipt.evidence());
                Map<String,String> ev = withReceipt(baseEvidence(i, requested, 0L, 0L, 0L, requested, "NOT_SENT", receipt), receipt);
                TransferStepVerdict verdict = new TransferStepVerdict(i, StepReconciliation.NOT_SENT, requested, 0L, 0L, 0L, requested, code, ev);
                verdicts.add(verdict); retryableAny = true; retryableIndexes.add(i);
                addDiagnostic(diagnostics, seenDiagnostics, code, i, "cancelled"); continue;
            }
            boolean infer = receipt == null || receipt.state() == ReceiptState.UNCONFIRMED;
            if (!infer && receipt != null && (receipt.state() == ReceiptState.PARTIAL || receipt.state() == ReceiptState.LOST)) {
                long consumedS = 0L, consumedD = 0L;
                if (freshGood && baselineGood) {
                    consumedS = consumeSource(remainingSource, baseline.source(), sourceNow, step, requested);
                    consumedD = consumeDest(remainingDest, baseline.dest(), destNow, step, requested);
                }
                long confirmed = Math.min(requested, receipt.confirmedAmount());
                long lost = Math.min(requested - confirmed, receipt.lostAmount());
                String code = lost > 0L ? "RTS-RES-012" : null;
                if (receipt.state() == ReceiptState.PARTIAL && freshGood && baselineGood && lost == 0L) {
                    long derived = Math.min(requested - confirmed, Math.max(0L, consumedS - Math.max(confirmed, consumedD)));
                    if (derived > 0L) { lost = derived; code = "RTS-RES-012"; }
                }
                long retryable = Math.max(0L, requested - confirmed - lost);
                StepReconciliation state = confirmed >= requested ? StepReconciliation.CONFIRMED
                        : (confirmed == 0L && lost > 0L ? StepReconciliation.LOST : StepReconciliation.PARTIAL);
                if (state == StepReconciliation.CONFIRMED) code = null;
                Map<String,String> ev = withReceipt(baseEvidence(i, requested, confirmed, lost, 0L, retryable, state.name(), receipt), receipt);
                ev = addDeltaEvidence(ev, baselineGood && freshGood, consumedS, consumedD);
                verdicts.add(new TransferStepVerdict(i, state, requested, confirmed, lost, 0L, retryable, code, ev));
                if (lost > 0L) lostAny = true;
                if (retryable > 0L) { retryableAny = true; retryableIndexes.add(i); }
                addDiagnostic(diagnostics, seenDiagnostics, code, i, lost > 0L ? "lost" : "partial"); continue;
            }
            // Sent step without a final receipt (or an UNCONFIRMED receipt): infer strictly from captured baseline.
            if (!freshGood || !baselineGood) {
                String code = firstIssue(srcIssue, dstIssue, baselineIssue);
                long unconfirmed = requested;
                Map<String,String> ev = baseEvidence(i, requested, 0L, 0L, unconfirmed, 0L, "UNCONFIRMED");
                if (receipt != null) ev = withReceipt(ev, receipt);
                ev = new LinkedHashMap<>(ev); ev.put("source_issue", issueName(srcIssue));
                ev.put("dest_issue", issueName(dstIssue));
                ev.put("baseline_issue", issueName(baselineIssue));
                verdicts.add(new TransferStepVerdict(i, StepReconciliation.UNCONFIRMED, requested, 0L, 0L, unconfirmed, 0L, code, ev));
                unconfirmedAny = true; addDiagnostic(diagnostics, seenDiagnostics, code, i, baselineIssue != null ? "baseline_missing" : "unknown"); continue;
            }
            long consumedS = consumeSource(remainingSource, baseline.source(), sourceNow, step, requested);
            long consumedD = consumeDest(remainingDest, baseline.dest(), destNow, step, requested);
            long confirmed, lost, unconfirmed; String code = null; StepReconciliation state;
            if (consumedS == 0L && consumedD > 0L) {
                confirmed = 0L; lost = 0L; unconfirmed = requested; state = StepReconciliation.UNCONFIRMED; code = "RTS-RES-017";
            } else {
                confirmed = Math.min(requested, Math.min(consumedS, consumedD));
                lost = Math.min(requested - confirmed, Math.max(0L, consumedS - confirmed));
                unconfirmed = requested - confirmed - lost;
                if (unconfirmed > 0L) { state = StepReconciliation.UNCONFIRMED; code = lost > 0L ? "RTS-RES-012" : (receipt != null ? "RTS-RES-001" : "RTS-RES-012"); }
                else if (confirmed >= requested) { state = StepReconciliation.CONFIRMED; code = null; }
                else if (confirmed == 0L && lost > 0L) { state = StepReconciliation.LOST; code = "RTS-RES-012"; }
                else { state = StepReconciliation.PARTIAL; code = lost > 0L ? "RTS-RES-012" : null; }
            }
            long retryable = 0L;
            Map<String,String> ev = baseEvidence(i, requested, confirmed, lost, unconfirmed, retryable, state.name());
            if (receipt != null) ev = withReceipt(ev, receipt);
            ev = addDeltaEvidence(ev, true, consumedS, consumedD);
            verdicts.add(new TransferStepVerdict(i, state, requested, confirmed, lost, unconfirmed, retryable, code, ev));
            if (lost > 0L) lostAny = true; if (unconfirmed > 0L) unconfirmedAny = true;
            addDiagnostic(diagnostics, seenDiagnostics, code, i, code == null ? "confirmed" : "unconfirmed");
        }
        boolean allVerdictsConfirmed = !verdicts.isEmpty()
                && verdicts.stream().allMatch(v -> v.state() == StepReconciliation.CONFIRMED);
        TransferRecoveryStatus status; RecoveryNextAction next; boolean newPlan;
        if (unconfirmedAny || lostAny) { status = TransferRecoveryStatus.NEEDS_ATTENTION; next = RecoveryNextAction.AWAIT_PLAYER_ATTENTION; }
        else if (retryableAny && !freshGood) { status = TransferRecoveryStatus.NEEDS_ATTENTION; next = RecoveryNextAction.AWAIT_PLAYER_ATTENTION; }
        else if (allVerdictsConfirmed) { status = TransferRecoveryStatus.RECONCILED; next = RecoveryNextAction.NONE; }
        else if (record.sentSteps().isEmpty()) { status = TransferRecoveryStatus.NOTHING_TO_RECOVER; next = RecoveryNextAction.NONE; }
        else { status = TransferRecoveryStatus.PARTIAL; next = RecoveryNextAction.NONE; }
        newPlan = !unconfirmedAny && !lostAny && retryableAny && freshGood;
        if (newPlan) next = RecoveryNextAction.REREAD_THEN_NEW_PLAN;
        return new TransferRecoveryReport(recoveryId, record.intentId(), status, verdicts, diagnostics, next, newPlan,
                List.copyOf(retryableIndexes), nowTick);
    }
    private static String snapshotIssue(StorageSnapshot snapshot, StorageId expected, long lastProgress, long nowTick) {
        if (snapshot == null) return "RTS-RES-001";
        if (!snapshot.id().equals(expected)) return "RTS-RES-005";
        if (snapshot.confidence() != Confidence.CONFIRMED && snapshot.confidence() != Confidence.OBSERVED) return "RTS-RES-001";
        if (snapshot.observedAt() < lastProgress || snapshot.observedAt() > nowTick) return "RTS-RES-001";
        return null;
    }
    private static String baselineSnapshotIssue(StorageSnapshot snapshot, StorageId expected, long lastProgress) {
        if (snapshot == null || snapshot.confidence() != Confidence.CONFIRMED && snapshot.confidence() != Confidence.OBSERVED) return "RTS-RES-001";
        if (!snapshot.id().equals(expected)) return "RTS-RES-005";
        if (snapshot.observedAt() > lastProgress) return "RTS-RES-001";
        return null;
    }
    private static String firstIssue(String... values) {
        for (String value : values) if (value != null) return value;
        return "RTS-RES-001";
    }
    private static String issueName(String issue) {
        if (issue == null) return "ok";
        return issue.equals("RTS-RES-005") ? "mismatch" : "missing";
    }
    private static long amountAt(StorageSnapshot snapshot, SlotRef slot, ResourceKey key) {
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.slot().index() != slot.index() || !entry.slot().storageId().equals(slot.storageId())
                    || !entry.key().equals(key) || entry.unit() != key.unit()) continue;
            try { total = Math.addExact(total, entry.amount()); }
            catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
        }
        return total;
    }
    private static String slotKey(StorageId id, SlotRef slot, ResourceKey key) {
        return id.value().length() + ":" + id.value() + "|" + slot.index() + "|" + key.canonical();
    }
    private static long consumeSource(Map<String,Long> remaining, StorageSnapshot baseline, StorageSnapshot now,
            TransferStep step, long requested) {
        String key = slotKey(now.id(), step.from(), step.key());
        Long available = remaining.get(key);
        if (available == null) {
            long before = amountAt(baseline, step.from(), step.key()), after = amountAt(now, step.from(), step.key());
            available = Math.max(0L, before - after); remaining.put(key, available);
        }
        long used = Math.min(requested, available); remaining.put(key, available - used); return used;
    }
    private static long consumeDest(Map<String,Long> remaining, StorageSnapshot baseline, StorageSnapshot now,
            TransferStep step, long requested) {
        String key = slotKey(now.id(), step.to(), step.key());
        Long available = remaining.get(key);
        if (available == null) {
            long before = amountAt(baseline, step.to(), step.key()), after = amountAt(now, step.to(), step.key());
            available = Math.max(0L, after - before); remaining.put(key, available);
        }
        long used = Math.min(requested, available); remaining.put(key, available - used); return used;
    }
    private static Map<String,String> baseEvidence(int step, long requested, long confirmed, long lost, long unconfirmed,
            long retryable, String state) { return baseEvidence(step, requested, confirmed, lost, unconfirmed, retryable, state, null); }
    private static Map<String,String> baseEvidence(int step, long requested, long confirmed, long lost, long unconfirmed,
            long retryable, String state, TransferReceipt receipt) {
        LinkedHashMap<String,String> map = new LinkedHashMap<>();
        map.put("step_index", Integer.toString(step)); map.put("state", state); map.put("requested", Long.toString(requested));
        map.put("confirmed", Long.toString(confirmed)); map.put("lost", Long.toString(lost));
        map.put("unconfirmed", Long.toString(unconfirmed)); map.put("retryable", Long.toString(retryable));
        return map;
    }
    private static Map<String,String> withReceipt(Map<String,String> source, TransferReceipt receipt) {
        LinkedHashMap<String,String> map = new LinkedHashMap<>(source);
        String id = receipt.receiptId();
        map.put("receipt_id", id.length() > 128 ? id.substring(0, 128) : id);
        map.put("receipt_state", receipt.state().name());
        return map;
    }
    private static Map<String,String> addDeltaEvidence(Map<String,String> source, boolean observed, long sourceDelta, long destDelta) {
        LinkedHashMap<String,String> map = new LinkedHashMap<>(source);
        map.put("observed", Boolean.toString(observed));
        if (observed) { map.put("source_delta", Long.toString(sourceDelta)); map.put("dest_delta", Long.toString(destDelta)); }
        return map;
    }
    private static String evidenceCode(Map<String,String> evidence) {
        if (evidence == null) return null;
        String code = evidence.get("error_code");
        return code != null && code.matches("RTS-(RES|INT|CORE)-[0-9]{3}") ? code : null;
    }
    private static void addDiagnostic(List<TransferRecoveryDiagnostic> diagnostics, Set<String> seen, String code, int step, String reason) {
        if (code == null || !seen.add(code + ":" + step)) return;
        String messageKey = code.equals("RTS-RES-012") ? KEY_PREFIX + "diag.lost"
                : code.equals("RTS-RES-017") ? KEY_PREFIX + "diag.unconfirmed" : KEY_PREFIX + "diag.unconfirmed";
        LinkedHashMap<String,String> args = new LinkedHashMap<>(); args.put("step", Integer.toString(step)); args.put("reason", reason);
        diagnostics.add(new TransferRecoveryDiagnostic(code, messageKey, args));
    }
}
