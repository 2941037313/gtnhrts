package com.gtnhrts.rts.ui.host;

/** Headless pointer state. Reset/focus loss can never resume an old drag or leave a held button. */
public final class PointerCapture {
    private boolean captured;
    private int pressedMask;
    private int hoverId = -1;
    private int dragId = -1;

    public boolean captured() {
        return captured;
    }

    public void capture(boolean on) {
        captured = on;
        if (!on) {
            pressedMask = 0;
            dragId = -1;
        }
    }

    public void mouseDown(int button) {
        if (button < 0 || button > 2) throw new IllegalArgumentException("button");
        pressedMask |= 1 << button;
    }

    public void mouseUp(int button) {
        if (button < 0 || button > 2) throw new IllegalArgumentException("button");
        pressedMask &= ~(1 << button);
        if (pressedMask == 0) dragId = -1;
    }

    public boolean pressed(int button) {
        return button >= 0 && button <= 2 && (pressedMask & (1 << button)) != 0;
    }

    public void hover(int hitId) {
        hoverId = hitId;
    }

    public void beginDrag(int hitId) {
        if (hitId < 0 || pressedMask == 0) throw new IllegalArgumentException("drag");
        dragId = hitId;
    }

    public int hoverId() {
        return hoverId;
    }

    public int dragId() {
        return dragId;
    }

    public int pressedMask() {
        return pressedMask;
    }

    public void resetTransient() {
        captured = false;
        pressedMask = 0;
        hoverId = -1;
        dragId = -1;
    }
}
