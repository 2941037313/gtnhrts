package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Revision/version/machine scoped cache identity; no cross-world/dimension reuse. */
public record FormationCacheKey(String templateId, int dimension, GridPos controllerWorld, long worldRevision,
        String gtVersion, String structureLibVersion, String machineId) {
    public FormationCacheKey {
        templateId = templateId == null ? "" : templateId;
        Objects.requireNonNull(controllerWorld, "controllerWorld");
        if (worldRevision < 0) throw new IllegalArgumentException("negative revision");
        gtVersion = gtVersion == null ? "" : gtVersion;
        structureLibVersion = structureLibVersion == null ? "" : structureLibVersion;
        machineId = machineId == null ? "" : machineId;
    }
}
