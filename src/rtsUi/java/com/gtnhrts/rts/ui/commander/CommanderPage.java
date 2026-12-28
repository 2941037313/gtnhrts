package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;

/** P109–P115 page seam. Pages only draw to P106 Canvas2D and use CommanderPageContext. */
public interface CommanderPage {
    record PageFrame(Rect bounds, ThemeStyle theme, TextMeasurer text, long snapshotRevision) {
        public PageFrame { if (bounds == null || theme == null || text == null) throw new IllegalArgumentException("page frame"); }
    }
    PageId page();
    String titleKey();
    int order();
    void attach(CommanderPageContext context);
    void render(Canvas2D canvas, PageFrame frame);
    default InputConsumer input() { return null; }
    /** Host-driven client tick for the current page; default is a no-op for pages without timers. */
    default boolean tick(long now) { return false; }
    default void dispose() { }
}
