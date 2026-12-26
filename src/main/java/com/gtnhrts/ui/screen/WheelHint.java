package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;

/** Hint the active scroll target after a short dwell without changing any click or wheel hit boxes. */
final class WheelHint {
    private long entered, previous;
    private boolean hovering;

    boolean visible(boolean over, long now) {
        if (!over || !hovering || now - previous > 300_000_000L) entered = now;
        hovering = over;
        previous = now;
        return over && now - entered >= 300_000_000L;
    }

    void draw(boolean over, int x, int y, int w, int h, RtsTheme.Palette p, String label) {
        if (!visible(over, System.nanoTime()) || w <= 4 || h < 3) return;
        LiquidGlassRenderer.drawRoundedOutline(x, y, w, h, 4, 1, p.accent);
        if (label == null) return;
        var font = RtsTrueTypeFont.regular(11);
        int width = Math.min(w - 4, (int) Math.ceil(font.width(label)) + 12);
        if (width < 30) return;
        LiquidGlassRenderer.drawRoundedRect(x + 2, y + 2, width, 17, 3, p.trmSurface());
        font.draw(font.trim(label,width - 10), x + 7, y + 10 - font.height() / 2, p.accent);
    }
}
