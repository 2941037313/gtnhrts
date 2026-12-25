package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.lwjgl.opengl.GL11;

/** One padded, high-contrast count over the bottom right of an item or fluid sprite. */
final class SlotBadge {
    private SlotBadge() {}

    static int padding(int size) { return size < 28 ? 1 : 2; }
    static int fontSize(int size) { return Math.max(10, Math.min(18, Math.round(size * .36f))); }

    static float scale(int size, float width, float height) {
        int space = Math.max(1, size - 2 * padding(size) - 2);
        float line = Math.max(1f, size * .43f - 2);
        return Math.min(1f, Math.min(space / (width + 1), line / (height + 1)));
    }

    static void draw(String text, int x, int y, int size, int color) {
        if (size < 6 || text.isEmpty()) return;
        var font = RtsTrueTypeFont.bold(fontSize(size));
        // The atlas reserves extra line spacing. Center its glyphs without counting that as badge padding.
        float width = font.width(text), height = Math.min(font.height(), fontSize(size));
        float scale = scale(size, width, height);
        int pad = padding(size);
        int right = x + size - 1, bottom = y + size - 1;
        int w = (int) Math.ceil((width + 1) * scale) + 2 * pad;
        int h = (int) Math.ceil((height + 1) * scale) + 2;
        CommanderWidgets.rect(right - w, bottom - h, w, h, 2, 0xDA101720);
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(right - w + pad, bottom - h + 1 - (font.height() - height) * scale / 2, 0);
            GL11.glScalef(scale, scale, 1);
            font.draw(text, 1, 1, 0xFF10151E);
            font.draw(text, 0, 0, color);
        } finally {
            GL11.glPopMatrix();
        }
    }
}
