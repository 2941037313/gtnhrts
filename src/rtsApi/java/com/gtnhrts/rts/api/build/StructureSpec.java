package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable structural template: size, cells keyed by local coordinate, optional controller and
 * pivot, mirror policy and required mods. Parts and required mods are immutable copies. Template
 * legality (controller uniqueness, required cells, mirror policy) is validated by P084 with
 * {@code RTS-STR-*} diagnostics.
 */
public record StructureSpec(
        String structureId,
        String displayName,
        GridPos size,
        Map<GridPos, StructurePart> parts,
        Optional<GridPos> controllerCell,
        Pivot pivot,
        boolean mirrorAllowed,
        Set<String> requiredMods) {

    public StructureSpec {
        Objects.requireNonNull(structureId, "structureId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(size, "size");
        parts = Map.copyOf(Objects.requireNonNull(parts, "parts"));
        Objects.requireNonNull(controllerCell, "controllerCell");
        Objects.requireNonNull(pivot, "pivot");
        requiredMods = Set.copyOf(Objects.requireNonNull(requiredMods, "requiredMods"));
    }
}
