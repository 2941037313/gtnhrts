package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.lwjgl.opengl.GL11;

/** One padded, high-contrast count over the bottom right of an item or fluid sprite. */
final class SlotBadge {
    private static final int FILL = 0xDA101720, SHADOW = 0xFF10151E;

    private SlotBadge() {}

    static int padding(int size) { return size < 28 ? 1 : 2; }
    static int fontSize(int size) { return size < 22 ? 9 : Math.max(10, Math.min(18, Math.round(size * .36f))); }

    static float scale(int size, float width, float height) {
        int space = Math.max(1, size - 2 * padding(size) - 2);
        // Leave more than half of a standard item visible, even for a three-digit count.
        float line = Math.max(1f, Math.min(size * .5f - 2, Math.max(9f, size * .375f)));
        return Math.min(1f, Math.min(space / (width + 1), line / (height + 1)));
    }

    private static UiRect plate(RtsTrueTypeFont font, String text, int x, int y, int size, float scale) {
        float height = Math.min(font.height(), fontSize(size));
        int w = (int) Math.ceil((font.width(text) + 1) * scale) + 2 * padding(size);
        int h = (int) Math.ceil((height + 1) * scale) + 2;
        return new UiRect(x + size - 1 - w, y + size - 1 - h, w, h);
    }

    private static float lineOffset(RtsTrueTypeFont font, int size, float scale) {
        return Math.max(0, font.height() - fontSize(size)) * scale / 2;
    }

    /** Keep measured geometry for each cell in the visible pool, including the partially scrolled row. */
    static final class Batch {
        private final UiRect[] plates;
        private final RtsTrueTypeFont.Label[] labels;
        private final int size, columns;
        private final RtsTrueTypeFont font;

        Batch(int columns, int rows, int size) {
            this.columns = columns;
            this.size = size;
            font = RtsTrueTypeFont.bold(fontSize(size));
            plates = new UiRect[columns * rows];
            labels = new RtsTrueTypeFont.Label[plates.length];
        }

        void update(int cell, String text, int color) {
            if (text == null || text.isEmpty()) {
                plates[cell] = null;
                labels[cell] = null;
                return;
            }
            var old = labels[cell];
            if (old != null && text.equals(old.text()) && color == old.color()) return;
            float scale = scale(size, font.width(text), Math.min(font.height(), fontSize(size)));
            var box = plate(font, text, cell % columns * size, cell / columns * size, size, scale);
            plates[cell] = box;
            labels[cell] = new RtsTrueTypeFont.Label(text, box.getX() + padding(size),
                    box.getY() + 1 - lineOffset(font, size, scale), scale, color);
        }

        void draw() {
            var palette = CommanderSkin.palette();
            if (palette.isChamfer()) {
                LiquidGlassRenderer.chamferBatch(plates, CommanderSkin.MARK_CUT, LiquidGlassRenderer.CORNERS_DIAG, FILL);
            } else {
                for (var box : plates) {
                    if (box != null) CommanderSkin.badge(palette, box.getX(), box.getY(), box.getWidth(), box.getHeight(), FILL);
                }
            }
            font.drawLabels(labels, SHADOW);
        }
    }

    static void draw(String text, int x, int y, int size, int color) {
        if (size < 6 || text.isEmpty()) return;
        var font = RtsTrueTypeFont.bold(fontSize(size));
        float scale = scale(size, font.width(text), Math.min(font.height(), fontSize(size)));
        var box = plate(font, text, x, y, size, scale);
        CommanderSkin.badge(CommanderSkin.palette(), box.getX(), box.getY(), box.getWidth(), box.getHeight(), FILL);
        GL11.glPushMatrix();
        try {
            GL11.glTranslated(box.getX() + padding(size), box.getY() + 1 - lineOffset(font, size, scale), 0);
            GL11.glScalef(scale, scale, 1);
            font.draw(text, 1, 1, SHADOW);
            font.draw(text, 0, 0, color);
        } finally {
            GL11.glPopMatrix();
        }
    }
}
