package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.hit.HitTester;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.function.UnaryOperator;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** A single frame's controls. Disabled destinations have hints, but never enter the hit list. */
final class CommanderWidgets {
    final Canvas2D canvas;
    final ThemeStyle theme;
    final HitTester hits = new HitTester();
    final UnaryOperator<String> labels;
    private final double mx, my;
    private String hint;

    CommanderWidgets(Canvas2D canvas, ThemeStyle theme, UnaryOperator<String> labels, double mx, double my) {
        this.canvas = canvas;
        this.theme = theme;
        this.labels = labels;
        this.mx = mx;
        this.my = my;
    }

    int ink(String key) { return theme.argb(key); }
    void panel(Rect r) {
        canvas.fillRoundRect(r, ink(BG_PANEL), 8);
        canvas.strokeRoundRect(r, ink(BORDER), 1, 8);
    }
    void label(String text, Rect r, String color, double scale, TextAlign align) {
        canvas.drawText(text, r, TextStyle.of(scale, ink(color), false, align));
    }
    void icon(String icon, Rect r, double size, String color) {
        size = Math.min(size, Math.min(r.w(), r.h()));
        canvas.drawIcon(icon, new Rect(r.x() + (r.w() - size) / 2, r.y() + (r.h() - size) / 2, size, size), ink(color));
    }
    boolean target(String id, Rect r, String tooltip) {
        if (id != null) hits.add(new HitRegion(id, r, r, 10, true));
        boolean over = mx >= r.x() && my >= r.y() && mx < r.x() + r.w() && my < r.y() + r.h();
        if (over) hint = tooltip;
        return over && id != null;
    }
    void button(String id, String key, Rect r, boolean selected) {
        boolean hover = target(id, r, key);
        canvas.fillRoundRect(r, ink(hover || selected ? BG_PANEL_ALT : BG_PANEL), 5);
        canvas.strokeRoundRect(r, ink(hover || selected ? ACCENT : BORDER), 1, 5);
        label(key, r, id == null ? TEXT_MUTED : selected || hover ? ACCENT : TEXT, 1, TextAlign.CENTER);
    }
    void tooltip(Rect window, TextMeasurer measure) {
        if (hint == null || hint.isBlank()) return;
        String title = labels.apply(hint);
        double w = Math.min(window.w(), measure.width(title, 1) + 16);
        double x = Math.min(mx + 10, window.x() + window.w() - w);
        double y = my + 36 < window.y() + window.h() ? my + 10 : my - 32;
        Rect box = new Rect(x, y, w, 22);
        panel(box);
        label(title, box, TEXT, 1, TextAlign.CENTER);
    }
}
