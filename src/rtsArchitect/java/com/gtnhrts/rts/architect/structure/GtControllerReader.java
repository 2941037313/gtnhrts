package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.world.*;

/** Read-only controller inspection port; implementations must not call checkStructure/construct/getInfoData. */
@FunctionalInterface
public interface GtControllerReader {
    GtControllerState read(WorldSnapshot snapshot, WorldPos controllerWorld, GtCompatProbe.VersionProbe probe);
}
