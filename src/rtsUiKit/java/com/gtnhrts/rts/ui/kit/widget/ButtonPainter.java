package com.gtnhrts.rts.ui.kit.widget;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Paints from ThemeStyle tokens only; no literal palette colours and no shortcut hint glyphs. */
public final class ButtonPainter {
    private ButtonPainter() { }
    private static final String BG_ALT = "bg.panelAlt", BORDER = "border", TEXT = "text", MUTED = "text.muted";
    private static final String ACCENT = "accent", DANGER = "danger", FOCUS = "focus";
    private static final String RADIUS = "radius.md", BORDER_WIDTH = "border.width", SPACING = "spacing", FONT = "font.scale";
    public static void paint(Canvas2D canvas, ButtonModel model, Rect bounds, ThemeStyle style, TextMeasurer measurer) {
        Objects.requireNonNull(canvas, "canvas"); Objects.requireNonNull(model, "model"); Objects.requireNonNull(style, "style");
        if (bounds == null || !Double.isFinite(bounds.x()) || !Double.isFinite(bounds.y()) || bounds.w() <= 0.0d || bounds.h() <= 0.0d) return;
        double radius = Math.max(0.0d, style.metric(RADIUS));
        double border = Math.max(0.0d, style.metric(BORDER_WIDTH));
        boolean active = model.enabled();
        int bg = switch (model.variant()) {
            case PRIMARY -> active ? style.argb(ACCENT) : style.argb(BG_ALT);
            case DANGER -> active ? style.argb(DANGER) : style.argb(BG_ALT);
            case SECONDARY -> style.argb(BG_ALT);
            case GHOST -> 0;
        };
        if (bg != 0) canvas.fillRoundRect(bounds, bg, radius);
        if (active && model.hovered() && model.variant() == ButtonModel.ButtonVariant.GHOST) {
            canvas.fillRoundRect(bounds, style.argb(BG_ALT), radius);
        }
        boolean ring = model.focused();
        boolean hoverOrPress = active && (model.hovered() || model.pressed());
        int strokeColor = ring ? style.argb(FOCUS) : hoverOrPress ? style.argb(FOCUS) : style.argb(BORDER);
        double sw = ring ? Math.max(1.0d, border) : active && model.pressed() ? Math.max(1.0d, border * 2.0d)
                : hoverOrPress ? Math.max(1.0d, border) : border;
        if (sw > 0.0d && (model.variant() != ButtonModel.ButtonVariant.GHOST || ring || hoverOrPress)) {
            canvas.strokeRoundRect(bounds, strokeColor, sw, radius);
        }
        if (ring) {
            double inset = Math.max(1.0d, border + 1.0d);
            if (bounds.w() > 2.0d * inset && bounds.h() > 2.0d * inset) {
                canvas.strokeRoundRect(new Rect(bounds.x() + inset, bounds.y() + inset, bounds.w() - 2.0d * inset, bounds.h() - 2.0d * inset),
                        style.argb(FOCUS), 1.0d, Math.max(0.0d, radius - inset));
            }
        }
        if (measurer == null || model.label().isEmpty()) return;
        double pad = Math.max(0.0d, style.metric(SPACING));
        double inner = bounds.w() - 2.0d * pad;
        if (inner <= 0.0d) return;
        TextStyle ts = new TextStyle(style.metric(FONT), style.argb(active ? TEXT : MUTED), style.dark(), TextAlign.CENTER);
        TextLayout.Result layout = TextLayout.layout(measurer, model.label(), ts.fontScale(), inner, 1, TextAlign.CENTER);
        if (layout.lines().isEmpty()) return;
        canvas.pushTranslate(bounds.x() + pad, bounds.y() + Math.max(0.0d, (bounds.h() - layout.height()) / 2.0d));
        canvas.drawText(layout, ts);
        canvas.pop();
    }
}
