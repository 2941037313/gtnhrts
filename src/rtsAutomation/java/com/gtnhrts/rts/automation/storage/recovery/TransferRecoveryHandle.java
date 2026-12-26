package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import com.gtnhrts.rts.automation.interact.diag.InteractionDiagReport;
import java.util.*;

/** One main-thread recovery attempt. State is local to this instance; no static cache or thread. */
public final class TransferRecoveryHandle {
    private final TransferRecoveryCoordinator owner;
    private final String intentId;
    private final TransferRecoveryRecord record;
    private TransferRecoveryPhase phase = TransferRecoveryPhase.IDLE;
    private long tick;
    private long phaseStartTick;
    private int sourceAttempts, destAttempts;
    private StorageSnapshot source, dest;
    private TransferRecoveryOutcome outcome;
    private InteractionDiagReport lastDiag;
    private final List<String> diagnosticCodes = new ArrayList<>();
    TransferRecoveryHandle(TransferRecoveryCoordinator owner, TransferRecoveryRecord record, long nowTick) {
        this.owner = owner; this.record = record; this.intentId = record.intentId(); this.tick = nowTick; this.phaseStartTick = nowTick;
    }
    public String intentId() { return intentId; }
    public TransferRecoveryPhase phase() { return phase; }
    public long tick() { return tick; }
    public Optional<TransferRecoveryOutcome> outcome() { return Optional.ofNullable(outcome); }
    public boolean terminal() { return phase == TransferRecoveryPhase.DONE || phase == TransferRecoveryPhase.NEEDS_ATTENTION
            || phase == TransferRecoveryPhase.FAILED || phase == TransferRecoveryPhase.CANCELLED; }
    /** First tick starts reading; repeated/smaller terminal ticks are no-ops. */
    public TransferRecoveryOutcome tick(long nowTick) { return owner.tick(this, nowTick); }
    public TransferRecoveryOutcome cancel() { return owner.cancel(this); }
    TransferRecoveryRecord record() { return record; }
    long phaseStartTick() { return phaseStartTick; }
    int attempts(boolean sourceSide) { return sourceSide ? sourceAttempts : destAttempts; }
    void attempts(boolean sourceSide, int value) { if (sourceSide) sourceAttempts = value; else destAttempts = value; }
    void phaseStartTick(long value) { phaseStartTick = value; }
    void tickValue(long value) { tick = value; }
    void phase(TransferRecoveryPhase value) { phase = value; }
    boolean sourceSameAsDest() { return record.plan().from().id().equals(record.plan().to().id()); }
    void source(StorageSnapshot snapshot) { source = snapshot; }
    void dest(StorageSnapshot snapshot) { dest = snapshot; }
    StorageSnapshot source() { return source; }
    StorageSnapshot dest() { return dest; }
    void diagnostic(String code) { if (code != null && !diagnosticCodes.contains(code)) diagnosticCodes.add(code); }
    List<String> diagnosticCodes() { return List.copyOf(diagnosticCodes); }
    void lastDiag(InteractionDiagReport report) { if (report != null) lastDiag = report; }
    void outcome(TransferRecoveryOutcome value) { outcome = value; }
    TransferRecoveryOutcome finishTerminal(TransferRecoveryPhase terminalPhase, TransferRecoveryReport report, boolean needsAttention, boolean newPlanAllowed) {
        phase = terminalPhase;
        diagnosticCodes.clear();
        if (report != null) for (TransferRecoveryDiagnostic d : report.diagnostics()) diagnostic(d.code());
        outcome = new TransferRecoveryOutcome(terminalPhase, report, diagnosticCodes, needsAttention, newPlanAllowed, lastDiag);
        return outcome;
    }
    TransferRecoveryOutcome cancelledOutcome() {
        phase = TransferRecoveryPhase.CANCELLED;
        TransferRecoveryReport report = outcome == null ? null : outcome.report();
        outcome = new TransferRecoveryOutcome(TransferRecoveryPhase.CANCELLED, report, diagnosticCodes, false, false, lastDiag);
        return outcome;
    }
}
