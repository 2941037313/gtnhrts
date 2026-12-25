package com.gtnhrts.rts.ui.kit.hit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Highest enabled z-order hit; equal z lets the later-added (upper) region win. */
public final class HitTester {
    private final List<HitRegion> regions = new ArrayList<>();
    public HitTester() { }
    public HitTester(List<HitRegion> initial) { Objects.requireNonNull(initial, "initial"); for (HitRegion r : initial) add(r); }
    public HitTester add(HitRegion region) { if (region != null) regions.add(region); return this; }
    public List<HitRegion> regions() { return List.copyOf(regions); }
    private static boolean inside(double x, double y, com.gtnhrts.rts.api.ui.Rect r) {
        return Double.isFinite(r.x()) && Double.isFinite(r.y()) && Double.isFinite(r.w()) && Double.isFinite(r.h())
                && r.w() > 0.0d && r.h() > 0.0d && x >= r.x() && y >= r.y() && x < r.x() + r.w() && y < r.y() + r.h();
    }
    public Optional<HitRegion> hit(double uiX, double uiY) {
        if (!Double.isFinite(uiX) || !Double.isFinite(uiY)) return Optional.empty();
        HitRegion best = null;
        for (HitRegion r : regions) {
            if (!r.enabled() || !inside(uiX, uiY, r.bounds()) || !inside(uiX, uiY, r.clip())) continue;
            if (best == null || r.zOrder() >= best.zOrder()) best = r;
        }
        return Optional.ofNullable(best);
    }
}
