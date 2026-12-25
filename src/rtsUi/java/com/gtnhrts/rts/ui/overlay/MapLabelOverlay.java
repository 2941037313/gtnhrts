package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Map;

/** Projected label with deterministic TextLayout ellipsis and budget; no overlap promise beyond clip. */
public final class MapLabelOverlay {
    private MapLabelOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, MapProjectionAdapter projection, ThemeStyle theme,
            TextMeasurer measurer, OverlayFrameBudget budget) {
        if (canvas == null || overlay == null || projection == null || theme == null || measurer == null || budget == null) return;
        Map<String, Object> d = overlay.data();
        double x = number(d.get("x")), y = number(d.get("y")), z = number(d.get("z"));
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        double[] p = projection.worldToScreen(x, y, z);
        if (!MapPathOverlay.finite(p)) return;
        if (!budget.acceptLabel()) { budget.markTruncated(); return; }
        String key = d.get("textKey") instanceof String s && !s.isBlank() ? s : "rts.ui.overlay.map.label";
        double maxW = Math.max(48.0d, Math.min(160.0d, projection.bounds().w() * 0.25d));
        double fontScale = theme.metric(ThemeKeys.FONT_SCALE);
        TextLayout.Result layout = TextLayout.layout(measurer, key, fontScale, maxW, 2, TextAlign.LEFT);
        double pad = Math.max(2.0d, theme.metric(ThemeKeys.SPACING) * 0.25d);
        double w = Math.max(12.0d, layout.width() + pad * 2.0d), h = Math.max(10.0d, layout.height() + pad * 2.0d);
        double vx = Math.max(0.0d, Math.min(p[0] - w / 2.0d, projection.bounds().w() - w));
        double vy = Math.max(0.0d, Math.min(p[1] - h - 2.0d, projection.bounds().h() - h));
        canvas.fillRoundRect(new com.gtnhrts.rts.api.ui.Rect(vx, vy, w, h), theme.argb(ThemeKeys.BG_PANEL_ALT), theme.metric(ThemeKeys.RADIUS_SM));
        canvas.strokeRoundRect(new com.gtnhrts.rts.api.ui.Rect(vx, vy, w, h), theme.argb(ThemeKeys.BORDER),
                Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)), theme.metric(ThemeKeys.RADIUS_SM));
        canvas.pushTranslate(vx + pad, vy + pad);
        canvas.drawText(layout, TextStyle.of(fontScale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
        canvas.pop();
    }
    private static double number(Object value) { return value instanceof Number n ? n.doubleValue() : Double.NaN; }
}
