package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * One explicit repair difference: the identity observed now and the identity desired after a new,
 * separately confirmed repair task. Repair never silently rolls the world back.
 */
public record RepairCell(GridPos pos, BlockIdentity expectedNow, BlockIdentity desiredAfter) {

    public RepairCell {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(expectedNow, "expectedNow");
        Objects.requireNonNull(desiredAfter, "desiredAfter");
    }
}
