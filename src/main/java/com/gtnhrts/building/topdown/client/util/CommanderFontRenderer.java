package com.gtnhrts.building.topdown.client.util;

import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.util.List;

/** Keeps legacy controls and GuiTextField on the commander's atlas without replacing Minecraft.fontRenderer. */
public final class CommanderFontRenderer extends FontRenderer {
    private static final int SIZE = 9;
    private static final char FORMAT = '\u00a7';

    private static final class Holder {
        static final CommanderFontRenderer FONT = new CommanderFontRenderer(Minecraft.getMinecraft());
    }

    private CommanderFontRenderer(Minecraft mc) {
        super(mc.gameSettings, new ResourceLocation("textures/font/ascii.png"), mc.getTextureManager(), false);
    }

    public static CommanderFontRenderer get() {
        return Holder.FONT;
    }

    // A first measurement (including a mouse hit test) must not bind a vanilla texture.
    @Override protected void bindTexture(ResourceLocation ignored) {}

    @Override public int getCharWidth(char ch) {
        return ch == FORMAT ? -1 : getStringWidth(String.valueOf(ch));
    }

    @Override public int getStringWidth(String text) {
        return measure(text);
    }

    static int measure(String text) {
        if (text == null || text.isEmpty()) return 0;
        var font = RtsTrueTypeFont.regular(SIZE);
        if (text.indexOf(FORMAT) < 0) return (int) Math.ceil(font.width(text));
        return (int) Math.ceil(formatted(text, 0, 0, 0, false, false));
    }

    @Override public String trimStringToWidth(String text, int limit, boolean reverse) {
        return clip(text, limit, reverse);
    }

    // GuiTextField uses the length of this exact substring to find the caret and scroll offset.
    static String clip(String text, int limit, boolean reverse) {
        if (text == null || text.isEmpty() || limit <= 0) return "";
        var font = RtsTrueTypeFont.regular(SIZE);
        int edge = reverse ? text.length() : 0;
        float width = 0;
        while (reverse ? edge > 0 : edge < text.length()) {
            int i = reverse ? edge - 1 : edge;
            int marker = reverse ? i - 1 : i;
            if (marker >= 0 && marker + 1 < text.length() && text.charAt(marker) == FORMAT) {
                edge += reverse ? -2 : 2;
                continue;
            }
            width += font.widthRange(text, i, i + 1);
            if (width > limit) break;
            edge += reverse ? -1 : 1;
        }
        return reverse ? text.substring(edge) : text.substring(0, edge);
    }

    @Override public List<String> listFormattedStringToWidth(String text, int width) {
        if (text == null || text.isEmpty()) return List.of("");
        if (text.indexOf(FORMAT) < 0)
            return RtsTrueTypeFont.regular(SIZE).wrap(text, Math.max(SIZE, width), Integer.MAX_VALUE);
        // Vanilla carries active color and style codes to the next line using our getCharWidth.
        return super.listFormattedStringToWidth(text, Math.max(SIZE + 2, width));
    }

    @Override public int drawString(String text, int x, int y, int color, boolean shadow) {
        if (text == null || text.isEmpty()) return x;
        if ((color & 0xFC000000) == 0) color |= 0xFF000000;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_CURRENT_BIT);
        try {
            float width = formatted(text, x, y, color, shadow, true);
            return x + (int) Math.ceil(width) + (shadow ? 1 : 0);
        } finally {
            GL11.glPopAttrib();
        }
    }

    /** Parse display names and tooltips in runs. Formatting bytes never take up horizontal space. */
    private static float formatted(String text, int x, int y, int base, boolean shadow, boolean draw) {
        int color = base;
        boolean bold = false, underline = false, strike = false;
        float offset = 0;
        for (int start = 0; start < text.length();) {
            int end = text.indexOf(FORMAT, start);
            if (end < 0 || end + 1 == text.length()) end = text.length();
            if (end > start) {
                var font = bold ? RtsTrueTypeFont.bold(SIZE) : RtsTrueTypeFont.regular(SIZE);
                String run = text.substring(start, end);
                float advance = font.width(run);
                if (draw) {
                    double top = y + (SIZE - font.height()) * .5;
                    if (shadow) font.drawShadow(run, x + offset, top, color);
                    else font.draw(run, x + offset, top, color);
                    if (underline || strike) {
                        int left = Math.round(x + offset), right = Math.round(x + offset + advance);
                        if (underline) Gui.drawRect(left, y + 8, right, y + 9, color);
                        if (strike) Gui.drawRect(left, y + 4, right, y + 5, color);
                    }
                }
                offset += advance;
            }
            if (end == text.length()) break;
            char code = Character.toLowerCase(text.charAt(end + 1));
            int ink = RtsTheme.chatFormatCharToArgb(code);
            if (ink != 0 || code == 'r') {
                color = ink == 0 ? base : (ink & 0xFFFFFF) | (base & 0xFF000000);
                bold = underline = strike = false;
            } else if (code == 'l') bold = true;
            else if (code == 'n') underline = true;
            else if (code == 'm') strike = true;
            start = end + 2;
        }
        return offset;
    }
}
