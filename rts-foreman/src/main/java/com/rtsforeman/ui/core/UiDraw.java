package com.rtsforeman.ui.core;

import com.cleanroommc.modularui.drawable.GuiDraw;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;

/**
 * Thin drawing surface over ModularUI2's {@code GuiDraw} + the vanilla font renderer. All
 * coordinates are GUI-scaled (the same space {@link UiMetrics} reports).
 *
 * <p>Callers own the outer GL state: the HUD entry point wraps the render pass in
 * {@code GL11.glPushAttrib}/{@code glPopAttrib} and restores colour in a finally block, exactly like
 * the old placeholder code did. Nothing in here binds textures or leaves GL state behind, so it is
 * safe to call from the Forge overlay event.</p>
 */
public final class UiDraw {

    public final Minecraft mc;
    public final FontRenderer font;

    public UiDraw(Minecraft mc) {
        this.mc = mc;
        this.font = mc == null ? null : mc.fontRenderer;
    }

    // ---- rectangles / frames -------------------------------------------------------------

    public void rect(int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) return;
        GuiDraw.drawRect(x, y, w, h, color);
    }

    public void outline(int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) return;
        rect(x, y, w, 1, color);
        rect(x, y + h - 1, w, 1, color);
        rect(x, y + 1, 1, Math.max(0, h - 2), color);
        rect(x + w - 1, y + 1, 1, Math.max(0, h - 2), color);
    }

    public void circle(int x, int y, int size, int color, int segments) {
        if (size <= 0) return;
        GuiDraw.drawCircle(x, y, size, color, segments);
    }

    /**
     * Nine-slice frame. Stage B has no production art yet, so the placeholder implementation paints
     * a solid fill plus a thin border (same shape a 9-slice texture would produce). When real
     * textures arrive this is the single method to switch over.
     */
    public void nineSlice(int x, int y, int w, int h, int fill, int border) {
        if (w <= 0 || h <= 0) return;
        rect(x, y, w, h, fill);
        outline(x, y, w, h, border);
    }

    /** Placeholder icon: accent-framed square. Real item/machine icons can replace this later. */
    public void icon(int x, int y, int size, int accent) {
        if (size <= 0) return;
        rect(x, y, size, size, 0x5520A7B5);
        outline(x, y, size, size, accent);
        rect(x + size / 2 - 1, y + 3, 2, Math.max(0, size - 6), accent);
        rect(x + 3, y + size / 2 - 1, Math.max(0, size - 6), 2, accent);
    }

    // ---- text ----------------------------------------------------------------------------

    public int textWidth(String text) {
        return text == null || font == null ? 0 : font.getStringWidth(text);
    }

    public void text(String text, int x, int y, int color) {
        if (text == null || font == null) return;
        font.drawStringWithShadow(text, x, y, color);
    }

    public void textCentered(String text, int centerX, int y, int color) {
        if (text == null || font == null) return;
        font.drawStringWithShadow(text, centerX - font.getStringWidth(text) / 2, y, color);
    }

    public void textRight(String text, int rightX, int y, int color) {
        if (text == null || font == null) return;
        font.drawStringWithShadow(text, rightX - font.getStringWidth(text), y, color);
    }
}
