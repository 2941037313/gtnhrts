package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/**
 * Complete window identity: any changed component invalidates confirmation.
 * windowId=0 (and empty descriptive fields) may be used only as an unconfirmed placeholder.
 */
public record WindowIdentity(
        WorldPos target,
        String containerType,
        int windowId,
        long openSeq,
        int slotCount,
        String layoutDigest) {

    public WindowIdentity {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(containerType, "containerType");
        if (windowId < 0) {
            throw new IllegalArgumentException("windowId must be >= 0");
        }
        if (openSeq < 0) {
            throw new IllegalArgumentException("openSeq must be >= 0");
        }
        if (slotCount < 0) {
            throw new IllegalArgumentException("slotCount must be >= 0");
        }
        Objects.requireNonNull(layoutDigest, "layoutDigest");
    }
}
