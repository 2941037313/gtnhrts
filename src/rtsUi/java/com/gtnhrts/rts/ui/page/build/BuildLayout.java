package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import java.util.Objects;

/** Breakpoint/layout arithmetic only: wide three panes, medium/narrow single pane with page detail. */
public record BuildLayout(Rect bounds, Rect tabStrip, Rect primary, Rect detail, Rect materials, boolean wide,
        boolean medium, boolean narrow, double scale) {
    public BuildLayout {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(tabStrip, "tabStrip");
        Objects.requireNonNull(primary, "primary");
        Objects.requireNonNull(detail, "detail");
        Objects.requireNonNull(materials, "materials");
        if (scale <= 0.0d) throw new IllegalArgumentException("scale must be positive");
    }

    public static BuildLayout compute(Rect bounds, double themeScale, double spacing) {
        Objects.requireNonNull(bounds, "bounds");
        double scale = themeScale > 0.0d ? themeScale : 1.0d;
        double gap = Math.max(6, Math.min(10, spacing));
        boolean wide = bounds.w() >= 1080.0d;
        boolean medium = !wide && bounds.w() >= 720.0d;
        boolean narrow = bounds.w() < 720.0d;
        double tabHeight = Math.min(bounds.h(), Math.max(28, 16 * scale + 10));
        Rect tabs = new Rect(bounds.x(), bounds.y(), Math.max(0.0d, bounds.w()), tabHeight);
        double top = bounds.y() + tabHeight + gap;
        double height = Math.max(0.0d, bounds.y() + bounds.h() - top);
        if (wide) {
            double usable = Math.max(0.0d, bounds.w() - gap * 2.0d);
            double primaryWidth = Math.floor(usable * 0.42d);
            double detailWidth = Math.floor(usable * 0.30d);
            double materialWidth = Math.max(0.0d, usable - primaryWidth - detailWidth);
            double x = bounds.x();
            Rect primary = new Rect(x, top, primaryWidth, height);
            Rect detail = new Rect(primary.x() + primary.w() + gap, top, detailWidth, height);
            Rect materials = new Rect(detail.x() + detail.w() + gap, top, materialWidth, height);
            return new BuildLayout(bounds, tabs, primary, detail, materials, true, false, false, scale);
        }
        double innerWidth = Math.max(0.0d, bounds.w());
        Rect primary = new Rect(bounds.x(), top, innerWidth, height);
        Rect detail = new Rect(primary.x(), primary.y(), medium || narrow ? innerWidth : 0.0d, height);
        Rect materials = new Rect(detail.x(), detail.y(), medium || narrow ? innerWidth : 0.0d, height);
        return new BuildLayout(bounds, tabs, primary, detail, materials, false, medium, narrow, scale);
    }
}
