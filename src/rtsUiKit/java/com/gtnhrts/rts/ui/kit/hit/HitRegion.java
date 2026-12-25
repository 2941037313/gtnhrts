package com.gtnhrts.rts.ui.kit.hit;

import com.gtnhrts.rts.api.ui.Rect;
import java.util.Objects;

/** Hit area in virtual UI coordinates; clip and bounds must both contain the point. */
public record HitRegion(String id, Rect bounds, Rect clip, double zOrder, boolean enabled) {
    public HitRegion {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(bounds, "bounds"); Objects.requireNonNull(clip, "clip");
        if (id.isEmpty()) throw new IllegalArgumentException("id must not be empty");
        zOrder = Double.isFinite(zOrder) ? zOrder : 0.0d;
    }
}
