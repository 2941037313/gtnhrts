package com.rtsforeman.ui.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordered list of HUD widgets with anchor layout, point hit testing and pointer dispatch.
 * Later-added widgets sit on top (iterate backwards for hit testing).
 */
public final class UiRoot {

    private final List<UiWidget> widgets = new ArrayList<UiWidget>();
    private UiMetrics metrics = new UiMetrics(0, 0, 1);

    public <T extends UiWidget> T add(T widget) {
        if (widget != null) widgets.add(widget);
        return widget;
    }

    public void clear() {
        widgets.clear();
    }

    public List<UiWidget> widgets() {
        return widgets;
    }

    public UiMetrics metrics() {
        return metrics;
    }

    public void layout(UiMetrics metrics) {
        if (metrics == null) return;
        this.metrics = metrics;
        for (UiWidget widget : widgets) {
            if (widget != null) widget.layout(metrics);
        }
    }

    public void render(UiDraw draw) {
        if (draw == null) return;
        for (UiWidget widget : widgets) {
            if (widget != null && widget.isVisible()) widget.render(draw);
        }
    }

    /** Top-most visible widget containing the point, or null. */
    public UiWidget hitTest(int guiX, int guiY) {
        for (int i = widgets.size() - 1; i >= 0; i--) {
            UiWidget widget = widgets.get(i);
            if (widget != null && widget.isOver(guiX, guiY)) return widget;
        }
        return null;
    }

    public boolean isOverUi(int guiX, int guiY) {
        return hitTest(guiX, guiY) != null;
    }

    /**
     * Dispatch a press to the top-most widget under the pointer. Returns true whenever a widget
     * was hit: the HUD is an opaque layer, so clicks never fall through to the world.
     */
    public boolean dispatchPointerDown(int guiX, int guiY, int button) {
        UiWidget widget = hitTest(guiX, guiY);
        if (widget == null) return false;
        widget.onPointerDown(guiX, guiY, button);
        return true;
    }

    public boolean dispatchPointerUp(int guiX, int guiY, int button) {
        UiWidget widget = hitTest(guiX, guiY);
        if (widget == null) return false;
        widget.onPointerUp(guiX, guiY, button);
        return true;
    }

    public boolean dispatchWheel(int guiX, int guiY, int amount) {
        UiWidget widget = hitTest(guiX, guiY);
        if (widget == null) return false;
        return widget.onWheel(guiX, guiY, amount);
    }
}
