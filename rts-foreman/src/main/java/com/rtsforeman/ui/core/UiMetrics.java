package com.rtsforeman.ui.core;

import net.minecraft.client.gui.ScaledResolution;

/**
 * Screen geometry a layout pass works against. Rebuilt from {@link ScaledResolution} every frame so
 * a GUI-scale change needs no cached size.
 */
public final class UiMetrics {

    public final int width;
    public final int height;
    public final int scaleFactor;

    public UiMetrics(int width, int height, int scaleFactor) {
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        this.scaleFactor = Math.max(1, scaleFactor);
    }

    public static UiMetrics of(ScaledResolution resolution) {
        if (resolution == null) return new UiMetrics(0, 0, 1);
        return new UiMetrics(resolution.getScaledWidth(), resolution.getScaledHeight(), resolution.getScaleFactor());
    }

    @Override
    public String toString() {
        return "UiMetrics[" + width + "x" + height + " scale=" + scaleFactor + "]";
    }
}
