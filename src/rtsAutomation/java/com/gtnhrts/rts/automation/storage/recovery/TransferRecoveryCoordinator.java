package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import com.gtnhrts.rts.automation.interact.diag.*;
import java.util.*;

/**
 * Main-thread read-only recovery coordinator. It reopens via injected access, records failures
 * through P048 and delegates formulas to the pure planner. It never clicks, replays or writes debt.
 */
public final class TransferRecoveryCoordinator {
    private final TransferRecoveryAccess access;
    private final InteractionDiagRecorder recorder;
    private final TransferRecoveryPolicy policy;
    private final TransferRecoveryPlanner planner = new TransferRecoveryPlanner();
    private final RecoveryEvidenceMapper mapper = new RecoveryEvidenceMapper();
    private TransferRecoveryHandle active;
    public TransferRecoveryCoordinator(TransferRecoveryAccess access, InteractionDiagRecorder recorder, TransferRecoveryPolicy policy) {
        this.access = Objects.requireNonNull(access, "access"); this.recorder = Objects.requireNonNull(recorder, "recorder");
        this.policy = Objects.requireNonNull(policy, "policy");
    }
    public TransferRecoveryPolicy policy() { return policy; }
    public Optional<TransferRecoveryHandle> active() { return Optional.ofNullable(active); }
    /** Same intent while active returns the original handle; another active intent is rejected. */
    public synchronized TransferRecoveryHandle begin(TransferRecoveryRecord record, long nowTick) {
        Objects.requireNonNull(record, "record");
        if (nowTick < record.lastProgressTick()) throw new IllegalArgumentException("clock before persisted progress");
        if (active != null && !active.terminal()) {
            if (active.intentId().equals(record.intentId())) return active;
            throw new IllegalStateException("another recovery handle is active");
        }
        active = new TransferRecoveryHandle(this, record, nowTick);
        return active;
    }
    public TransferRecoveryOutcome tick(TransferRecoveryHandle handle, long nowTick) {
        Objects.requireNonNull(handle, "handle");
        if (handle == null || handle != active) throw new IllegalArgumentException("foreign handle");
        if (nowTick < 0L) throw new IllegalArgumentException("negative tick");
        synchronized (this) { return step(handle, nowTick); }
    }
    private TransferRecoveryOutcome step(TransferRecoveryHandle h, long nowTick) {
        if (h.terminal()) return h.outcome().orElseThrow();
        if (nowTick < h.tick()) throw new IllegalArgumentException("recovery clock rewind");
        if (nowTick == h.tick() && h.phase() != TransferRecoveryPhase.IDLE) return h.outcome().orElse(null);
        h.tickValue(nowTick);
        try {
            switch (h.phase()) {
                case IDLE -> { h.phase(TransferRecoveryPhase.READING_SOURCE); h.phaseStartTick(nowTick); h.attempts(true, 0); readSource(h, nowTick); }
                case READING_SOURCE -> readSource(h, nowTick);
                case READING_DEST -> readDest(h, nowTick);
                case RECONCILING -> reconcile(h, nowTick);
                case DONE, NEEDS_ATTENTION, FAILED, CANCELLED -> { return h.outcome().orElseThrow(); }
            }
        } catch (RuntimeException dependencyFailure) {
            h.diagnostic("RTS-INT-004");
            h.phase(TransferRecoveryPhase.FAILED);
            h.outcome(new TransferRecoveryOutcome(TransferRecoveryPhase.FAILED, null, h.diagnosticCodes(), false, false,
                    h.outcome().map(TransferRecoveryOutcome::lastInteractionDiag).orElse(null)));
        }
        return h.outcome().orElse(null);
    }
    private void readSource(TransferRecoveryHandle h, long nowTick) {
        TransferRecoveryRecord record = h.record();
        boolean same = h.sourceSameAsDest();
        // IDLE entry may execute the first read on this tick (one read per endpoint per tick).
        ReadStep step = callRead(h, record.plan().from(), true, nowTick);
        if (!step.complete()) return;
        h.source(step.outcome().snapshot());
        if (same) h.dest(step.outcome().snapshot());
        h.phase(same ? TransferRecoveryPhase.RECONCILING : TransferRecoveryPhase.READING_DEST);
        h.phaseStartTick(nowTick); h.attempts(same, 0);
    }
    private void readDest(TransferRecoveryHandle h, long nowTick) {
        TransferRecoveryRecord record = h.record();
        ReadStep step = callRead(h, record.plan().to(), false, nowTick);
        if (!step.complete()) return;
        h.dest(step.outcome().snapshot());
        h.phase(TransferRecoveryPhase.RECONCILING); h.phaseStartTick(nowTick);
    }
    /** Returns null while pending or retry scheduled; otherwise snapshot may be null after exhaustion. */
    private record ReadStep(TransferRecoveryReadOutcome outcome, boolean complete) { }
    private ReadStep callRead(TransferRecoveryHandle h, StorageRef ref, boolean sourceSide, long nowTick) {
        TransferRecoveryReadOutcome result = access.read(ref, nowTick);
        if (result == null) result = TransferRecoveryReadOutcome.failure(TransferRecoveryReadStatus.OPEN_FAILED, "RTS-INT-004", "", null, null);
        if (result.status() == TransferRecoveryReadStatus.READ) return new ReadStep(result, true);
        if (result.status() == TransferRecoveryReadStatus.PENDING) {
            if (nowTick - h.phaseStartTick() > policy.reopenTimeoutTicks()) {
                result = TransferRecoveryReadOutcome.failure(TransferRecoveryReadStatus.TIMEOUT, "RTS-INT-007", result.sessionId(), null, result.messageKey());
            } else return new ReadStep(result, false);
        }
        int attempts = h.attempts(sourceSide) + 1;
        h.attempts(sourceSide, attempts);
        String code = mapper.toRecoveryDiagnosticCode(result.status());
        h.diagnostic(result.reasonCode() != null && result.reasonCode().startsWith("RTS-") ? result.reasonCode() : code);
        try {
            InteractionDiagReport report = mapper.toDiagnosticReport(recorder, h.intentId(), result, nowTick);
            h.lastDiag(report);
            String reportCode = report.entry().reasonCode();
            if (reportCode != null) h.diagnostic(reportCode);
        } catch (RuntimeException wrongFacts) {
            // Recovery still has stable RES/INT evidence; P048 rejects unknown facts without state change.
        }
        if (attempts < policy.maxReopenAttempts()) { h.phaseStartTick(nowTick); return new ReadStep(result, false); }
        return new ReadStep(result, true);
    }
    private void reconcile(TransferRecoveryHandle h, long nowTick) {
        TransferRecoveryRecord record = h.record();
        TransferRecoveryReport report = planner.reconcile(new TransferRecoveryRequest(record, h.source(), h.dest(), nowTick), policy);
        boolean needs = report.status() == TransferRecoveryStatus.NEEDS_ATTENTION;
        h.finishTerminal(needs ? TransferRecoveryPhase.NEEDS_ATTENTION : TransferRecoveryPhase.DONE, report, needs, report.newPlanAllowed());
    }
    /** Cancel only aborts a read session; no player window is closed and no click is issued. */
    public TransferRecoveryOutcome cancel(TransferRecoveryHandle handle) {
        Objects.requireNonNull(handle, "handle");
        synchronized (this) {
            if (handle != active) throw new IllegalArgumentException("foreign handle");
            if (handle.terminal()) return handle.outcome().orElseThrow();
            TransferRecoveryPhase phase = handle.phase();
            if (phase == TransferRecoveryPhase.READING_SOURCE || phase == TransferRecoveryPhase.READING_DEST) {
                try {
                    StorageRef ref = phase == TransferRecoveryPhase.READING_SOURCE ? handle.record().plan().from() : handle.record().plan().to();
                    access.abort(ref);
                } catch (RuntimeException ignored) { /* abort is best-effort; cancellation stays terminal */ }
            }
            return handle.cancelledOutcome();
        }
    }
}
