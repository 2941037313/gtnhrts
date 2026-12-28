package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Structured location of a finding for read-only presentation/export adapters. */
public record BuildDiagLocation(int stepIndex, Optional<GridPos> worldPos, String expected, String actual,
        List<String> codes, List<String> missing, List<String> orientation, List<String> blocked,
        List<String> unloaded) {
    public BuildDiagLocation {
        if (stepIndex < -1) throw new IllegalArgumentException("stepIndex");
        Objects.requireNonNull(worldPos, "worldPos");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
        orientation = List.copyOf(Objects.requireNonNull(orientation, "orientation"));
        blocked = List.copyOf(Objects.requireNonNull(blocked, "blocked"));
        unloaded = List.copyOf(Objects.requireNonNull(unloaded, "unloaded"));
    }
}
