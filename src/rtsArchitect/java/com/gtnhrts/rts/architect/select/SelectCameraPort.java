package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Optional;

/** P094/P107 implement this port; P095 never reads the camera or world directly. */
public interface SelectCameraPort {
    record Hit(GridPos pos, Face face, boolean loaded) {
        public Hit {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(face, "face");
        }
    }

    record ScreenPoint(double x, double y) {
        public ScreenPoint {
            if (!Double.isFinite(x) || !Double.isFinite(y)) {
                throw new IllegalArgumentException("screen point must be finite");
            }
        }
    }

    boolean selectionActive();

    Optional<Hit> pick(double screenX, double screenY);

    Optional<ScreenPoint> project(GridPos pos);
}
