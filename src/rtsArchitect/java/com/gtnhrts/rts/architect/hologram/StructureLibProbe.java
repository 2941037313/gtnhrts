package com.gtnhrts.rts.architect.hologram;

import java.util.Optional;

/** Read-only StructureLib availability/version/readback probe. */
@FunctionalInterface
public interface StructureLibProbe {
    Optional<StructureLibReadback> probe();
}
