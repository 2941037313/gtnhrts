package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;

/** Local notification painter; ERROR pips remain visibly distinct until dismissed. */
public final class NotificationOverlay {
    private NotificationOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, ThemeStyle theme, TextMeasurer text, boolean muted) {
        if (canvas == null || overlay == null || theme == null || text == null) return;
        Rect b = overlay.screenBounds();
        if (b == null || !Double.isFinite(b.x()) || !Double.isFinite(b.y()) || !Double.isFinite(b.w()) || !Double.isFinite(b.h()) || b.w() <= 0.0d || b.h() <= 0.0d) return;
        String severity = String.valueOf(overlay.data().getOrDefault("severity", "INFO"));
        int accent = "ERROR".equalsIgnoreCase(severity) ? theme.argb(ThemeKeys.DANGER)
                : "WARN".equalsIgnoreCase(severity) ? theme.argb(ThemeKeys.WARN) : theme.argb(ThemeKeys.ACCENT);
        canvas.pushClip(b);
        try {
            canvas.fillRoundRect(b, theme.argb(ThemeKeys.BG_PANEL), theme.metric(ThemeKeys.RADIUS_SM));
            canvas.strokeRoundRect(b, muted ? theme.argb(ThemeKeys.TEXT_MUTED) : theme.argb(ThemeKeys.BORDER),
                    theme.metric(ThemeKeys.BORDER_WIDTH), theme.metric(ThemeKeys.RADIUS_SM));
            double pad = Math.max(3.0d, theme.metric(ThemeKeys.SPACING) * 0.3d);
            double close = Math.min(Math.max(8.0d, b.h() - pad * 2.0d), 18.0d);
            Rect closeBox = new Rect(b.x() + b.w() - close - pad, b.y() + pad, close, close);
            canvas.fillRoundRect(new Rect(b.x() + pad, b.y() + pad, 4.0d, Math.max(4.0d, b.h() - pad * 2.0d)), accent, 2.0d);
            canvas.strokeRect(closeBox, theme.argb(ThemeKeys.TEXT_MUTED), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)));
            canvas.drawLine(closeBox.x() + close * 0.25d, closeBox.y() + close * 0.25d, closeBox.x() + close * 0.75d, closeBox.y() + close * 0.75d,
                    theme.argb(ThemeKeys.TEXT_MUTED), 1.0d);
            String key = overlay.data().get("messageKey") instanceof String s && !s.isBlank() ? s : "rts.ui.overlay.notification.empty";
            double tx = b.x() + pad + 8.0d, tw = Math.max(0.0d, closeBox.x() - tx - pad);
            if (tw > 0.0d && b.h() > pad * 2.0d) {
                TextLayout.Result layout = TextLayout.layout(text, key, theme.metric(ThemeKeys.FONT_SCALE), tw, 2, TextAlign.LEFT);
                canvas.pushTranslate(tx, b.y() + pad);
                canvas.drawText(layout, TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), muted ? theme.argb(ThemeKeys.TEXT_MUTED) : theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                canvas.pop();
            }
        } finally { canvas.popClip(); }
    }
}
