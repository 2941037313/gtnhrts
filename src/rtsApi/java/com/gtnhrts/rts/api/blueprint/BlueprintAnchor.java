package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;
import java.util.Optional;

/**
 * Blueprint-local anchor: the pivot that lands on the requested world anchor and the optional
 * controller cell of a multiblock. An empty controller cell means the blueprint has no controller.
 */
public record BlueprintAnchor(Pivot pivot, Optional<GridPos> controllerCell) {

    public BlueprintAnchor {
        Objects.requireNonNull(pivot, "pivot");
        Objects.requireNonNull(controllerCell, "controllerCell");
    }
}
