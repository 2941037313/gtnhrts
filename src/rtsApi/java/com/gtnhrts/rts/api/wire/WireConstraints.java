package com.gtnhrts.rts.api.wire;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Set;

/**
 * Routing constraints for one wiring specification. {@code avoid} holds forbidden cells and is
 * copied to an immutable set. The three public limits are frozen hard bounds; whether a particular
 * spec is within them is decided by the router so exceeding them yields {@code RTS-BLD-022}
 * rather than an undocumented clamp.
 */
public record WireConstraints(
        int maxLength,
        int maxBends,
        Set<GridPos> avoid,
        boolean canPassThroughMachines,
        int minSeparation) {

    /** Hard upper bound on visited route nodes. */
    public static final int WIRE_MAX_NODES = 4096;
    /** Hard upper bound on route length in cells. */
    public static final int WIRE_MAX_LENGTH = 1024;
    /** Hard upper bound on bends in one route. */
    public static final int WIRE_MAX_BENDS = 256;

    public WireConstraints {
        avoid = Set.copyOf(Objects.requireNonNull(avoid, "avoid"));
    }
}
