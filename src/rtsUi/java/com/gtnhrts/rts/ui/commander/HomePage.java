package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;

/** Built-in read-only landing page; no task/world/storage access. */
public final class HomePage implements CommanderPage {
    private CommanderPageContext context;
    @Override public PageId page() { return CommanderNavigation.HOME; }
    @Override public String titleKey() { return "rts.ui.commander.home"; }
    @Override public int order() { return 0; }
    @Override public void attach(CommanderPageContext context) { this.context = context; }
    @Override public void render(Canvas2D canvas, PageFrame frame) {
        Rect b = frame.bounds();
        canvas.drawText("rts.ui.commander.home", new Rect(b.x() + 8, b.y() + 8, Math.max(0, b.w() - 16), 24), TextStyle.of(1.0d, frame.theme().argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
        canvas.drawText("rts.ui.commander.title", new Rect(b.x() + 8, b.y() + 36, Math.max(0, b.w() - 16), 24), TextStyle.of(1.0d, frame.theme().argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
    }
    CommanderPageContext context() { return context; }
}
