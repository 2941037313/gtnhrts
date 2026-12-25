package com.gtnhrts.rts.ui.kit.text;

/** Host-owned read-only font metrics; P107 implements this with the real game font. */
public interface TextMeasurer {
    double width(String text, double fontScale);
    double lineHeight(double fontScale);
    double charWidth(int codepoint, double fontScale);
}
