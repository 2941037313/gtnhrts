package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.build.Occupancy;
import java.util.Objects;

/** One explicit occupancy declaration stored by OccupancyLedger. */
public record OccupancyEntry(Occupancy occupancy, long recordedRevision) {
    public OccupancyEntry { Objects.requireNonNull(occupancy); if (recordedRevision < 0) throw new IllegalArgumentException("revision"); }
}
