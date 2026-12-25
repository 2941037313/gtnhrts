package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;

/** Read-only dynamic island painter; expand/collapse changes local OverlayViewState only. */
public final class IslandOverlay {
    private IslandOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, ThemeStyle theme, TextMeasurer text, boolean expanded) {
        if (canvas == null || overlay == null || theme == null || text == null) return;
        Rect b = overlay.screenBounds();
        if (b == null || !Double.isFinite(b.x()) || !Double.isFinite(b.y()) || !Double.isFinite(b.w()) || !Double.isFinite(b.h()) || b.w() <= 0.0d || b.h() <= 0.0d) return;
        double radius = Math.min(b.h() / 2.0d, theme.metric(ThemeKeys.RADIUS_LG));
        canvas.pushClip(b);
        try {
            canvas.fillRoundRect(b, theme.argb(ThemeKeys.BG_PANEL_ALT), radius);
            canvas.strokeRoundRect(b, theme.argb(ThemeKeys.BORDER), theme.metric(ThemeKeys.BORDER_WIDTH), radius);
            double pad = Math.max(3.0d, theme.metric(ThemeKeys.SPACING) * 0.35d);
            double dot = Math.min(10.0d, Math.max(4.0d, b.h() * 0.18d));
            canvas.fillRoundRect(new Rect(b.x() + pad, b.y() + (b.h() - dot) / 2.0d, dot, dot),
                    Boolean.TRUE.equals(overlay.data().get("warning")) ? theme.argb(ThemeKeys.WARN) : theme.argb(ThemeKeys.ACCENT), dot / 2.0d);
            if (expanded) {
                double top = b.y() + pad + dot;
                double width = Math.max(0.0d, b.w() - pad * 2.0d);
                String key = overlay.data().get("titleKey") instanceof String s && !s.isBlank() ? s : "rts.ui.overlay.island.session";
                TextLayout.Result layout = TextLayout.layout(text, key, theme.metric(ThemeKeys.FONT_SCALE), width, 2, TextAlign.LEFT);
                canvas.pushTranslate(b.x() + pad, top + pad);
                canvas.drawText(layout, TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                canvas.pop();
                double barY = top + pad + layout.height() + theme.metric(ThemeKeys.SPACING);
                for (int i = 0; i < 3 && barY + 3.0d <= b.y() + b.h() - pad; i++, barY += 7.0d)
                    canvas.fillRoundRect(new Rect(b.x() + pad, barY, Math.max(8.0d, width * (0.85d - i * 0.18d)), 3.0d),
                            theme.argb(i == 0 ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED), 1.5d);
            }
        } finally { canvas.popClip(); }
    }
}
