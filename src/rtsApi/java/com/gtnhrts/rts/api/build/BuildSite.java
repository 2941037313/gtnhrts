package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Immutable observation of the target site. {@code anchorCell} is the world anchor W; target bounds
 * are normalized inclusive corners ({@code targetMin <= targetMax} per axis). Revisions and ticks
 * are non-negative. Whether the site is stale is judged elsewhere. The identifier is a plain label
 * and may be empty for an ad-hoc observation.
 */
public record BuildSite(
        String siteId,
        int dimension,
        GridPos anchorCell,
        GridPos targetMin,
        GridPos targetMax,
        long worldRevision,
        long observedAtTick,
        boolean chunksLoaded) {

    public BuildSite {
        Objects.requireNonNull(siteId, "siteId");
        Objects.requireNonNull(anchorCell, "anchorCell");
        Objects.requireNonNull(targetMin, "targetMin");
        Objects.requireNonNull(targetMax, "targetMax");
        if (targetMin.x() > targetMax.x() || targetMin.y() > targetMax.y()
                || targetMin.z() > targetMax.z()) {
            throw new IllegalArgumentException("targetMin must not exceed targetMax on any axis");
        }
        if (worldRevision < 0) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
    }
}
