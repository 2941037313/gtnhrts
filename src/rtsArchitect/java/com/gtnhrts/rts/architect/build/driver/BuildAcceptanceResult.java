package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/** Immutable read-back acceptance result; COMPLETED/PARTIAL receipts alone never make it accepted. */
public record BuildAcceptanceResult(boolean accepted, int verifiedCells, int remainingCells,
        List<GridPos> failedCells, String code, String evidence) {
    public BuildAcceptanceResult {
        if (verifiedCells < 0 || remainingCells < 0) throw new IllegalArgumentException("negative cell count");
        failedCells = List.copyOf(Objects.requireNonNull(failedCells, "failedCells"));
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(evidence, "evidence");
    }
}
