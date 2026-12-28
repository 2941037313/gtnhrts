package com.gtnhrts.rts.ui.compat.nei;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.page.recipe.RecipeLayout;

/**
 * Pure virtual-pixel layout that reserves the NEI side panel before handing the remaining bounds
 * to the P110 recipe layout. Draw and hit testing read the same computed rectangles, so R2 can
 * never paint over an NEI panel and shrinking into the narrow breakpoint degrades to paging.
 */
public final class NeiLayout {
    public static final double MIN_R2_WIDTH = 240.0;
    public static final Rect SAFE_FALLBACK = new Rect(0.0d, 0.0d, 480.0d, 270.0d);

    public enum Side {
        LEFT,
        RIGHT
    }

    /** Virtual-pixel NEI panel claim. Invalid/hidden claims reserve nothing. */
    public record Panel(Side side, double width, boolean visible) {
        public static Panel hidden() {
            return new Panel(Side.RIGHT, 0.0d, false);
        }

        public static Panel right(double width) {
            return new Panel(Side.RIGHT, width, true);
        }

        public static Panel left(double width) {
            return new Panel(Side.LEFT, width, true);
        }
    }

    public enum Region {
        NEI,
        R2,
        NONE
    }

    public record Geometry(Rect viewport, Rect nei, Rect r2, boolean reserved, boolean collapsed, boolean invalid,
            RecipeLayout.Geometry r2Layout) {
        public Geometry {
            if (viewport == null || nei == null || r2 == null) {
                throw new IllegalArgumentException("geometry rectangles required");
            }
        }

        /** R2 is on its narrow single-pane path (or fully collapsed behind NEI). */
        public boolean paged() {
            return collapsed || (r2Layout != null && r2Layout.mode() == RecipeLayout.Mode.NARROW_PAGED);
        }

        public boolean horizontalOverflow() {
            return r2Layout != null && r2Layout.horizontalOverflow();
        }
    }

    private NeiLayout() {
    }

    /** Converts a base NEI panel width by DPR/GUI scale; non-finite or out-of-range scales degrade. */
    public static double scaledWidth(double baseWidth, double scale) {
        if (!Double.isFinite(baseWidth) || baseWidth <= 0.0d || !Double.isFinite(scale) || scale <= 0.0d) {
            return 0.0d;
        }
        double clamped = Math.max(0.5d, Math.min(4.0d, scale));
        return baseWidth * clamped;
    }

    public static Geometry compute(Rect viewport, Panel panel) {
        if (!valid(viewport)) {
            Rect safe = SAFE_FALLBACK;
            Geometry geometry = new Geometry(safe, new Rect(safe.x() + safe.w(), safe.y(), 0.0d, safe.h()),
                    safe, false, false, true, RecipeLayout.compute(safe));
            return geometry;
        }
        double vx = viewport.x();
        double vy = viewport.y();
        double vw = viewport.w();
        double vh = viewport.h();
        boolean claim = panel != null && panel.visible() && panel.side() != null
                && Double.isFinite(panel.width()) && panel.width() > 0.0d;
        if (!claim) {
            return new Geometry(viewport, new Rect(vx + vw, vy, 0.0d, vh), viewport, false, false, false,
                    RecipeLayout.compute(viewport));
        }
        boolean left = panel.side() == Side.LEFT;
        double claimed = Math.min(panel.width(), vw);
        if (claimed >= vw) {
            Rect nei = new Rect(vx, vy, vw, vh);
            Rect r2 = left ? new Rect(vx + vw, vy, 0.0d, vh) : new Rect(vx, vy, 0.0d, vh);
            return new Geometry(viewport, nei, r2, true, true, false, null);
        }
        Rect nei;
        Rect r2;
        if (left) {
            nei = new Rect(vx, vy, claimed, vh);
            r2 = new Rect(vx + claimed, vy, vw - claimed, vh);
        } else {
            nei = new Rect(vx + vw - claimed, vy, claimed, vh);
            r2 = new Rect(vx, vy, vw - claimed, vh);
        }
        boolean collapsed = r2.w() < MIN_R2_WIDTH;
        return new Geometry(viewport, nei, r2, true, collapsed, false, RecipeLayout.compute(r2));
    }

    /**
     * Hit test for draw-geometry consistency. Invalid geometry never yields a hit; the NEI region
     * wins only within its own reserved rectangle and R2 never extends into it.
     */
    public static Region hit(Geometry geometry, double x, double y) {
        if (geometry == null || geometry.invalid()) {
            return Region.NONE;
        }
        if (contains(geometry.nei(), x, y) && geometry.nei().w() > 0.0d) {
            return Region.NEI;
        }
        if (contains(geometry.r2(), x, y)) {
            return Region.R2;
        }
        return Region.NONE;
    }

    public static boolean overlaps(Rect a, Rect b) {
        if (!valid(a) || !valid(b)) {
            return false;
        }
        return a.x() < b.x() + b.w() && b.x() < a.x() + a.w()
                && a.y() < b.y() + b.h() && b.y() < a.y() + a.h();
    }

    private static boolean contains(Rect r, double x, double y) {
        if (!valid(r) || !Double.isFinite(x) || !Double.isFinite(y)) {
            return false;
        }
        return x >= r.x() && x < r.x() + r.w() && y >= r.y() && y < r.y() + r.h();
    }

    private static boolean valid(Rect r) {
        return r != null && Double.isFinite(r.x()) && Double.isFinite(r.y())
                && Double.isFinite(r.w()) && Double.isFinite(r.h()) && r.w() > 0.0d && r.h() > 0.0d;
    }
}
