package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.core.InstructionId;
import java.util.List;
import java.util.Objects;

public record RecoveryRecord(int formatVersion, long observedAtTick, long worldRevision,
        RecoveryPhase phase, boolean completed, List<RecoveryTaskOutcome> outcomes,
        List<InstructionId> unconfirmedInstructions, List<String> diagnosticCodes) {
    public RecoveryRecord {
        if (formatVersion != 1 || observedAtTick < 0L || worldRevision < 0L) {
            throw new IllegalArgumentException("invalid recovery record version/tick/revision");
        }
        Objects.requireNonNull(phase, "phase");
        outcomes = List.copyOf(Objects.requireNonNull(outcomes, "outcomes"));
        unconfirmedInstructions = List.copyOf(
                Objects.requireNonNull(unconfirmedInstructions, "unconfirmedInstructions"));
        diagnosticCodes = List.copyOf(Objects.requireNonNull(diagnosticCodes, "diagnosticCodes"));
    }
}
