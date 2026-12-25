package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.Occupancy;
import com.gtnhrts.rts.api.build.OccupancyKind;
import java.util.List;
import java.util.Objects;

/** Structured occupancy refusal; code is 032 for both fresh different-owner mutex and stale entries. */
public record OccupancyConflict(GridPos pos, OccupancyKind kind, String ownerId, List<Occupancy> conflicting,
        String code, boolean stale, String detail) {
    public OccupancyConflict { Objects.requireNonNull(pos); Objects.requireNonNull(kind); Objects.requireNonNull(ownerId); conflicting=List.copyOf(conflicting); code=Objects.requireNonNull(code); detail=detail==null?"":detail; }
    public String messageKey() { return SafetyCodes.messageKey(code); }
}
