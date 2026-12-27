package com.gtnhrts.ui.kit.theme;

/** 固定 ARGB 或语义色引用。材质切换后，已创建的控件也能使用当前色板。 */
public final class UiColor {
    private final int argb;
    private final UiTone tone;

    public UiColor(int argb) {
        this(argb, null);
    }

    UiColor(UiTone tone) {
        this(0xFF000000, tone);
    }

    private UiColor(int argb, UiTone tone) {
        this.argb = argb;
        this.tone = tone;
    }

    public static UiColor opaque(int red, int green, int blue) {
        return argb(255, red, green, blue);
    }

    public static UiColor argb(int alpha, int red, int green, int blue) {
        requireChannel(alpha, "alpha");
        requireChannel(red, "red");
        requireChannel(green, "green");
        requireChannel(blue, "blue");
        return new UiColor(alpha << 24 | red << 16 | green << 8 | blue);
    }

    public int toArgb() {
        return tone == null ? argb : (argb & 0xFF000000) | (tone.resolve() & 0x00FFFFFF);
    }

    public int alpha() {
        return argb >>> 24 & 0xFF;
    }

    public int red() {
        return toArgb() >>> 16 & 0xFF;
    }

    public int green() {
        return toArgb() >>> 8 & 0xFF;
    }

    public int blue() {
        return toArgb() & 0xFF;
    }

    public UiColor withAlpha(int alpha) {
        requireChannel(alpha, "alpha");
        return new UiColor(alpha << 24 | (argb & 0x00FFFFFF), tone);
    }

    /** 固定输入即可重复的线性通道插值；进度会钳制到 0..1。 */
    public static UiColor interpolate(UiColor from, UiColor to, double progress) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("colors must not be null");
        }
        if (Double.isNaN(progress) || Double.isInfinite(progress)) {
            throw new IllegalArgumentException("progress must be finite");
        }
        double t = Math.max(0.0D, Math.min(1.0D, progress));
        int a = from.toArgb(), b = to.toArgb();
        return argb(
                channel(a >>> 24, b >>> 24, t),
                channel(a >>> 16 & 255, b >>> 16 & 255, t),
                channel(a >>> 8 & 255, b >>> 8 & 255, t),
                channel(a & 255, b & 255, t));
    }

    private static int channel(int from, int to, double progress) {
        return (int) Math.round(from + (to - from) * progress);
    }

    private static void requireChannel(int channel, String name) {
        if (channel < 0 || channel > 255) {
            throw new IllegalArgumentException(name + " must be in 0..255");
        }
    }

    @Override
    public boolean equals(Object other) {
        // Equality must remain stable while a host changes its active palette.
        return this == other || other instanceof UiColor && argb == ((UiColor) other).argb
                && tone == ((UiColor) other).tone;
    }

    @Override
    public int hashCode() {
        return tone == null ? argb : argb ^ tone.hashCode();
    }

    @Override
    public String toString() {
        return String.format("UiColor{%08X}", toArgb());
    }
}
