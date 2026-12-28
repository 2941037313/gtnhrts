package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.ui.Rect;

/** Pure geometry from host-provided bounds; breakpoints never derive from physical pixels. */
public final class StorageLayout {
    public static final double WIDE_MIN = 1080.0d;
    public static final double MEDIUM_MIN = 720.0d;
    public static final double MIN_WIDTH = 480.0d;
    public static final double MIN_HEIGHT = 270.0d;

    public enum Mode { WIDE_DUAL, MEDIUM_SINGLE, NARROW_PAGED }

    public record Geometry(Mode mode, Rect tabs, Rect primary, Rect detail, Rect actions, boolean horizontalOverflow) {
        public Geometry {
            if (mode == null || tabs == null || primary == null || detail == null || actions == null)
                throw new IllegalArgumentException("geometry required");
        }
    }

    private StorageLayout() { }

    public static Mode mode(double width) {
        return width >= WIDE_MIN ? Mode.WIDE_DUAL : width >= MEDIUM_MIN ? Mode.MEDIUM_SINGLE : Mode.NARROW_PAGED;
    }

    public static Geometry compute(Rect bounds) {
        if (bounds == null || !Double.isFinite(bounds.x()) || !Double.isFinite(bounds.y())
                || !Double.isFinite(bounds.w()) || !Double.isFinite(bounds.h())
                || bounds.w() <= 0.0d || bounds.h() <= 0.0d) {
            Rect tiny = new Rect(0, 0, 1, 1);
            return new Geometry(Mode.NARROW_PAGED, tiny, tiny, tiny, tiny, false);
        }
        Mode mode = mode(bounds.w());
        double pad = Math.min(8.0d, bounds.w() / 80.0d);
        double gap = Math.min(8.0d, bounds.w() / 64.0d);
        double tabH = Math.min(28.0d, Math.max(1.0d, bounds.h() * 0.12d));
        Rect tabs = new Rect(bounds.x(), bounds.y(), bounds.w(), tabH);
        double bodyY = bounds.y() + tabH + pad;
        double bodyH = Math.max(1.0d, bounds.h() - tabH - 2.0d * pad);
        double innerX = bounds.x() + pad;
        double innerW = Math.max(1.0d, bounds.w() - 2.0d * pad);
        double actionH = Math.min(24.0d, Math.max(1.0d, bodyH * 0.18d));
        Rect actions = new Rect(innerX, bounds.y() + bounds.h() - pad - actionH, innerW, actionH);
        double contentH = Math.max(1.0d, bodyH - actionH - gap);
        if (mode == Mode.WIDE_DUAL) {
            double primaryW = Math.max(1.0d, innerW * 0.52d - gap / 2.0d);
            double detailW = Math.max(1.0d, innerW - primaryW - gap);
            return new Geometry(mode, tabs, new Rect(innerX, bodyY, primaryW, contentH),
                    new Rect(innerX + primaryW + gap, bodyY, detailW, contentH), actions, false);
        }
        Rect primary = new Rect(innerX, bodyY, innerW, contentH);
        return new Geometry(mode, tabs, primary, primary, actions, false);
    }

    public static Rect tabRect(Rect tabs, int index, int count) {
        if (tabs == null || count <= 0) return tabs;
        double w = Math.max(1.0d, tabs.w() / count);
        double x = tabs.x() + Math.min(index, count - 1) * w;
        return new Rect(x, tabs.y(), Math.min(w, Math.max(1.0d, tabs.x() + tabs.w() - x)), tabs.h());
    }
}
