package com.rtsforeman.ui.core;

/**
 * Base class for every HUD element. A widget is anchored to the screen edge it lives on, gets
 * {@link #layout(UiMetrics)} called before rendering/hit testing, and receives pointer events in
 * GUI-scaled coordinates. Widgets never cache the screen size across frames.
 */
public abstract class UiWidget {

    public UiAnchor anchor;
    public int offsetX;
    public int offsetY;
    public int width;
    public int height;
    public boolean visible = true;

    /** Last rectangle resolved by {@link #layout(UiMetrics)}. */
    protected UiRect bounds = UiRect.EMPTY;

    protected UiWidget(UiAnchor anchor, int offsetX, int offsetY, int width, int height) {
        this.anchor = anchor == null ? UiAnchor.TOP_LEFT : anchor;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.width = width;
        this.height = height;
    }

    public UiWidget visible(boolean value) {
        this.visible = value;
        return this;
    }

    public boolean isVisible() {
        return visible;
    }

    public UiRect bounds() {
        return bounds;
    }

    protected void setBounds(UiRect rect) {
        this.bounds = rect == null ? UiRect.EMPTY : rect;
    }

    /** Resolve the anchored rectangle. Subclasses may override to compute a dynamic position. */
    public void layout(UiMetrics metrics) {
        setBounds(anchor.resolve(metrics, width, height, offsetX, offsetY));
    }

    /** Draw using the supplied surface. Only called when {@link #isVisible()} is true. */
    public abstract void render(UiDraw draw);

    /**
     * Pointer pressed over this widget.
     *
     * @return true when the widget handled the press (a hit is still consumed by {@link UiRoot}
     *         either way, so a press on a HUD panel never leaks through to the world)
     */
    public boolean onPointerDown(int guiX, int guiY, int button) {
        return false;
    }

    public boolean onPointerUp(int guiX, int guiY, int button) {
        return false;
    }

    public boolean onWheel(int guiX, int guiY, int amount) {
        return false;
    }

    public boolean isOver(int guiX, int guiY) {
        return visible && bounds.contains(guiX, guiY);
    }
}
