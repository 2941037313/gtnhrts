package com.gtnhrts.rts.ui.kit.canvas;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.Objects;

/** One flattened virtual-pixel drawing command. secondary stores the translated LINE end point. */
public record DrawOp(DrawOpKind kind, Rect rect, int color, double strokeWidth, double radius,
        String text, TextStyle style, String iconKey, Rect secondary) {
    public enum DrawOpKind { FILL_RECT, STROKE_RECT, FILL_ROUND_RECT, STROKE_ROUND_RECT, LINE, TEXT, ICON, PUSH_CLIP, POP_CLIP }
    public DrawOp {
        Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(rect, "rect");
        strokeWidth = Double.isFinite(strokeWidth) && strokeWidth > 0.0d ? strokeWidth : 0.0d;
        radius = Double.isFinite(radius) && radius > 0.0d ? radius : 0.0d;
        text = text == null ? "" : text; iconKey = iconKey == null ? "" : iconKey;
    }
}
