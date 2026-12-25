package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;

/** Renders the tabs chosen by CommanderLayout/NarrowWindowPager; no page logic or hardcoded colors. */
public final class CommanderTabStrip {
    private CommanderTabStrip() { }
    public static String ellipsize(String label, TextMeasurer measure, double fontScale, double width) {
        if (label == null) return "";
        if (measure.width(label, fontScale) <= width) return label;
        String dots = "...";
        for (int n = label.length() - 1; n > 0; n--) {
            String candidate = label.substring(0, n) + dots;
            if (measure.width(candidate, fontScale) <= width) return candidate;
        }
        return dots;
    }
    public static void render(Canvas2D canvas, CommanderLayout.Layout layout, ThemeStyle theme, TextMeasurer text, PageId current) {
        canvas.fillRect(layout.tabStrip(), theme.argb(ThemeKeys.BG_PANEL));
        boolean narrow = layout.mode() == Breakpoints.Mode.NARROW;
        double buttonW = 22.0d;
        if (narrow) {
            canvas.fillRect(new Rect(layout.tabStrip().x(), layout.tabStrip().y(), buttonW, layout.tabStrip().h()), theme.argb(ThemeKeys.BG_PANEL_ALT));
            canvas.fillRect(new Rect(layout.tabStrip().x() + layout.tabStrip().w() - buttonW, layout.tabStrip().y(), buttonW, layout.tabStrip().h()), theme.argb(ThemeKeys.BG_PANEL_ALT));
            canvas.drawText("<", new Rect(layout.tabStrip().x(), layout.tabStrip().y(), buttonW, layout.tabStrip().h()), TextStyle.of(layout.fontScale(), theme.argb(ThemeKeys.TEXT), false, com.gtnhrts.rts.ui.kit.text.TextAlign.CENTER));
            canvas.drawText(">", new Rect(layout.tabStrip().x() + layout.tabStrip().w() - buttonW, layout.tabStrip().y(), buttonW, layout.tabStrip().h()), TextStyle.of(layout.fontScale(), theme.argb(ThemeKeys.TEXT), false, com.gtnhrts.rts.ui.kit.text.TextAlign.CENTER));
        }
        for (CommanderLayout.Tab tab : layout.tabs()) {
            Rect r = tab.bounds();
            boolean active = tab.page().equals(current);
            canvas.fillRect(r, theme.argb(active ? ThemeKeys.BG_PANEL_ALT : ThemeKeys.BG_PANEL));
            if (active) canvas.strokeRect(r, theme.argb(ThemeKeys.FOCUS), theme.metric(ThemeKeys.BORDER_WIDTH));
            String label = ellipsize(tab.titleKey(), text, layout.fontScale(), Math.max(0, r.w() - 6));
            canvas.drawText(label, new Rect(r.x() + 3, r.y(), Math.max(0, r.w() - 6), r.h()), TextStyle.of(layout.fontScale(), theme.argb(active ? ThemeKeys.TEXT : ThemeKeys.TEXT_MUTED), false, com.gtnhrts.rts.ui.kit.text.TextAlign.CENTER));
        }
    }
}
