package com.gtnhrts.rts.ui.kit.widget;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.runtime.ScrollState;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Paints only the visible range of a ListModel; never iterates all items for drawing. */
public final class ListPainter {
    private ListPainter() { }
    public static void paint(Canvas2D canvas, ListModel model, ScrollState scroll, Rect bounds, ThemeStyle style,
            TextMeasurer measurer, String emptyText) {
        Objects.requireNonNull(canvas); Objects.requireNonNull(model); Objects.requireNonNull(scroll); Objects.requireNonNull(style);
        if (bounds == null || bounds.w() <= 0.0d || bounds.h() <= 0.0d) return;
        double fs = style.metric("font.scale"); if (!Double.isFinite(fs) || fs <= 0.0d) fs = 1.0d;
        canvas.pushClip(bounds);
        canvas.fillRect(bounds, style.argb("bg.panel"));
        if (model.items().isEmpty()) {
            if (measurer != null && emptyText != null && !emptyText.isEmpty()) {
                double lineH = measurer.lineHeight(fs);
                TextStyle ts = new TextStyle(fs, style.argb("text.muted"), style.dark(), TextAlign.CENTER);
                TextLayout.Result layout = TextLayout.layout(measurer, emptyText, fs, Math.max(1.0d, bounds.w()), 1, TextAlign.CENTER);
                canvas.pushTranslate(bounds.x(), bounds.y() + Math.max(0.0d, (bounds.h() - lineH) / 2.0d));
                canvas.drawText(layout, ts); canvas.pop();
            }
            canvas.popClip(); return;
        }
        ListModel.VisibleRange range = model.visibleRange(scroll, bounds.h());
        double pad = Math.max(0.0d, style.metric("spacing"));
        for (int i = range.startIndex(); i < range.endExclusive(); i++) {
            ListModel.Item item = model.items().get(i);
            double y = bounds.y() + i * model.rowHeight() - scroll.offset();
            Rect row = new Rect(bounds.x(), y, bounds.w(), model.rowHeight());
            if (item.id().equals(model.selectedId())) {
                canvas.fillRect(row, style.argb("bg.panelAlt"));
                canvas.strokeRect(new Rect(row.x(), row.y(), row.w(), Math.max(1.0d, row.h() - 1.0d)), style.argb("focus"), 1.0d);
            } else if (item.id().equals(model.hoveredId())) {
                canvas.strokeRect(new Rect(row.x(), row.y(), row.w(), Math.max(1.0d, row.h() - 1.0d)), style.argb("border"), 1.0d);
            }
            if (measurer != null && !item.label().isEmpty()) {
                TextStyle ts = new TextStyle(fs, style.argb(item.enabled() ? "text" : "text.muted"), style.dark(), TextAlign.LEFT);
                TextLayout.Result layout = TextLayout.layout(measurer, item.label(), fs, Math.max(1.0d, row.w() - 2.0d * pad), 1, TextAlign.LEFT);
                double lh = measurer.lineHeight(fs);
                canvas.pushTranslate(row.x() + pad, row.y() + Math.max(0.0d, (row.h() - lh) / 2.0d));
                canvas.drawText(layout, ts); canvas.pop();
            }
        }
        canvas.popClip();
    }
}
