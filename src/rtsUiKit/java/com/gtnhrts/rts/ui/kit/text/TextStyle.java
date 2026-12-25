package com.gtnhrts.rts.ui.kit.text;

/** Values derived read-only from a ThemeStyle; invalid numeric fields normalise safely. */
public record TextStyle(double fontScale, int colorArgb, boolean shadow, TextAlign align) {
    public TextStyle {
        fontScale = Double.isFinite(fontScale) && fontScale > 0.0d ? fontScale : 1.0d;
        if (align == null) align = TextAlign.LEFT;
    }
    public static TextStyle of(double fontScale, int colorArgb, boolean shadow, TextAlign align) {
        return new TextStyle(fontScale, colorArgb, shadow, align);
    }
}
