package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.kit.layout.Viewport;

/** Primitive key/mouse/wheel-to-UiInputEvent conversion; exactly one event per physical call. */
public final class HostInputBridge {
    private final HostViewport viewport;

    public HostInputBridge(HostViewport viewport) {
        if (viewport == null) throw new IllegalArgumentException("viewport");
        this.viewport = viewport;
    }

    public UiInputEvent keyDown(int keyCode, char ch, boolean composing, String text, int modifiers) {
        String safe = text == null ? "" : text;
        if (keyCode == 0) return new UiInputEvent(UiInputKind.CHAR, 0, ch, 0, 0, -1, 0, modifiers,
                composing, safe);
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, -1, 0, modifiers,
                composing, safe);
    }

    public UiInputEvent keyUp(int keyCode, char ch, boolean composing, String text, int modifiers) {
        if (keyCode == 0) return null;
        return new UiInputEvent(UiInputKind.KEY_UP, keyCode, ch, 0, 0, -1, 0, modifiers,
                composing, text == null ? "" : text);
    }

    /** Character channel only; keyCode is always zero and this is the only emitted event. */
    public UiInputEvent charTyped(char ch, boolean composing, String text, int modifiers) {
        return new UiInputEvent(UiInputKind.CHAR, 0, ch, 0, 0, -1, 0, modifiers, composing,
                text == null ? "" : text);
    }

    public UiInputEvent textInput(String text, boolean composing, int modifiers) {
        if (text == null) throw new IllegalArgumentException("text");
        return new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, -1, 0, modifiers, composing, text);
    }

    public UiInputEvent mouseDown(double screenX, double screenY, int button, int modifiers) {
        return mouse(UiInputKind.MOUSE_DOWN, screenX, screenY, button, 0, modifiers);
    }

    public UiInputEvent mouseUp(double screenX, double screenY, int button, int modifiers) {
        return mouse(UiInputKind.MOUSE_UP, screenX, screenY, button, 0, modifiers);
    }

    public UiInputEvent mouseMove(double screenX, double screenY, int modifiers) {
        return mouse(UiInputKind.MOUSE_MOVE, screenX, screenY, -1, 0, modifiers);
    }

    public UiInputEvent wheel(double screenX, double screenY, int wheel, int modifiers) {
        return mouse(UiInputKind.WHEEL, screenX, screenY, -1, wheel, modifiers);
    }

    public UiInputEvent focusLost() {
        return new UiInputEvent(UiInputKind.FOCUS_LOST, 0, '\0', 0, 0, -1, 0, 0, false, "");
    }

    private UiInputEvent mouse(UiInputKind kind, double screenX, double screenY, int button, int wheel,
            int modifiers) {
        Viewport.Point point = viewport.screenToUi(screenX, screenY);
        return new UiInputEvent(kind, 0, '\0', (int) Math.round(point.x()), (int) Math.round(point.y()),
                button, wheel, modifiers, false, "");
    }
}
