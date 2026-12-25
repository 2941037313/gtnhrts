package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Map;

/** Projected 2D marker/ore/container outline indicator; never scans or inspects world entities. */
public final class MapMarkerOverlay {
    private MapMarkerOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, MapProjectionAdapter projection, ThemeStyle theme,
            OverlayFrameBudget budget, boolean selected) {
        if (canvas == null || overlay == null || projection == null || theme == null || budget == null) return;
        Map<String, Object> d = overlay.data();
        double x = number(d.get("x")), y = number(d.get("y")), z = number(d.get("z"));
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        double[] p = projection.worldToScreen(x, y, z);
        if (!MapPathOverlay.finite(p)) return;
        String kind = String.valueOf(d.getOrDefault("markerKind", "MARKER"));
        int color = "ORE".equalsIgnoreCase(kind) ? theme.argb(ThemeKeys.OK)
                : "CONTAINER".equalsIgnoreCase(kind) ? theme.argb(ThemeKeys.ACCENT)
                : "WARNING".equalsIgnoreCase(kind) ? theme.argb(ThemeKeys.WARN) : theme.argb(ThemeKeys.DANGER);
        double size = Math.max(4.0d, Math.min(14.0d, d.get("size") instanceof Number n ? n.doubleValue() : 8.0d));
        size = Math.min(size, Math.max(4.0d, Math.min(projection.bounds().w(), projection.bounds().h()) * 0.05d));
        Rect shape = new Rect(p[0] - size / 2.0d, p[1] - size / 2.0d, size, size);
        if (!projection.inside(shape)) return;
        if (!budget.acceptMarker()) { budget.markTruncated(); return; }
        canvas.fillRoundRect(shape, color, Math.min(3.0d, size / 2.0d));
        if (selected) canvas.strokeRect(new Rect(shape.x() - 2.0d, shape.y() - 2.0d, shape.w() + 4, shape.h() + 4),
                theme.argb(ThemeKeys.FOCUS), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)));
        if (d.get("iconKey") instanceof String icon && !icon.isBlank() && !"ORE".equalsIgnoreCase(kind)
                && !"CONTAINER".equalsIgnoreCase(kind)) canvas.drawIcon(icon, shape, color);
    }
    private static double number(Object value) { return value instanceof Number n ? n.doubleValue() : Double.NaN; }
}
