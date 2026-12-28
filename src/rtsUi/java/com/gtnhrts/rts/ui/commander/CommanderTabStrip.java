package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** ToolShelf navigation. Unavailable routes keep their artwork and translated hover text. */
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
    static void render(CommanderWidgets k, CommanderLayout.Layout layout, PageId current) {
        if (layout.pagerIndex() > 0) arrow(k, layout.arrow(false), false);
        if (layout.pagerIndex() + 1 < layout.pagerCount()) arrow(k, layout.arrow(true), true);
        for (var tab : layout.tabs()) {
            Rect r = tab.bounds();
            boolean selected = tab.page().equals(current), named = r.w() > 64;
            String key = tab.page().value();
            boolean over = k.target(tab.pageIndex() < 0 ? null : "tab:" + key, r, tab.titleKey());
            String icon = switch (key) {
                case "home" -> "HOME";
                case "rts.ui.inventory" -> "STORAGE";
                case "rts.recipe.patterns" -> "PATTERN";
                case "rts.recipe.tree" -> "TREE";
                case "storage" -> "WORKAREA";
                case "rts.ui.tools" -> "TOOLBOX";
                case "tasks" -> "TASK";
                case "build" -> "BLUEPRINTS";
                case "recipe" -> "SEARCH";
                case "settings" -> "SETTINGS";
                default -> "FOLDER";
            };
            if (selected || over) k.canvas.fillRoundRect(new Rect(r.x() + 1, r.y() + 2, r.w() - 2, r.h() - 4),
                    selected ? k.ink(ACCENT) & 0x00ffffff | 0x30000000 : k.ink(BG_PANEL_ALT), 9);
            if (selected) k.canvas.fillRoundRect(new Rect(r.x(), r.y() + r.h() * .3, 3, r.h() * .4), k.ink(ACCENT), 1);
            String ink = selected ? ACCENT : over ? TEXT : TEXT_MUTED;
            k.icon(icon, named ? new Rect(r.x(), r.y(), 30, r.h()) : r, Math.min(21, r.h() - 6), ink);
            if (named) k.label(tab.titleKey(), new Rect(r.x() + 31, r.y(), r.w() - 33, r.h()), ink, 1, TextAlign.LEFT);
            else if (tab.pageIndex() < 0) k.icon("LOCK", new Rect(r.x() + r.w() - 10, r.y() + r.h() - 12, 10, 10), 9, TEXT_MUTED);
        }
    }
    private static void arrow(CommanderWidgets k, Rect r, boolean down) {
        String action = down ? "next" : "prev";
        boolean over = k.target("pager:" + action, r, "rts.ui.commander.nav." + action);
        k.icon(down ? "CHEVRON_DOWN" : "CHEVRON_UP", r, 16, over ? ACCENT : TEXT_MUTED);
    }
}
