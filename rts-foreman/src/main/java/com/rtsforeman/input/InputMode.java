package com.rtsforeman.input;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.ui.host.UiHosts;

import net.minecraft.client.Minecraft;

/**
 * Who owns the mouse right now. Kept deliberately small: the old code decided everything from
 * {@code CameraMode.isActive()} + {@code mc.currentScreen}, which drifted once a real RTS window
 * became possible.
 *
 * <p>Precedence: our own window (RTS_PANEL) &gt; any other open screen (NATIVE_SCREEN) &gt; the cursor
 * camera (CAMERA_CURSOR) &gt; vanilla.</p>
 */
public enum InputMode {
    /** Normal first/third-person gameplay, no cursor camera. */
    VANILLA,
    /** A screen we did not open (inventory, chat, pause, machine GUI, NEI, ...). */
    NATIVE_SCREEN,
    /** Cursor orbit camera in the world: the pointer drives cursor picking / HUD hit tests. */
    CAMERA_CURSOR,
    /** One of our own windows opened through UiHost. */
    RTS_PANEL;

    public static InputMode current(Minecraft mc) {
        if (mc == null) return VANILLA;
        if (UiHosts.get().current() != null) return RTS_PANEL;
        if (mc.currentScreen != null) return NATIVE_SCREEN;
        if (CameraMode.isActive()) return CAMERA_CURSOR;
        return VANILLA;
    }

    public static boolean isCameraCursor(Minecraft mc) {
        return current(mc) == CAMERA_CURSOR;
    }
}
