package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.CellAction;
import java.util.Map;
import java.util.Objects;

/** Internal architect receipt; never written back into BuildPlan. All maps are defensive immutable copies. */
public record PlacementReceipt(String planId, String planHash, int stepIndex, GridPos target, int copyIndex,
        CellAction action, BlockIdentity expectedBefore, BlockIdentity expectedAfter, Map<String,String> expectedConfig,
        PlacementOutcome outcome, int attempt, long observedRevision, String errorCode, Map<String,String> evidence, long atTick) {
    public PlacementReceipt {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(target); Objects.requireNonNull(action);
        Objects.requireNonNull(outcome); expectedConfig = Map.copyOf(Objects.requireNonNull(expectedConfig)); evidence = Map.copyOf(Objects.requireNonNull(evidence));
        errorCode = errorCode == null ? "" : errorCode; if (attempt < 0 || observedRevision < 0 || atTick < 0) throw new IllegalArgumentException("negative receipt field");
    }
}
