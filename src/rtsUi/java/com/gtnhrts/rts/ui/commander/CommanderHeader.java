package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiSnapshot;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;

/** Header draws only state keys/status; no business data or literal colored UI copy. */
public final class CommanderHeader {
    private CommanderHeader() { }
    public static void render(Canvas2D canvas, Rect bounds, ThemeStyle theme, TextMeasurer text, UiSnapshot snapshot, double fontScale) {
        canvas.fillRect(bounds, theme.argb(ThemeKeys.BG_PANEL)); canvas.strokeRect(bounds, theme.argb(ThemeKeys.BORDER), theme.metric(ThemeKeys.BORDER_WIDTH));
        String title = "rts.ui.commander.title";
        canvas.drawText(title, new Rect(bounds.x() + 6, bounds.y(), Math.max(0, bounds.w() * 0.46), bounds.h()), TextStyle.of(fontScale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
        String state = snapshot.session().worldKey() + " " + (snapshot.session().automationActive() ? "automation:on" : "automation:off") + " rev:" + snapshot.revision();
        canvas.drawText(state, new Rect(bounds.x() + bounds.w() * 0.48, bounds.y(), Math.max(0, bounds.w() * 0.52 - 6), bounds.h()), TextStyle.of(fontScale, theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.RIGHT));
    }
}
