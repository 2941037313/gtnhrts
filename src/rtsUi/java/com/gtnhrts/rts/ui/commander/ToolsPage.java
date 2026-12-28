package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import java.util.List;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** Original ToolShelf order. Only the blueprint library is wired in this client. */
public final class ToolsPage extends ShelfPage {
    static final PageId ID = new PageId("rts.ui.tools");
    private record Tool(String icon, String name, String target) { }
    private static final List<Tool> TOOLS = List.of(
            new Tool("WORLD", "world", null), new Tool("BLUEPRINTS", "blueprints", "blueprints"),
            new Tool("ORESIM", "exploration", null), new Tool("SPECIAL_LEAF", "special", null),
            new Tool("TINKERS", "tinkers", null), new Tool("AI_SPARK", "ai", null));

    @Override public PageId page() { return ID; }
    @Override public String titleKey() { return "rts.ui.commander.tools"; }
    @Override public int order() { return 0; }
    @Override void render(CommanderWidgets k, PageFrame frame) {
        var b = frame.bounds();
        k.panel(b);
        k.icon("FOLDER", new Rect(b.x() + 8, b.y(), 24, 32), 17, ACCENT);
        k.label("rts.ui.commander.allTools", new Rect(b.x() + 36, b.y(), b.w() - 42, 32), TEXT, 1.22, TextAlign.LEFT);
        double row = (b.h() - 38) / TOOLS.size();
        for (int i = 0; i < TOOLS.size(); i++) {
            Tool t = TOOLS.get(i);
            String key = "rts.ui.commander." + t.name();
            var r = new Rect(b.x() + 7, b.y() + 32 + row * i, b.w() - 14, row - 2);
            boolean hover = k.target(t.target(), r, key);
            k.canvas.fillRoundRect(r, k.ink(hover ? BG_PANEL_ALT : BG_SCREEN), 5);
            k.icon(t.icon(), new Rect(r.x() + 4, r.y(), 36, r.h()), Math.min(26, row - 8), t.target() == null ? TEXT_MUTED : ACCENT);
            k.label(key, new Rect(r.x() + 46, r.y(), r.w() - 82, r.h()), t.target() == null ? TEXT_MUTED : TEXT, 1.1, TextAlign.LEFT);
            k.icon(t.target() == null ? "LOCK" : "CHEVRON_RIGHT", new Rect(r.x() + r.w() - 32, r.y(), 26, r.h()), 14, TEXT_MUTED);
        }
    }
}
