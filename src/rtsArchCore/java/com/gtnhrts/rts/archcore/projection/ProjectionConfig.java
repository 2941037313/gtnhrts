package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Observer position, optional range and own owner id (empty means no self owner). */
public record ProjectionConfig(GridPos observerPos, int rangeBlocks, String ownOwnerId) {
    public ProjectionConfig {
        Objects.requireNonNull(observerPos, "observerPos");
        ownOwnerId = ownOwnerId == null ? "" : ownOwnerId;
    }
}
