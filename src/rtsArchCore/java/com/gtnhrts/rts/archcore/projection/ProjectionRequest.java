package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.build.*;
import java.util.Objects;

/** Fully immutable read-only derivation input; plan/site are never modified or rewritten. */
public record ProjectionRequest(BuildPlan plan, BuildSite site, ProjectionWorld world, ProtectionPolicy protection,
        ProjectionOccupancy occupancy, ProjectionStock stock, ProjectionConfig config) {
    public ProjectionRequest {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(protection, "protection");
        Objects.requireNonNull(occupancy, "occupancy");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(config, "config");
    }
}
