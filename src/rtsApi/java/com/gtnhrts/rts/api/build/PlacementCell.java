package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.Map;
import java.util.Objects;

/**
 * One planned cell action. {@code target} is the absolute world cell, {@code sourceLocal} the
 * blueprint-local source cell, {@code copyIndex} the non-negative array copy index, and
 * {@code expectedConfig} an immutable copy of the configuration expected after the action.
 */
public record PlacementCell(
        GridPos target,
        GridPos sourceLocal,
        int copyIndex,
        CellAction action,
        String expectedBlockId,
        int expectedMeta,
        Map<String, String> expectedConfig,
        StructureRole role,
        String group) {

    public PlacementCell {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(sourceLocal, "sourceLocal");
        if (copyIndex < 0) {
            throw new IllegalArgumentException("copyIndex must be >= 0");
        }
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(expectedBlockId, "expectedBlockId");
        expectedConfig = Map.copyOf(Objects.requireNonNull(expectedConfig, "expectedConfig"));
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(group, "group");
    }
}
