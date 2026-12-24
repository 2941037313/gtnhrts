package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Immutable observed entity occupancy. Player entries are flagged but never named. */
public record EntityOccupancy(WorldPos anchor, Box box, String typeId, boolean player) {

    public EntityOccupancy {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(typeId, "typeId");
        if (typeId.isEmpty()) {
            throw new IllegalArgumentException("typeId must not be empty");
        }
    }
}
