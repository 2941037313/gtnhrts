package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.core.RecoveryReport;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record RecoveryResult(boolean completed, RecoveryPhase phase, RecoveryReport report,
        List<RecoveryTaskOutcome> outcomes, String code, String messageKey, Map<String, String> fields) {
    public RecoveryResult {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(report, "report");
        outcomes = List.copyOf(Objects.requireNonNull(outcomes, "outcomes"));
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        fields = Map.copyOf(Objects.requireNonNull(fields, "fields"));
    }
}
