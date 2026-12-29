package com.rtsforeman.camera;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;

import org.lwjgl.input.Mouse;

/**
 * Captures absolute cursor coordinates while Forge is still inside Minecraft's Mouse.next() loop.
 * On lwjgl3ify Mouse.getX()/Y read as zero for an ungrabbed cursor and Mouse.getEventX/Y are only
 * meaningful during the event dispatch, so the value has to be stored here from the input event.
 */
public final class CameraMouseEventCapture {

    private static boolean registered;

    /** Called from the camera client tick until the listener has been put on FML's event bus. */
    static void ensureRegistered() {
        if (registered) return;
        registered = true;
        FMLCommonHandler.instance()
            .bus()
            .register(new CameraMouseEventCapture());
    }

    @SubscribeEvent
    public void onMouseInput(InputEvent.MouseInputEvent event) {
        CameraCursor.recordMouseEvent(Mouse.getEventX(), Mouse.getEventY());
    }
}
