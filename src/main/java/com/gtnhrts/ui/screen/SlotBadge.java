package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.lwjgl.opengl.GL11;

/** Bottom-right count, including its shadow. Keep the middle of even an 18px slot clear. */
final class SlotBadge {
    private SlotBadge() {}

    static float scale(int size, float width, float height) {
        return Math.min(1f, Math.min((size - 1) / (width + 1), size * .46f / (height + 1)));
    }

    static void draw(String text, int x, int y, int size, int color) {
        if (size < 2 || text.isEmpty()) return;
        var font = RtsTrueTypeFont.bold(10);
        float width = font.width(text), height = font.height();
        float scale = scale(size, width, height);
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(x + size - (width + 1) * scale, y + size - (height + 1) * scale, 0);
            GL11.glScalef(scale, scale, 1);
            font.draw(text, 1, 1, 0xF0000000);
            font.draw(text, 0, 0, color);
        } finally {
            GL11.glPopMatrix();
        }
    }
}
