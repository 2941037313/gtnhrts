package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Locale;

/** Read-only 2D projection status indicator (five states incl blocked/mismatch); never 3D rendering. */
public final class ProjectionOverlay {
    private ProjectionOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, MapProjectionAdapter projection, ThemeStyle theme,
            TextMeasurer text, OverlayFrameBudget budget) {
        if (canvas == null || overlay == null || projection == null || theme == null || text == null || budget == null) return;
        if (!budget.acceptMarker()) { budget.markTruncated(); return; }
        String state = String.valueOf(overlay.data().getOrDefault("state", "UNKNOWN")).toUpperCase(Locale.ROOT);
        boolean blocked = state.equals("BLOCKED") || state.equals("MISSING") || state.equals("MISMATCH");
        int color = state.equals("PLAN") || state.equals("PLANNED") ? theme.argb(ThemeKeys.OK)
                : blocked ? theme.argb(state.equals("MISMATCH") ? ThemeKeys.DANGER : ThemeKeys.WARN)
                : theme.argb(ThemeKeys.ACCENT);
        Rect bounds = overlay.screenBounds();
        if (bounds == null || !Double.isFinite(bounds.x()) || !Double.isFinite(bounds.y()) || !Double.isFinite(bounds.w()) || !Double.isFinite(bounds.h())
                || bounds.w() <= 0.0d || bounds.h() <= 0.0d) bounds = new Rect(0, 0, 120, 24);
        canvas.fillRoundRect(bounds, theme.argb(ThemeKeys.BG_PANEL_ALT), theme.metric(ThemeKeys.RADIUS_SM));
        double pad = Math.max(2.0d, theme.metric(ThemeKeys.SPACING) * 0.25d);
        double dot = Math.min(8.0d, Math.max(4.0d, bounds.h() - pad * 2.0d));
        canvas.fillRoundRect(new Rect(bounds.x() + pad, bounds.y() + (bounds.h() - dot) / 2.0d, dot, dot), color, dot / 2.0d);
        String key = switch (state) { case "PLAN", "PLANNED" -> "rts.ui.overlay.projection.plan";
            case "MISSING" -> "rts.ui.overlay.projection.missing"; case "BLOCKED" -> "rts.ui.overlay.projection.blocked";
            case "MISMATCH" -> "rts.ui.overlay.projection.mismatch"; default -> "rts.ui.overlay.projection.plan"; };
        double tw = Math.max(0.0d, bounds.w() - dot - pad * 3.0d);
        if (tw > 0.0d) {
            TextLayout.Result layout = TextLayout.layout(text, key, theme.metric(ThemeKeys.FONT_SCALE), tw, 1, TextAlign.LEFT);
            canvas.pushTranslate(bounds.x() + pad * 2.0d + dot, bounds.y() + Math.max(pad, (bounds.h() - layout.height()) / 2.0d));
            canvas.drawText(layout, TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            canvas.pop();
        }
    }
}
