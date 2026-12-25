package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Read-only observed projector state; no NBT, inventory, internal object or write capability is represented. */
public record ProjectorState(ProjectorDescriptor descriptor, int dimension, GridPos origin,
        int rangeBlocks, int tier, long charge, boolean energySufficient, boolean cameraActive,
        boolean remoteControlEnabled, long observedAtTick) {
    public ProjectorState {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(origin, "origin");
        if (rangeBlocks < 0) throw new IllegalArgumentException("rangeBlocks must be >= 0");
        if (tier < 0) throw new IllegalArgumentException("tier must be >= 0");
        if (charge < 0) throw new IllegalArgumentException("charge must be >= 0");
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
    public ProjectorState withObservedTick(long tick) {
        return new ProjectorState(descriptor, dimension, origin, rangeBlocks, tier, charge, energySufficient,
                cameraActive, remoteControlEnabled, tick);
    }
}
