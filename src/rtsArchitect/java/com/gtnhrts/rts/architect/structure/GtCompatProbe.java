package com.gtnhrts.rts.architect.structure;

import java.util.Objects;

/** Read-only version/capability probe boundary; production may wrap GT/StructureLib reflection in try/catch. */
@FunctionalInterface
public interface GtCompatProbe {
    VersionProbe probe();
    record VersionProbe(boolean gtAvailable, String gtVersion, boolean structureLibAvailable, String structureLibVersion) {
        public VersionProbe {
            gtVersion = gtVersion == null ? "" : gtVersion;
            structureLibVersion = structureLibVersion == null ? "" : structureLibVersion;
        }
        public static VersionProbe unavailable() { return new VersionProbe(false, "", false, ""); }
        public static VersionProbe of(String gtVersion, boolean slAvailable, String slVersion) {
            Objects.requireNonNull(gtVersion, "gtVersion");
            return new VersionProbe(true, gtVersion, slAvailable, slVersion == null ? "" : slVersion);
        }
    }
}
