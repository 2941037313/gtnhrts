package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.Occupancy;
import java.util.Optional;

/** Explicit occupancy lookup only; occupancy is never inferred from neighbors. */
@FunctionalInterface
public interface ProjectionOccupancy {
    Optional<Occupancy> at(GridPos pos);
    static ProjectionOccupancy none() { return pos -> Optional.empty(); }
}
