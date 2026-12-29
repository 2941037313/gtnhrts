package com.rtsforeman.ui.core;

/** GUI-scaled rectangle (top-left origin), the unit every widget and hit test works in. */
public final class UiRect {

    public static final UiRect EMPTY = new UiRect(0, 0, 0, 0);

    public final int x;
    public final int y;
    public final int w;
    public final int h;

    public UiRect(int x, int y, int w, int h) {
        this.x = x;
        this.y = y;
        this.w = Math.max(0, w);
        this.h = Math.max(0, h);
    }

    public int right() {
        return x + w;
    }

    public int bottom() {
        return y + h;
    }

    public boolean contains(int px, int py) {
        return w > 0 && h > 0 && px >= x && px < x + w && py >= y && py < y + h;
    }

    public UiRect inset(int dx, int dy) {
        return new UiRect(x + dx, y + dy, Math.max(0, w - dx * 2), Math.max(0, h - dy * 2));
    }

    @Override
    public String toString() {
        return "UiRect[" + x + "," + y + " " + w + "x" + h + "]";
    }
}
