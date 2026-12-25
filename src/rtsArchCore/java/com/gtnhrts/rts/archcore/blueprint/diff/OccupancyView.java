package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.Occupancy;
import java.util.List;

/** Explicit occupancy declarations at a world cell; no neighbor inference. */
public interface OccupancyView {
    List<Occupancy> at(GridPos worldPos);
    static OccupancyView none() { return pos -> List.of(); }
}
