package com.gtnhrts.rts.ui.commander;

/** P108-only layout constants. Pages must not hardcode their own breakpoints. */
public final class Breakpoints {
    public enum Mode { FULL, COMPACT, NARROW }
    public static final double FULL_MIN_WIDTH = 1080.0d;
    public static final double COMPACT_MIN_WIDTH = 720.0d;
    public static final double MIN_WIDTH = 480.0d;
    public static final double MIN_HEIGHT = 270.0d;
    public static final int TABS_PER_NARROW_PAGE = 3;
    private Breakpoints() { }
    public static Mode mode(double width) { return width >= FULL_MIN_WIDTH ? Mode.FULL : width >= COMPACT_MIN_WIDTH ? Mode.COMPACT : Mode.NARROW; }
    public static double clampWidth(double width) { return Double.isFinite(width) && width >= MIN_WIDTH ? width : MIN_WIDTH; }
    public static double clampHeight(double height) { return Double.isFinite(height) && height >= MIN_HEIGHT ? height : MIN_HEIGHT; }
}
