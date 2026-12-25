package com.gtnhrts.rts.ui.kit.widget;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Vertical scrollbar geometry and drag/wheel mapping; clamps exactly like P104 ScrollState. */
public final class Scrollbar {
    private final double minThumb;
    public Scrollbar(ThemeStyle style) {
        Objects.requireNonNull(style, "style");
        double spacing = style.metric("spacing");
        this.minThumb = Math.max(1.0d, Double.isFinite(spacing) && spacing > 0.0d ? spacing * 2.0d : 2.0d);
    }
    public double minThumb() { return minThumb; }
    public static double maxOffset(double content, double viewport) {
        if (!Double.isFinite(content) || !Double.isFinite(viewport)) return 0.0d;
        return Math.max(0.0d, content - Math.max(0.0d, viewport));
    }
    public static double clampOffset(double offset, double content, double viewport) {
        double max = maxOffset(content, viewport);
        if (!Double.isFinite(offset)) return 0.0d;
        return Math.max(0.0d, Math.min(max, offset));
    }
    public Rect thumbRect(Rect track, double content, double viewport, double offset) {
        if (track == null || !Double.isFinite(track.x()) || !Double.isFinite(track.y()) || !(track.w() > 0.0d) || !(track.h() > 0.0d)) return new Rect(0, 0, 0, 0);
        double c = Double.isFinite(content) && content > 0.0d ? content : 0.0d;
        double v = Double.isFinite(viewport) && viewport > 0.0d ? viewport : 0.0d;
        double max = Math.max(0.0d, c - v);
        double clamped = clampOffset(offset, c, v);
        double h = c <= v || c <= 0.0d ? track.h() : Math.min(track.h(), Math.max(minThumb, track.h() * v / c));
        double travel = track.h() - h;
        double y = track.y() + (max > 0.0d && travel > 0.0d ? travel * (clamped / max) : 0.0d);
        return new Rect(track.x(), y, track.w(), h);
    }
    public double offsetForDrag(double pointer, Rect track, double content, double viewport) {
        if (track == null || !Double.isFinite(pointer) || !(track.h() > 0.0d)) return 0.0d;
        double max = maxOffset(content, viewport);
        if (max <= 0.0d) return 0.0d;
        double h = thumbRect(track, content, viewport, 0.0d).h();
        double travel = track.h() - h;
        if (travel <= 0.0d) return 0.0d;
        double fraction = (pointer - track.y() - h / 2.0d) / travel;
        return Math.max(0.0d, Math.min(1.0d, fraction)) * max;
    }
    public double scrollByWheel(double offset, double delta, double content, double viewport) {
        double combined = Double.isFinite(offset) ? offset : 0.0d;
        if (Double.isFinite(delta)) combined += delta;
        return clampOffset(combined, content, viewport);
    }
}
