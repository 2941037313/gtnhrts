package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import java.util.Objects;
import net.minecraft.client.gui.FontRenderer;

/** Read-only metrics from the live Minecraft font; no text is rendered or logged here. */
public final class McTextMeasurer implements TextMeasurer {
    private final FontRenderer font;
    public McTextMeasurer(FontRenderer font) { this.font = Objects.requireNonNull(font, "font"); }
    @Override public double width(String text, double fontScale) {
        if (text == null || text.isEmpty()) return 0.0d;
        double scale = Double.isFinite(fontScale) && fontScale > 0.0d ? fontScale : 1.0d;
        return font.getStringWidth(text) * scale;
    }
    @Override public double lineHeight(double fontScale) { return font.FONT_HEIGHT * (Double.isFinite(fontScale) && fontScale > 0.0d ? fontScale : 1.0d); }
    @Override public double charWidth(int codepoint, double fontScale) {
        if (!Character.isValidCodePoint(codepoint)) return 0.0d;
        return width(new String(Character.toChars(codepoint)), fontScale);
    }
}
