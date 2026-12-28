package com.gtnhrts.rts.architect.build.driver;

import java.util.List;
import java.util.Objects;

/** Read-only recovery report; uncertain steps are never replayed or counted as confirmed. */
public record BuildRecoveryReport(String orderId, int confirmedCells, int remainingCells,
        List<Integer> uncertainSteps, boolean stale, String evidence) {
    public BuildRecoveryReport {
        Objects.requireNonNull(orderId, "orderId");
        if (confirmedCells < 0 || remainingCells < 0) throw new IllegalArgumentException("negative cell count");
        uncertainSteps = List.copyOf(Objects.requireNonNull(uncertainSteps, "uncertainSteps"));
        Objects.requireNonNull(evidence, "evidence");
    }
}
