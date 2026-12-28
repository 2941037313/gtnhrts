package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** The original eight controls flank a search entry leading to the live registry search. */
final class CommanderHeader {
    private CommanderHeader() { }
    static void render(CommanderWidgets k, Rect r, boolean back, boolean forward, boolean search, boolean settings, boolean nei) {
        double pad = 9, pitch = Math.min((r.w() - 4 * pad - 90) / 8, Math.min(36, r.h() - 6)), y = r.y() + (r.h() - pitch) / 2;
        double left = r.x() + pad, right = r.x() + r.w() - pitch - pad;
        button(k, left, y, pitch, "MENU", "menu", "menu");
        button(k, left + pitch, y, pitch, "CHEVRON_LEFT", "back", back ? "back" : null);
        button(k, left + pitch * 2, y, pitch, "CHEVRON_RIGHT", "forward", forward ? "forward" : null);
        button(k, right, y, pitch, "SETTINGS", "settings", settings ? "tab:settings" : null);
        boolean dark = k.theme.dark();
        button(k, right - pitch, y, pitch, dark ? "SUN" : "MOON", dark ? "light" : "dark", "theme");
        button(k, right - 2 * pitch, y, pitch, "ISLAND_DOT", "island", null);
        k.canvas.fillRect(new Rect(right - 2 * pitch - 5, y + 5, 1, pitch - 10), k.ink(BORDER));
        button(k, right - 3 * pitch - pad, y, pitch, "CUBE_3D", "camera", null);
        button(k, right - 4 * pitch - pad, y, pitch, "DOCK", "nei", nei ? "nei" : null);
        double w = Math.min(r.w() - 4 * pad - 8 * pitch, Math.min(530, r.w() * .47));
        double x = Math.max(left + 3 * pitch + pad, r.x() + (r.w() - w - 2 * pitch) / 2);
        Rect box = new Rect(x, y, w, pitch);
        boolean hover = k.target(search ? "search" : null, box, "rts.ui.commander.hint.search");
        k.canvas.fillRoundRect(box, k.ink(BG_PANEL), 8);
        k.canvas.strokeRoundRect(box, k.ink(hover ? ACCENT : BORDER), 1, 8);
        k.icon("SEARCH_GLOBAL", new Rect(x + 4, y, pitch, pitch), 16, hover ? ACCENT : TEXT_MUTED);
        k.label("rts.ui.commander.search", new Rect(x + pitch + 6, y, w - pitch - 12, pitch), TEXT_MUTED, 1, TextAlign.LEFT);
    }
    private static void button(CommanderWidgets k, double x, double y, double side, String icon, String key, String action) {
        Rect r = new Rect(x, y, side, side);
        boolean over = k.target(action, r, "rts.ui.commander." + key);
        if (over) k.canvas.fillRoundRect(r, k.ink(BG_PANEL_ALT), 5);
        k.icon(icon, r, Math.min(18, side - 6), over ? ACCENT : action == null ? TEXT_MUTED : TEXT);
    }
}
