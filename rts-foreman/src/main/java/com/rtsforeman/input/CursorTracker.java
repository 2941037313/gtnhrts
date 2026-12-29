package com.rtsforeman.input;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;

import org.lwjgl.input.Mouse;

/**
 * Remembers the absolute pointer position from LWJGL mouse events.
 *
 * <p>Under lwjgl3ify {@code Mouse.getX()/getY()} read 0 while the cursor is ungrabbed, and
 * {@code Mouse.getEventX/Y()} are only valid inside {@code Minecraft}'s {@code Mouse.next()} loop.
 * FML fires {@code InputEvent.MouseInputEvent} during that loop, so we sample the event
 * coordinates here and convert them to GUI-scaled pixels on demand. The conversion mirrors
 * {@code camera/CameraCursor} (raw event space is bottom-left, GUI space is top-left).</p>
 */
public final class CursorTracker {

    private static final int UNKNOWN = Integer.MIN_VALUE;
    private static int rawX = UNKNOWN;
    private static int rawY = UNKNOWN;

    /** Registered on FML's event bus from ClientProxy#preInit. */
    @SubscribeEvent
    public void onMouseInput(InputEvent.MouseInputEvent event) {
        record(Mouse.getEventX(), Mouse.getEventY());
    }

    public static void record(int x, int y) {
        rawX = x;
        rawY = y;
    }

    /**
     * Forget the remembered position. FML's {@code InputEvent.MouseInputEvent} only fires inside
     * the in-world mouse loop, so the sample freezes while a GuiScreen (our MUI2 window, chat,
     * inventory, ...) is open. When such a screen closes we invalidate the sample and wait for the
     * next real mouse event instead of drawing/hit-testing a stale pointer position.
     */
    public static void invalidate() {
        rawX = UNKNOWN;
        rawY = UNKNOWN;
    }

    public static boolean hasPosition() {
        return rawX != UNKNOWN && rawY != UNKNOWN;
    }

    /** Raw LWJGL event X (bottom-left origin), or -1 when unknown. */
    public static int rawX() {
        return rawX == UNKNOWN ? -1 : rawX;
    }

    public static int rawY() {
        return rawY == UNKNOWN ? -1 : rawY;
    }

    /** GUI-scaled cursor X (top-left origin). */
    public static int guiX(Minecraft mc) {
        if (mc == null || mc.displayWidth <= 0 || rawX == UNKNOWN) return 0;
        ScaledResolution sr = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        return (int) ((double) rawX * sr.getScaledWidth() / mc.displayWidth);
    }

    /** GUI-scaled cursor Y (top-left origin). */
    public static int guiY(Minecraft mc) {
        if (mc == null || mc.displayHeight <= 0 || rawY == UNKNOWN) return 0;
        ScaledResolution sr = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        return (int) (sr.getScaledHeight() - (double) rawY * sr.getScaledHeight() / mc.displayHeight - 1.0D);
    }
}
