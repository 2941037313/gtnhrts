package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.MapProjection;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.Viewport;

/**
 * Orthographic top-down virtual-pixel projection built from a read-only map view map plus the
 * same P106 Viewport as overlay painting/hit-testing. No camera, entity or world access.
 */
public final class MapProjectionAdapter implements MapProjection {
    /** Explicit read-only projection port; real P026/P087 adapters can implement it when typed views land. */
    @FunctionalInterface
    public interface Factory { MapProjectionAdapter create(Viewport viewport); }
    private final Viewport viewport;
    private final double anchorX, anchorY, anchorZ, screenX, screenY, pixelsPerUnit, verticalScale;
    private final double clipX, clipY, clipW, clipH;
    private MapProjectionAdapter(Viewport viewport, double anchorX, double anchorY, double anchorZ, double screenX,
            double screenY, double pixelsPerUnit, double verticalScale, Rect clip) {
        this.viewport = viewport; this.anchorX = anchorX; this.anchorY = anchorY; this.anchorZ = anchorZ;
        this.screenX = screenX; this.screenY = screenY; this.pixelsPerUnit = pixelsPerUnit;
        this.verticalScale = verticalScale;
        this.clipX = clip.x(); this.clipY = clip.y(); this.clipW = clip.w(); this.clipH = clip.h();
    }
    public static MapProjectionAdapter of(Viewport viewport, double anchorX, double anchorY, double anchorZ,
            double screenX, double screenY, double pixelsPerUnit, double verticalScale) {
        if (viewport == null || viewport.fallback() || !finite(anchorX, anchorY, anchorZ, screenX, screenY, pixelsPerUnit, verticalScale)
                || pixelsPerUnit <= 0.0d || verticalScale <= 0.0d) throw invalid("view");
        Rect clip = new Rect(0.0d, 0.0d, viewport.uiWidth(), viewport.uiHeight());
        if (!finite(clip.x(), clip.y(), clip.w(), clip.h()) || clip.w() <= 0.0d || clip.h() <= 0.0d) throw invalid("viewport");
        return new MapProjectionAdapter(viewport, anchorX, anchorY, anchorZ, screenX, screenY, pixelsPerUnit, verticalScale, clip);
    }
    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException("RTS-UI-007:" + reason); }
    private static boolean finite(double... values) { for (double v : values) if (!Double.isFinite(v)) return false; return true; }
    public Viewport viewport() { return viewport; }
    public Rect bounds() { return new Rect(clipX, clipY, clipW, clipH); }
    @Override public double[] worldToScreen(double x, double y, double z) {
        if (!finite(x, y, z)) throw invalid("world");
        double sx = screenX + (x - anchorX) * pixelsPerUnit;
        double sy = screenY + (z - anchorZ) * pixelsPerUnit - (y - anchorY) * verticalScale;
        return new double[]{sx, sy, y};
    }
    @Override public double[] screenToWorld(double sx, double sy, double anchorYValue) {
        if (!finite(sx, sy, anchorYValue)) throw invalid("screen");
        double x = anchorX + (sx - screenX) / pixelsPerUnit;
        double z = anchorZ + (sy - screenY + (anchorYValue - anchorY) * verticalScale) / pixelsPerUnit;
        return new double[]{x, anchorYValue, z};
    }
    public boolean inside(Rect rect) {
        return rect != null && finite(rect.x(), rect.y(), rect.w(), rect.h()) && rect.w() > 0.0d && rect.h() > 0.0d
                && rect.x() < clipX + clipW && rect.y() < clipY + clipH && rect.x() + rect.w() > clipX && rect.y() + rect.h() > clipY;
    }
}
