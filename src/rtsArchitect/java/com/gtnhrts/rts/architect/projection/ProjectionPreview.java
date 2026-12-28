package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.archcore.projection.ProjectionDeriver;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import com.gtnhrts.rts.archcore.projection.ProjectionRequest;
import java.util.Optional;

/** Explicit preview takes precedence over the latest work order. Rendering never reads the world. */
public final class ProjectionPreview implements ProjectionRenderSource {
    private final ProjectionDeriver deriver;
    private final Optional<? extends ProjectionRenderSource> orders;
    private ProjectionModel preview;

    public ProjectionPreview(ProjectionDeriver deriver, Optional<? extends ProjectionRenderSource> orders) {
        this.deriver = deriver;
        this.orders = orders;
    }

    public synchronized ProjectionModel show(ProjectionRequest request) {
        preview = deriver.derive(request);
        return preview;
    }

    public synchronized void clear() {
        preview = null;
    }

    @Override
    public synchronized Optional<ProjectionModel> currentModel() {
        return preview == null ? orders.flatMap(ProjectionRenderSource::currentModel) : Optional.of(preview);
    }
}
