package com.gtnhrts.rts.ui.kit.layout;

/** Non-negative finite padding; invalid values clamp to zero. */
public record Insets(double top, double right, double bottom, double left) {
    private static double n(double v) { return Double.isFinite(v) && v > 0.0d ? v : 0.0d; }
    public Insets { top = n(top); right = n(right); bottom = n(bottom); left = n(left); }
    public static Insets zero() { return new Insets(0, 0, 0, 0); }
    public static Insets all(double v) { return new Insets(v, v, v, v); }
    public static Insets xy(double x, double y) { return new Insets(y, x, y, x); }
    public double horizontal() { return left + right; }
    public double vertical() { return top + bottom; }
}
