package com.gtnhrts.rts.api.world;

import java.util.Objects;

/** Observed player state only; inventory and cursor belong to the storage contract. */
public record PlayerView(
        WorldPos eye,
        WorldPos feet,
        BlockFace facing,
        boolean onGround,
        boolean canFly,
        long openWindowId) {

    public PlayerView {
        Objects.requireNonNull(eye, "eye");
        Objects.requireNonNull(feet, "feet");
        Objects.requireNonNull(facing, "facing");
        if (openWindowId < 0) {
            throw new IllegalArgumentException("openWindowId must be >= 0");
        }
    }
}
