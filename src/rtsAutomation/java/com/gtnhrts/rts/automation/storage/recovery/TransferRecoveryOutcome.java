package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.autocore.transfer.recovery.TransferRecoveryReport;
import com.gtnhrts.rts.automation.interact.diag.InteractionDiagReport;
import java.util.*;

/** Terminal (or cancelled) coordinator result; never carries click commands or replacement opIds. */
public record TransferRecoveryOutcome(TransferRecoveryPhase phase, TransferRecoveryReport report,
        List<String> diagnosticCodes, boolean needsAttention, boolean newPlanAllowed, InteractionDiagReport lastInteractionDiag) {
    public TransferRecoveryOutcome {
        Objects.requireNonNull(phase, "phase");
        if (phase != TransferRecoveryPhase.DONE && phase != TransferRecoveryPhase.NEEDS_ATTENTION
                && phase != TransferRecoveryPhase.FAILED && phase != TransferRecoveryPhase.CANCELLED)
            throw new IllegalArgumentException("not terminal phase");
        if ((phase == TransferRecoveryPhase.DONE || phase == TransferRecoveryPhase.NEEDS_ATTENTION) && report == null)
            throw new IllegalArgumentException("recovery phase needs report");
        diagnosticCodes = List.copyOf(Objects.requireNonNull(diagnosticCodes, "diagnosticCodes"));
        for (String code : diagnosticCodes) if (code == null || !code.matches("RTS-(RES|INT|CORE)-[0-9]{3}")) throw new IllegalArgumentException("diagnostic code");
    }
    public boolean terminal() { return true; }
}
