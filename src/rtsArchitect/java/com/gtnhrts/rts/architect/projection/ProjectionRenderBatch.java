package com.gtnhrts.rts.architect.projection;

import java.util.List;
import java.util.Objects;

/** Immutable per-frame output handed to the sink. */
public record ProjectionRenderBatch(List<ProjectionFace> faces, ProjectionFrameCursor next,
        ProjectionRenderStats stats) {
    public ProjectionRenderBatch {
        faces = List.copyOf(Objects.requireNonNull(faces, "faces"));
        Objects.requireNonNull(next, "next");
        Objects.requireNonNull(stats, "stats");
    }
}
