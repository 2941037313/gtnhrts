package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.MapProjection;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.*;

/**
 * Orthographic top-down virtual-pixel projection built from a read-only map view map plus the
 * same P106 Viewport as overlay painting/hit-testing. No camera, entity or world access.
 */
public final class MapProjectionAdapter implements MapProjection {
    public static final String SECTION = "overlay.map.view";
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
    public static MapProjectionAdapter fromSections(Map<String, Object> sections, Viewport viewport) {
        if (sections == null || viewport == null) throw invalid("missing");
        Object raw = sections.get(SECTION);
        if (!(raw instanceof Map<?, ?> map)) throw invalid("noView");
        if (map.containsKey("available") && Boolean.FALSE.equals(map.get("available"))) throw invalid("unavailable");
        if (map.containsKey("unknown") && Boolean.TRUE.equals(map.get("unknown"))) throw invalid("unknown");
        double ax = number(map, "anchorX"), ay = number(map, "anchorY"), az = number(map, "anchorZ");
        double sx = number(map, "screenX"), sy = number(map, "screenY");
        double scale = positive(map, "pixelsPerUnit");
        double vertical = map.containsKey("verticalScale") ? positive(map, "verticalScale") : 1.0d;
        if (viewport.fallback()) throw invalid("viewport");
        Rect clip = new Rect(0.0d, 0.0d, viewport.uiWidth(), viewport.uiHeight());
        if (clip == null || !finite(clip.x(), clip.y(), clip.w(), clip.h()) || clip.w() <= 0.0d || clip.h() <= 0.0d)
            throw invalid("viewport");
        return new MapProjectionAdapter(viewport, ax, ay, az, sx, sy, scale, vertical, clip);
    }
    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException("RTS-UI-007:" + reason); }
    private static double number(Map<?, ?> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Number n)) throw invalid(key);
        double d = n.doubleValue(); if (!Double.isFinite(d)) throw invalid(key); return d;
    }
    private static double positive(Map<?, ?> map, String key) { double d = number(map, key); if (d <= 0.0d) throw invalid(key); return d; }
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
    public static Map<String, Object> readViewSection(Map<String, Object> sections) {
        if (sections == null) return null;
        Object raw = sections.get(SECTION);
        if (!(raw instanceof Map<?, ?> map)) return null;
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) if (entry.getKey() instanceof String key) copy.put(key, entry.getValue());
        return copy;
    }
}
