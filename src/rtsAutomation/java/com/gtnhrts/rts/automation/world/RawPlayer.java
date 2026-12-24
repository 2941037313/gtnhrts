package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Raw player observation; inventory and cursor are intentionally absent. */
public record RawPlayer(
        WorldPos eye,
        WorldPos feet,
        BlockFace facing,
        boolean onGround,
        boolean canFly,
        long openWindowId) {

    public RawPlayer {
        Objects.requireNonNull(eye, "eye");
        Objects.requireNonNull(feet, "feet");
        Objects.requireNonNull(facing, "facing");
        if (facing == BlockFace.UP || facing == BlockFace.DOWN) {
            throw new IllegalArgumentException("player facing must be horizontal");
        }
        if (openWindowId < 0L) {
            throw new IllegalArgumentException("openWindowId must be >= 0");
        }
    }
}
