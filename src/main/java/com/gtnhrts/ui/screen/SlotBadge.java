package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;

/** Lower-right counts stay legible over both item sprites and full-bleed fluid swatches. */
public final class SlotBadge {
    static final int INK = 0xFFFFFFFF, SHADOW = 0xFF242424;
    static final int LIGHT_INK = 0xFF182D43, LIGHT_PLATE = 0xEBDAE5EF;
    private static final RtsTrueTypeFont.Label[] SINGLE = new RtsTrueTypeFont.Label[1];

    private SlotBadge() {}

    static int fontSize(int size) { return Math.max(9, Math.min(18, Math.round(size * .42f))); }

    /** Reserve one pixel each for the shadow and the outside rim, independent of glyph scale. */
    static RtsTrueTypeFont.Label measure(RtsTrueTypeFont font, String text, int x, int y, int size, int color) {
        float width = font.width(text);
        float height = Math.min(font.height(), fontSize(size));
        float maxWidth = Math.max(1, size - 3);
        float maxHeight = Math.max(1, (size + 1) / 2 - 2);
        float scale = Math.min(1f, Math.min(maxWidth / Math.max(1, width), maxHeight / Math.max(1, height)));
        if (width * scale > maxWidth || height * scale > maxHeight) scale = Math.nextDown(scale);

        double left = x + size - 2 - Math.ceil(width * scale);
        double top = y + size - 2 - Math.ceil(height * scale) - (font.height() - height) * scale / 2;
        return new RtsTrueTypeFont.Label(text, left, top, scale, color);
    }

    /** Retain measured labels for the whole visible pool, including partially clipped rows. */
    static final class Batch {
        private final RtsTrueTypeFont.Label[] labels;
        private final int size, columns;
        private final RtsTrueTypeFont font;
        private final boolean dark;

        Batch(int columns, int rows, int size) {
            this.columns = columns;
            dark = CommanderSkin.palette().dark;
            this.size = size;
            font = RtsTrueTypeFont.quantity(fontSize(size));
            labels = new RtsTrueTypeFont.Label[columns * rows];
        }

        void update(int cell, String text) {
            if (text == null || text.isEmpty()) {
                labels[cell] = null;
                return;
            }
            var old = labels[cell];
            if (old != null && text.equals(old.text())) return;
            labels[cell] = measure(font, text, cell % columns * size, cell / columns * size, size, dark ? INK : LIGHT_INK);
        }

        void draw() {
            paint(font, labels, size, dark);
        }
    }

    private static void paint(RtsTrueTypeFont font, RtsTrueTypeFont.Label[] labels, int size, boolean dark) {
        if (!dark) LiquidGlassRenderer.drawLabelBackplates(font, labels, fontSize(size), LIGHT_PLATE);
        font.drawLabels(labels, dark ? SHADOW : 0);
    }

    /** The render thread uses the same one-pass batch path for backpack, machine and pattern slots. */
    public static void draw(String text, int x, int y, int size, int color) {
        if (size < 6 || text == null || text.isEmpty()) return;
        var font = RtsTrueTypeFont.quantity(fontSize(size));
        boolean dark = CommanderSkin.palette().dark;
        SINGLE[0] = measure(font, text, x, y, size, dark ? color : LIGHT_INK);
        try {
            paint(font, SINGLE, size, dark);
        } finally {
            SINGLE[0] = null;
        }
    }
}
