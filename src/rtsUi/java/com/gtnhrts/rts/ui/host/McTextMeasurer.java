package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import java.util.Objects;
import net.minecraft.client.gui.FontRenderer;

/** Read-only metrics from the live Minecraft font; no text is rendered or logged here. */
public final class McTextMeasurer implements TextMeasurer {
    private final FontRenderer font;
    public McTextMeasurer(FontRenderer font) { this.font = Objects.requireNonNull(font, "font"); }
    /** Match the original 13-unit body text on the 720p design grid. */
    static double scale(FontRenderer font, double fontScale) {
        return (Double.isFinite(fontScale) && fontScale > 0 ? fontScale : 1) * 13 / Math.max(1, font.FONT_HEIGHT);
    }
    @Override public double width(String text, double fontScale) {
        if (text == null || text.isEmpty()) return 0.0d;
        return font.getStringWidth(text) * scale(font, fontScale);
    }
    @Override public double lineHeight(double fontScale) { return font.FONT_HEIGHT * scale(font, fontScale); }
    @Override public double charWidth(int codepoint, double fontScale) {
        if (!Character.isValidCodePoint(codepoint)) return 0.0d;
        return width(new String(Character.toChars(codepoint)), fontScale);
    }
}
