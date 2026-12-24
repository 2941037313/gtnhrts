package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Explicit occupancy declaration. Occupancy is never inferred from neighboring blocks. The owner id
 * is non-empty and revision is the non-negative revision at declaration time.
 */
public record Occupancy(GridPos pos, OccupancyKind kind, String ownerId, long revision) {

    public Occupancy {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(ownerId, "ownerId");
        if (ownerId.isEmpty()) {
            throw new IllegalArgumentException("ownerId must not be empty");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
    }
}
