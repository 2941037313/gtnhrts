package com.gtnhrts.rts.autocore.interact;

import com.gtnhrts.rts.api.world.WorldPos;

/** One target block/shape with caller bound; no world access is implied by this value. */
public record TargetReachRequest(WorldPos target, String expectedType, long maxReachMm, BlockShape shape) {
    public TargetReachRequest {
        if (target == null || expectedType == null || expectedType.isEmpty() || shape == null) {
            throw new IllegalArgumentException("target request");
        }
        if (maxReachMm <= 0L) throw new IllegalArgumentException("maxReachMm must be > 0");
        if (!shape.pos().equals(target)) throw new IllegalArgumentException("shape/target mismatch");
    }
}
