package com.rtsforeman.input;

import com.rtsforeman.camera.CameraInputRouter;
import com.rtsforeman.ui.hud.HudRoot;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.InventoryPlayer;

import org.lwjgl.input.Mouse;

/**
 * Single routing point for mouse input while the cursor camera is active.
 *
 * <p>Priority: an open window (handled by vanilla / ModularUI2, we are not called) &gt; HUD widgets
 * &gt; the world cursor (vanilla mining / attack or {@link CameraInputRouter} for right-click use and
 * wheel). The vanilla hooks in {@code MixinMinecraftCameraInput}/{@code MixinEntityRendererCamera}
 * call this class instead of {@code CameraInputRouter} directly; the world logic itself stays in
 * {@code CameraInputRouter}.</p>
 */
public final class InputRouter {

    /** True between a HUD left press and its release, so the held-dig entry stays suppressed. */
    private static boolean hudLeftCaptured;
    /** Same idea for right click: vanilla repeats func_147121_ag while the button is held. */
    private static boolean hudRightCaptured;
    /**
     * 世界右键按下沿锁：按住右键时原版每 tick 重复调 func_147121_ag（while isPressed + delay==0），
     * 只把第一次当新指挥；否则「走路中右键改道」会每 tick 重置 ticks/卡住计时。
     */
    private static boolean worldRightLatched;
    /** True while a screen was open last tick, so closing it can invalidate the frozen cursor sample. */
    private static boolean screenWasOpen;

    private InputRouter() {}

    /** Left click (attack / start digging). Returns true to cancel vanilla. */
    public static boolean suppressWorldLeftClick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen != null) return false;
        if (InputMode.current(mc) != InputMode.CAMERA_CURSOR || !CursorTracker.hasPosition()) return false;
        int gx = CursorTracker.guiX(mc);
        int gy = CursorTracker.guiY(mc);
        if (!HudRoot.get().isOverUi(mc, gx, gy)) {
            hudLeftCaptured = false;
            return false;
        }
        hudLeftCaptured = true;
        HudRoot.get().dispatchPointerDown(mc, gx, gy, 0);
        return true;
    }

    /** Held-left continuous digging. Returns true to cancel vanilla. */
    public static boolean suppressWorldLeftHold() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen != null) return false;
        if (InputMode.current(mc) != InputMode.CAMERA_CURSOR || !CursorTracker.hasPosition()) {
            hudLeftCaptured = false;
            return false;
        }
        int gx = CursorTracker.guiX(mc);
        int gy = CursorTracker.guiY(mc);
        boolean over = HudRoot.get().isOverUi(mc, gx, gy);
        if (hudLeftCaptured || over) {
            if (!hudLeftCaptured) {
                hudLeftCaptured = true;
                if (mc.playerController != null) mc.playerController.resetBlockRemoving();
            }
            return true;
        }
        return false;
    }

    /** Right click: HUD widgets first, otherwise the cursor world target (walk / open GUI). */
    public static boolean onWorldRightClick(Minecraft mc) {
        if (mc == null) return false;
        if (InputMode.current(mc) == InputMode.CAMERA_CURSOR && CursorTracker.hasPosition()) {
            int gx = CursorTracker.guiX(mc);
            int gy = CursorTracker.guiY(mc);
            if (HudRoot.get().isOverUi(mc, gx, gy)) {
                // Vanilla calls func_147121_ag repeatedly while the right button is held: dispatch
                // the press edge only once, then swallow the repeats until the button is released.
                if (!hudRightCaptured) {
                    hudRightCaptured = true;
                    worldRightLatched = true; // 这次按住已经给了 HUD：按住期间移到世界上也不再被当新指挥
                    HudRoot.get().dispatchPointerDown(mc, gx, gy, 1);
                }
                return true;
            }
        }
        if (InputMode.current(mc) == InputMode.CAMERA_CURSOR) {
            if (worldRightLatched) return true; // 按住右键的自动重复：不重复下命令/改道，等松手后再按
            worldRightLatched = true;
        }
        return CameraInputRouter.onWorldRightClick(mc);
    }

    /** Wheel: HUD scroll first, then the existing camera zoom / hotbar behaviour. */
    public static void onWheel(InventoryPlayer inventory, int amount) {
        Minecraft mc = Minecraft.getMinecraft();
        // The wheel redirect runs before this mouse event's fireMouseInput(), so refresh the sample
        // from the current event before hit-testing the HUD.
        if (mc != null && mc.currentScreen == null && Mouse.isCreated()) {
            CursorTracker.record(Mouse.getEventX(), Mouse.getEventY());
        }
        if (mc != null && InputMode.current(mc) == InputMode.CAMERA_CURSOR && CursorTracker.hasPosition()) {
            int gx = CursorTracker.guiX(mc);
            int gy = CursorTracker.guiY(mc);
            if (HudRoot.get().dispatchWheel(mc, gx, gy, amount)) return;
        }
        CameraInputRouter.onWheel(inventory, amount);
    }

    /** After vanilla's getMouseOver: the cursor ray must not target blocks under our HUD. */
    public static void afterGetMouseOver(Minecraft mc, float partialTicks) {
        if (mc != null && InputMode.current(mc) == InputMode.CAMERA_CURSOR && CursorTracker.hasPosition()) {
            int gx = CursorTracker.guiX(mc);
            int gy = CursorTracker.guiY(mc);
            if (HudRoot.get().isOverUi(mc, gx, gy)) {
                mc.objectMouseOver = null;
                mc.pointedEntity = null;
                return;
            }
        }
        CameraInputRouter.afterGetMouseOver(mc, partialTicks);
    }

    /**
     * Per-tick housekeeping: close the HUD left/right button latches once the buttons are
     * released, and drop the frozen cursor sample when a screen closes (FML mouse events only fire
     * inside the in-world mouse loop, so the position recorded before the screen opened is stale).
     */
    public static void onClientTick(Minecraft mc) {
        if (mc == null) return;
        if (mc.currentScreen != null) {
            screenWasOpen = true;
            hudLeftCaptured = false;
            hudRightCaptured = false;
            worldRightLatched = false;
            return;
        }
        if (screenWasOpen) {
            screenWasOpen = false;
            CursorTracker.invalidate();
            hudLeftCaptured = false;
            hudRightCaptured = false;
            worldRightLatched = false;
        }
        if (InputMode.current(mc) != InputMode.CAMERA_CURSOR) {
            hudLeftCaptured = false;
            hudRightCaptured = false;
            worldRightLatched = false;
            return;
        }
        if (!Mouse.isButtonDown(1)) {
            hudRightCaptured = false;
            worldRightLatched = false;
        }
        if (!Mouse.isButtonDown(0)) {
            if (hudLeftCaptured) {
                hudLeftCaptured = false;
                if (CursorTracker.hasPosition()) {
                    HudRoot.get().dispatchPointerUp(mc, CursorTracker.guiX(mc), CursorTracker.guiY(mc), 0);
                }
            }
        }
    }
}
