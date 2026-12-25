package com.gtnhrts.rts.ui.kit.widget;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Paints input chrome/selection/caret/preedit only; host input routing and IME ownership live elsewhere. */
public final class TextInputPainter {
    private TextInputPainter() { }
    public static void paint(Canvas2D canvas, TextInputModel model, Rect bounds, ThemeStyle style, TextMeasurer measurer, boolean focused) {
        Objects.requireNonNull(canvas); Objects.requireNonNull(model); Objects.requireNonNull(style);
        if (bounds == null || !Double.isFinite(bounds.x()) || !Double.isFinite(bounds.y()) || bounds.w() <= 0 || bounds.h() <= 0) return;
        double radius = Math.max(0.0d, style.metric("radius.sm"));
        canvas.fillRoundRect(bounds, style.argb("bg.panelAlt"), radius);
        double sw = style.metric("border.width");
        if (!Double.isFinite(sw) || sw <= 0.0d) sw = 1.0d;
        canvas.strokeRoundRect(bounds, style.argb(focused ? "focus" : "border"), sw, radius);
        if (measurer == null) return;
        double fs = style.metric("font.scale"); if (!Double.isFinite(fs) || fs <= 0.0d) fs = 1.0d;
        double pad = Math.max(0.0d, style.metric("spacing"));
        double innerW = Math.max(0.0d, bounds.w() - 2.0d * pad);
        double lineH = measurer.lineHeight(fs); if (!Double.isFinite(lineH) || lineH < 0.0d) lineH = 0.0d;
        double textX = bounds.x() + pad;
        double textY = bounds.y() + Math.max(0.0d, (bounds.h() - lineH) / 2.0d);
        String text = model.text();
        int caret = Math.max(0, Math.min(model.caret(), text.length()));
        TextStyle base = new TextStyle(fs, style.argb("text"), style.dark(), TextAlign.LEFT);
        if (model.hasSelection() && innerW > 0.0d) {
            int s = Math.max(0, Math.min(model.selectionStart(), text.length())), e = Math.max(s, Math.min(model.selectionEnd(), text.length()));
            double sx = textX + measurer.width(text.substring(0, s), fs);
            double ex = textX + measurer.width(text.substring(0, e), fs);
            canvas.fillRect(new Rect(sx, textY, Math.max(0.0d, ex - sx), lineH), style.argb("focus"));
        }
        if (!text.isEmpty()) {
            int maxLines = model.multiline() ? 4096 : 1;
            TextLayout.Result layout = TextLayout.layout(measurer, text, fs, innerW, maxLines, TextAlign.LEFT);
            canvas.pushTranslate(textX, textY);
            canvas.drawText(layout, base);
            canvas.pop();
        }
        if (text.isEmpty() && model.preedit().isEmpty() && !model.placeholder().isEmpty()) {
            TextStyle muted = new TextStyle(fs, style.argb("text.muted"), style.dark(), TextAlign.LEFT);
            TextLayout.Result layout = TextLayout.layout(measurer, model.placeholder(), fs, innerW, 1, TextAlign.LEFT);
            canvas.pushTranslate(textX, textY);
            canvas.drawText(layout, muted);
            canvas.pop();
        }
        double before = measurer.width(text.substring(0, caret), fs);
        double px = textX + before;
        if (!model.preedit().isEmpty()) {
            double pw = measurer.width(model.preedit(), fs);
            TextStyle preedit = new TextStyle(fs, style.argb("text.muted"), style.dark(), TextAlign.LEFT);
            TextLayout.Result layout = TextLayout.layout(measurer, model.preedit(), fs, Math.max(1.0d, innerW), 1, TextAlign.LEFT);
            canvas.pushTranslate(px, textY);
            canvas.drawText(layout, preedit);
            canvas.pop();
            canvas.drawLine(px, textY + lineH, px + pw, textY + lineH, style.argb("focus"), 1.0d);
        }
        if (focused) canvas.drawLine(px, textY, px, textY + lineH, style.argb("focus"), 1.0d);
    }
}
