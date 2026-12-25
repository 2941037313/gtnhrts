package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.Optional;

/** P089/P090 binding point: the latest read-only model, or empty when there is no order/model. */
@FunctionalInterface
public interface ProjectionRenderSource {
    Optional<ProjectionModel> currentModel();
}
