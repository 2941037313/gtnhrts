package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Map;

/** Read-only compact HUD painter; pass-through and never an input consumer. */
public final class HudOverlay {
    private HudOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, ThemeStyle theme, TextMeasurer text) {
        if (canvas == null || overlay == null || theme == null || text == null) return;
        Rect b = overlay.screenBounds();
        if (!finite(b)) return;
        Map<String, Object> d = overlay.data();
        boolean compact = b.w() < 300.0d || b.h() < 36.0d;
        canvas.pushClip(b);
        try {
            canvas.fillRoundRect(b, theme.argb(ThemeKeys.BG_PANEL), theme.metric(ThemeKeys.RADIUS_SM));
            canvas.strokeRoundRect(b, theme.argb(ThemeKeys.BORDER), theme.metric(ThemeKeys.BORDER_WIDTH), theme.metric(ThemeKeys.RADIUS_SM));
            double pad = Math.max(2.0d, theme.metric(ThemeKeys.SPACING) * 0.25d);
            double dot = Math.min(10.0d, Math.max(4.0d, b.h() - pad * 2.0d));
            int color = Boolean.TRUE.equals(d.get("emergency")) ? theme.argb(ThemeKeys.DANGER)
                    : Boolean.TRUE.equals(d.get("paused")) ? theme.argb(ThemeKeys.WARN)
                    : Boolean.TRUE.equals(d.get("automation")) ? theme.argb(ThemeKeys.OK) : theme.argb(ThemeKeys.TEXT_MUTED);
            canvas.fillRoundRect(new Rect(b.x() + pad, b.y() + (b.h() - dot) / 2.0d, dot, dot), color, dot / 2.0d);
            if (!compact) {
                double x = b.x() + pad * 2.0d + dot;
                double tw = Math.max(0.0d, b.x() + b.w() - x - pad);
                if (tw > 0.0d) {
                    String key = textKey(d, "titleKey", "rts.ui.overlay.hud.title");
                    TextLayout.Result layout = TextLayout.layout(text, key, theme.metric(ThemeKeys.FONT_SCALE), tw, 1, TextAlign.LEFT);
                    canvas.pushTranslate(x, b.y() + Math.max(pad, (b.h() - layout.height()) / 2.0d));
                    canvas.drawText(layout, TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                    canvas.pop();
                }
            }
        } finally { canvas.popClip(); }
    }
    private static String textKey(Map<String, Object> data, String key, String fallback) {
        Object v = data.get(key); return v instanceof String s && !s.isBlank() ? s : fallback;
    }
    private static boolean finite(Rect r) {
        return r != null && Double.isFinite(r.x()) && Double.isFinite(r.y()) && Double.isFinite(r.w()) && Double.isFinite(r.h()) && r.w() > 0.0d && r.h() > 0.0d;
    }
}
