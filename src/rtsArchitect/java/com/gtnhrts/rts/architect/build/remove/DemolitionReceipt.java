package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.Map;
import java.util.Objects;

/** Immutable terminal receipt; evidence carries only safe reason/readback facts, never NBT/player data. */
public record DemolitionReceipt(String orderId, int dimension, GridPos target, BlockIdentity expected, BlockIdentity observed,
        DemolitionOutcome outcome, String errorCode, int attempt, long revision, Map<String,String> evidence, long atTick) {
    public DemolitionReceipt {
        Objects.requireNonNull(orderId); Objects.requireNonNull(target); Objects.requireNonNull(expected); Objects.requireNonNull(outcome);
        errorCode = errorCode == null ? "" : errorCode; evidence = Map.copyOf(Objects.requireNonNull(evidence));
        if (attempt < 0 || revision < 0 || atTick < 0) throw new IllegalArgumentException("negative receipt field");
    }
}
