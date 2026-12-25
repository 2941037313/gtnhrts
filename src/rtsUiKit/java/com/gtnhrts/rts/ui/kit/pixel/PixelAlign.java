package com.gtnhrts.rts.ui.kit.pixel;

import com.gtnhrts.rts.api.ui.Rect;

/** Pure physical-pixel geometry snapping. ppu is gui scale times device pixel ratio. */
public final class PixelAlign {
    private PixelAlign() { }
    private static boolean ok(double v) { return Double.isFinite(v); }
    public static double snap(double v, double ppu) {
        if (!ok(v) || !ok(ppu) || ppu <= 0.0d) return ok(v) ? v : 0.0d;
        double scaled = v * ppu;
        if (!ok(scaled)) return v;
        double r = Math.rint(scaled) / ppu;
        return r == 0.0d ? 0.0d : r;
    }
    public static Rect snapRect(Rect rect, double ppu) {
        if (rect == null) return new Rect(0, 0, 0, 0);
        double left = snap(rect.x(), ppu);
        double top = snap(rect.y(), ppu);
        double right = snap(rect.x() + rect.w(), ppu);
        double bottom = snap(rect.y() + rect.h(), ppu);
        return new Rect(left, top, Math.max(0.0d, right - left), Math.max(0.0d, bottom - top));
    }
    public static double hairline(double ppu) { return ok(ppu) && ppu > 0.0d ? 1.0d / ppu : 1.0d; }
}
