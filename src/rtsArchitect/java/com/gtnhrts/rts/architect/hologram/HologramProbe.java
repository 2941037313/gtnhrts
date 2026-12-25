package com.gtnhrts.rts.architect.hologram;

import java.util.Optional;

/** Read-only projector provider probe; implementations must not write NBT or call internal mutation APIs. */
@FunctionalInterface
public interface HologramProbe {
    Optional<ProjectorState> probe();
}
