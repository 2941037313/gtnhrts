package com.rtsforeman.view;

import java.util.ArrayList;
import java.util.List;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.ui.host.UiHosts;
import com.rtsforeman.ui.host.WindowRequest;
import com.rtsforeman.ui.hud.HudRoot;

import net.minecraft.client.Minecraft;

/**
 * Tiny single-threaded action queue between UI producers (slash commands, HUD widgets) and the
 * window/HUD hosts.
 *
 * <p>{@link #post(UiAction)} may be called from anywhere on the client thread (including inside
 * {@code GuiChat} command handling, or from a widget's pointer callback) and never opens a screen
 * synchronously. {@link #drain(Minecraft)} runs at the END of each client tick from
 * {@code ClientTickHandler} and executes every queued intent in FIFO order, each inside its own
 * try/catch so one failing intent cannot poison the others or the tick.</p>
 */
public final class ActionBus {

    /** Title used for the demo preview window opened by {@link UiAction#OPEN_PREVIEW}. */
    public static final String PREVIEW_TITLE = "RTS Foreman · UI 预览";
    /** Default preview width in GUI-scaled pixels. */
    public static final int PREVIEW_WIDTH = 360;
    /** Default preview height in GUI-scaled pixels. */
    public static final int PREVIEW_HEIGHT = 220;

    private static final List<UiAction> PENDING = new ArrayList<UiAction>();

    /**
     * True when the HUD preview toggle had to turn the cursor camera on for us. The HUD's pointer
     * routing and cursor marker only exist in camera-cursor mode, so a forced-only HUD would be
     * visible but unclickable (and the vanilla mouse would still be grabbed). Turning the preview
     * off again restores the camera to the state it was in before.
     */
    private static boolean hudPreviewCamera;

    private ActionBus() {}

    /** Queue an intent for the next tick's {@link #drain(Minecraft)}. Null is ignored. */
    public static void post(UiAction action) {
        if (action == null) return;
        synchronized (PENDING) {
            PENDING.add(action);
        }
    }

    /** True when at least one intent is waiting for the next drain. */
    public static boolean hasPending() {
        synchronized (PENDING) {
            return !PENDING.isEmpty();
        }
    }

    /**
     * Execute every intent queued so far, in order. Called once per client tick (END phase).
     * A {@code null} client leaves the queue untouched so a later tick can still run it.
     */
    public static void drain(Minecraft mc) {
        if (mc == null) return;
        List<UiAction> actions;
        synchronized (PENDING) {
            if (PENDING.isEmpty()) return;
            actions = new ArrayList<UiAction>(PENDING);
            PENDING.clear();
        }
        for (UiAction action : actions) {
            if (action == null) continue;
            try {
                apply(action, mc);
            } catch (Throwable ignored) {
                // Each intent is isolated: a missing HUD or a failed window open must not break the tick.
            }
        }
    }

    private static void apply(UiAction action, Minecraft mc) {
        switch (action) {
            case OPEN_PREVIEW:
                UiHosts.get()
                    .open(WindowRequest.preview(PREVIEW_TITLE, PREVIEW_WIDTH, PREVIEW_HEIGHT));
                break;
            case CLOSE_WINDOW:
                UiHosts.get()
                    .close();
                break;
            case TOGGLE_HUD_PREVIEW: {
                boolean on = HudRoot.get()
                    .toggleForced();
                if (on) {
                    // HUD hit-testing + cursor marker only work in camera-cursor mode; turn the
                    // cursor camera on together with the dev HUD preview (restored when turned off).
                    if (mc != null && !CameraMode.isActive() && CameraMode.get()
                        .setEnabled(mc, true)) {
                        hudPreviewCamera = true;
                    }
                } else {
                    restorePreviewCamera(mc);
                }
                break;
            }
            case DISABLE_HUD_FORCE:
                HudRoot.get()
                    .setForced(false);
                restorePreviewCamera(mc);
                break;
            default:
                break;
        }
    }

    /** Undo the camera we enabled only for the HUD preview; never turns off a user-started view. */
    private static void restorePreviewCamera(Minecraft mc) {
        if (!hudPreviewCamera) return;
        hudPreviewCamera = false;
        try {
            if (mc != null && CameraMode.isActive() && !HudRoot.get()
                .isForced()) {
                CameraMode.get()
                    .setEnabled(mc, false);
            }
        } catch (Throwable ignored) {
            // A failed restore must not break the action drain.
        }
    }
}
