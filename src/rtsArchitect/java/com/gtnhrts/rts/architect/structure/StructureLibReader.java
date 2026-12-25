package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Optional;

/** Optional read-only StructureLib cross-check; empty means unavailable, present FORMED/INCOMPLETE/UNKNOWN is cross-checked. */
@FunctionalInterface
public interface StructureLibReader {
    Optional<FormationState> read(WorldSnapshot snapshot, BuildSite site, StructureSpec spec, GtCompatProbe.VersionProbe probe);
}
