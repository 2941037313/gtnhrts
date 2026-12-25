package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.diag.*;
import java.util.*;

/** Immutable diagnostic entry; fields are already bounded/label-keyed for view consumption. */
public record InteractionDiagEntry(String reasonCode, InteractionDiagPhase phase, Severity severity, String titleKey,
        List<DiagnosticField> fields, boolean sensitiveHidden, long observedAtTick) {
    public InteractionDiagEntry {
        if (!InteractionDiagCodes.isKnown(reasonCode)) throw new IllegalArgumentException("unknown interaction diagnostic code");
        Objects.requireNonNull(phase, "phase"); Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(titleKey, "titleKey");
        fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
}
