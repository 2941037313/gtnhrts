package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import java.util.Objects;

/** One drawable axis-aligned face; alpha is the normalized alpha channel of argb. */
public record ProjectionFace(GridPos target, Face face, int argb, ProjectionStatus status, float alpha) {
    public ProjectionFace {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(status, "status");
        if (Float.isNaN(alpha) || Float.isInfinite(alpha) || alpha < 0f || alpha > 1f)
            throw new IllegalArgumentException("alpha must be in [0,1]");
    }
}
