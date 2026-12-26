package com.gtnhrts.rts.autocore.transfer.recovery;

import java.util.*;

/** Immutable reconciliation report. It never carries click plans, opIds or replacement planIds. */
public record TransferRecoveryReport(String recoveryId, String intentId, TransferRecoveryStatus status,
        List<TransferStepVerdict> verdicts, List<TransferRecoveryDiagnostic> diagnostics,
        RecoveryNextAction nextAction, boolean newPlanAllowed, List<Integer> retryableStepIndexes, long observedAtTick) {
    public TransferRecoveryReport {
        Objects.requireNonNull(recoveryId, "recoveryId"); Objects.requireNonNull(intentId, "intentId");
        if (recoveryId.isBlank() || intentId.isBlank() || status == null || nextAction == null || observedAtTick < 0L)
            throw new IllegalArgumentException("report required fields");
        verdicts = List.copyOf(Objects.requireNonNull(verdicts, "verdicts"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        retryableStepIndexes = List.copyOf(Objects.requireNonNull(retryableStepIndexes, "retryableStepIndexes"));
        if ((newPlanAllowed && status != TransferRecoveryStatus.PARTIAL && status != TransferRecoveryStatus.NOTHING_TO_RECOVER)
                || nextAction == RecoveryNextAction.NONE && newPlanAllowed)
            throw new IllegalArgumentException("new plan flag/status");
        for (int i = 0; i < verdicts.size(); i++) if (verdicts.get(i).stepIndex() != i) throw new IllegalArgumentException("verdict order");
        for (int i = 0; i < retryableStepIndexes.size(); i++) {
            int index = retryableStepIndexes.get(i);
            if (i > 0 && retryableStepIndexes.get(i - 1) >= index) throw new IllegalArgumentException("retryable order");
            if (index < 0 || index >= verdicts.size()) throw new IllegalArgumentException("retryable index");
            TransferStepVerdict v = verdicts.get(index);
            if (!(v.state() == StepReconciliation.PARTIAL || v.state() == StepReconciliation.NOT_SENT) || v.retryable() <= 0L)
                throw new IllegalArgumentException("retryable verdict");
        }
    }
}
