package com.rtsforeman.ui.core;

/**
 * Where a widget sits relative to the current screen. No widget may hard-code 1920x1080 pixels;
 * everything resolves through this anchor plus an offset from the chosen edge.
 */
public enum UiAnchor {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    TOP_CENTER,
    CENTER,
    BOTTOM_CENTER;

    /** Resolve a widget size + offset from the chosen edges into a GUI-scaled rectangle. */
    public UiRect resolve(UiMetrics metrics, int width, int height, int offsetX, int offsetY) {
        int x;
        int y;
        switch (this) {
            case TOP_RIGHT:
                x = metrics.width - width - offsetX;
                y = offsetY;
                break;
            case BOTTOM_LEFT:
                x = offsetX;
                y = metrics.height - height - offsetY;
                break;
            case BOTTOM_RIGHT:
                x = metrics.width - width - offsetX;
                y = metrics.height - height - offsetY;
                break;
            case TOP_CENTER:
                x = (metrics.width - width) / 2 + offsetX;
                y = offsetY;
                break;
            case CENTER:
                x = (metrics.width - width) / 2 + offsetX;
                y = (metrics.height - height) / 2 + offsetY;
                break;
            case BOTTOM_CENTER:
                x = (metrics.width - width) / 2 + offsetX;
                y = metrics.height - height - offsetY;
                break;
            case TOP_LEFT:
            default:
                x = offsetX;
                y = offsetY;
                break;
        }
        return new UiRect(x, y, width, height);
    }
}
