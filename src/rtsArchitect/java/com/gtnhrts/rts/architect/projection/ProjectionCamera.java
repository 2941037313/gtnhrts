package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Pure camera values; the Forge bridge extracts them from the render view entity. */
public record ProjectionCamera(GridPos eye, float yaw, float pitch, float fovDegrees, int viewportW, int viewportH) {
    public ProjectionCamera {
        Objects.requireNonNull(eye, "eye");
    }
}
