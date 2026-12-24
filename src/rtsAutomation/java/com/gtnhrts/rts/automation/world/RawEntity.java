package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Raw entity observation: anchor, real bounding box, stable type id and player marker only. */
public record RawEntity(WorldPos anchor, Box box, String typeId, boolean player) {

    public RawEntity {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(typeId, "typeId");
        if (typeId.isEmpty()) {
            throw new IllegalArgumentException("typeId must not be empty");
        }
    }
}
