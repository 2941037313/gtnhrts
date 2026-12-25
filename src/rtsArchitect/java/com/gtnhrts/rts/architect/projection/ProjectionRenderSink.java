package com.gtnhrts.rts.architect.projection;

/** Render sink boundary: draws a batch only, never mutates world/model/plan/tasks. */
@FunctionalInterface
public interface ProjectionRenderSink {
    void draw(ProjectionRenderBatch batch, ProjectionCamera camera);
}
