package com.gtnhrts.rts.ui.kit.layout;

import com.gtnhrts.rts.api.ui.Rect;

/**
 * Virtual UI units and framebuffer screen units under one guiScale*dpr transform.
 * A too-small or invalid view falls back to a centered at-least-480x270 logical area and
 * reports RTS-UI-007 via code(); no exception is thrown for bad frame dimensions.
 */
public record Viewport(double uiWidth, double uiHeight, double pixelsPerUiUnit,
        double offsetX, double offsetY, boolean fallback) {
    public record Point(double x, double y) { }
    public static final double MIN_UI_WIDTH = 480.0d;
    public static final double MIN_UI_HEIGHT = 270.0d;
    public static final String FALLBACK_CODE = "RTS-UI-007";
    public static Viewport of(double framebufferW, double framebufferH, double guiScale, double dpr) {
        boolean dimsValid = finitePositive(framebufferW) && finitePositive(framebufferH);
        boolean scaleValid = finitePositive(guiScale) && finitePositive(dpr);
        double ppu = scaleValid ? guiScale * dpr : 1.0d;
        if (!finitePositive(ppu)) { ppu = 1.0d; scaleValid = false; }
        double w = dimsValid ? framebufferW / ppu : MIN_UI_WIDTH;
        double h = dimsValid ? framebufferH / ppu : MIN_UI_HEIGHT;
        if (dimsValid && scaleValid && w >= MIN_UI_WIDTH && h >= MIN_UI_HEIGHT) {
            return new Viewport(w, h, ppu, 0.0d, 0.0d, false);
        }
        double fw = dimsValid ? framebufferW : MIN_UI_WIDTH;
        double fh = dimsValid ? framebufferH : MIN_UI_HEIGHT;
        double fallbackPpu = dimsValid ? Math.min(fw / MIN_UI_WIDTH, fh / MIN_UI_HEIGHT) : 1.0d;
        if (!finitePositive(fallbackPpu)) fallbackPpu = 1.0d;
        double offX = (fw - MIN_UI_WIDTH * fallbackPpu) / 2.0d;
        double offY = (fh - MIN_UI_HEIGHT * fallbackPpu) / 2.0d;
        return new Viewport(fw / fallbackPpu, fh / fallbackPpu, fallbackPpu, offX, offY, true);
    }
    private static boolean finitePositive(double v) { return Double.isFinite(v) && v > 0.0d; }
    public String code() { return fallback ? FALLBACK_CODE : null; }
    public Point screenToUi(double screenX, double screenY) {
        return new Point((screenX - offsetX) / pixelsPerUiUnit, (screenY - offsetY) / pixelsPerUiUnit);
    }
    public Point uiToScreen(double uiX, double uiY) {
        return new Point(uiX * pixelsPerUiUnit + offsetX, uiY * pixelsPerUiUnit + offsetY);
    }
    public Rect uiRectToScreen(Rect rect) {
        if (rect == null) return new Rect(0, 0, 0, 0);
        Point p = uiToScreen(rect.x(), rect.y());
        return new Rect(p.x(), p.y(), rect.w() * pixelsPerUiUnit, rect.h() * pixelsPerUiUnit);
    }
}
