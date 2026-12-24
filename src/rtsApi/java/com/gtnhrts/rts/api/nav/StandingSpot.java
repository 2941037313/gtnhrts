package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** A candidate standing position with finite aim and reach values. */
public record StandingSpot(
        WorldPos feet,
        BlockFace facing,
        double aimX,
        double aimY,
        double aimZ,
        double eyeReach,
        double cost) {

    public StandingSpot {
        Objects.requireNonNull(feet, "feet");
        Objects.requireNonNull(facing, "facing");
        if (!Double.isFinite(aimX) || !Double.isFinite(aimY) || !Double.isFinite(aimZ)) {
            throw new IllegalArgumentException("aim coordinates must be finite");
        }
        if (!Double.isFinite(eyeReach) || eyeReach < 0) {
            throw new IllegalArgumentException("eyeReach must be finite and >= 0");
        }
        if (!Double.isFinite(cost) || cost < 0) {
            throw new IllegalArgumentException("cost must be finite and >= 0");
        }
    }
}
