package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.Rect;

/** Pure layout geometry from the host-provided bounds; no physical pixels or cached layout state. */
public final class RecipeLayout {
    public static final double WIDE_MIN = 1080.0d;
    public static final double MEDIUM_MIN = 720.0d;
    public static final double MIN_WIDTH = 480.0d;
    public static final double MIN_HEIGHT = 270.0d;

    public enum Mode {
        WIDE_DUAL,
        MEDIUM_SINGLE,
        NARROW_PAGED
    }

    public record Geometry(Mode mode, Rect tabs, Rect primary, Rect detail, boolean horizontalOverflow) {
        public Geometry {
            if (mode == null || tabs == null || primary == null || detail == null) {
                throw new IllegalArgumentException("geometry required");
            }
        }
    }

    private RecipeLayout() {
    }

    public static Mode mode(double width) {
        return width >= WIDE_MIN ? Mode.WIDE_DUAL : width >= MEDIUM_MIN ? Mode.MEDIUM_SINGLE : Mode.NARROW_PAGED;
    }

    public static Geometry compute(Rect bounds) {
        if (bounds == null || !Double.isFinite(bounds.x()) || !Double.isFinite(bounds.y())
                || !Double.isFinite(bounds.w()) || !Double.isFinite(bounds.h()) || bounds.w() <= 0 || bounds.h() <= 0) {
            return new Geometry(Mode.NARROW_PAGED, new Rect(0, 0, 1, 1), new Rect(0, 1, 1, 1),
                    new Rect(0, 1, 1, 1), false);
        }
        Mode mode = mode(bounds.w());
        double gap = Math.min(8.0d, bounds.w() / 64.0d);
        double tabHeight = Math.min(28.0d, Math.max(1.0d, bounds.h() * 0.12d));
        Rect tabs = new Rect(bounds.x(), bounds.y(), bounds.w(), tabHeight);
        double bodyY = bounds.y() + tabHeight;
        double bodyH = Math.max(1.0d, bounds.h() - tabHeight);
        double pad = Math.min(8.0d, bounds.w() / 80.0d);
        double innerX = bounds.x() + pad;
        double innerW = Math.max(1.0d, bounds.w() - 2.0d * pad);
        if (mode == Mode.WIDE_DUAL) {
            double primaryW = Math.max(1.0d, innerW * 0.52d - gap / 2.0d);
            double detailW = Math.max(1.0d, innerW - primaryW - gap);
            return new Geometry(mode, tabs, new Rect(innerX, bodyY + pad, primaryW, Math.max(1.0d, bodyH - 2 * pad)),
                    new Rect(innerX + primaryW + gap, bodyY + pad, detailW, Math.max(1.0d, bodyH - 2 * pad)), false);
        }
        if (mode == Mode.MEDIUM_SINGLE) {
            return new Geometry(mode, tabs, new Rect(innerX, bodyY + pad, innerW, Math.max(1.0d, bodyH - 2 * pad)),
                    new Rect(innerX, bodyY + pad, innerW, Math.max(1.0d, bodyH - 2 * pad)), false);
        }
        // Narrow (<720), including 480x270: one layer at a time, never wider than the host bounds.
        return new Geometry(mode, tabs, new Rect(innerX, bodyY + pad, innerW, Math.max(1.0d, bodyH - 2 * pad)),
                new Rect(innerX, bodyY + pad, innerW, Math.max(1.0d, bodyH - 2 * pad)), false);
    }

    public static Rect tabRect(Rect tabs, int index, int count) {
        if (count <= 0) return tabs;
        double w = Math.max(1.0d, tabs.w() / count);
        return new Rect(tabs.x() + index * w, tabs.y(), Math.min(w, Math.max(1.0d, tabs.x() + tabs.w() - tabs.x() - index * w)),
                tabs.h());
    }
}
