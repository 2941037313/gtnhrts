package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/** C05 production-line binding; disabled bindings are retained. */
public record LineBinding(String lineId, String name, LineMode mode, boolean enabled, int dimension,
        GridPos machinePos, GridPos inPort, GridPos outPort, String recipeRef, List<String> passiveOutputKeys,
        int version) {
    public LineBinding {
        requireText(lineId, "lineId");
        requireText(name, "name");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(machinePos, "machinePos");
        Objects.requireNonNull(inPort, "inPort");
        Objects.requireNonNull(outPort, "outPort");
        requireText(recipeRef, "recipeRef");
        passiveOutputKeys = List.copyOf(Objects.requireNonNull(passiveOutputKeys, "passiveOutputKeys"));
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
