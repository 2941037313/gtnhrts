package com.rtsforeman.camera;

import com.rtsforeman.ui.hud.HudRoot;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraftforge.client.event.RenderGameOverlayEvent;

/**
 * Forge overlay bridge for the cursor camera.
 *
 * <p>Hides the vanilla centre crosshair while the camera is active (unchanged) and delegates the
 * HUD pass to {@code ui.hud.HudRoot}. All widgets, colours and GL state handling live in
 * {@code ui.hud}; this class only decides when the pass runs and guards it with a try/catch.
 * JourneyMap is hidden for camera frames only, without modifying its saved options.</p>
 */
public final class CameraOverlayHandler {

    // JourneyMap is optional. Its cancellable render event is posted on the Forge bus.
    @SubscribeEvent
    public void onOptionalOverlay(cpw.mods.fml.common.eventhandler.Event event) {
        if (CameraMode.isActive() && event.isCancelable()
                && "journeymap.api.minimap.MiniMapRenderEvent".equals(event.getClass().getName())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onOverlayPre(RenderGameOverlayEvent.Pre event) {
        if (event == null || event.type != RenderGameOverlayEvent.ElementType.CROSSHAIRS) return;
        if (CameraMode.isActive()) event.setCanceled(true);
    }

    /**
     * Post-HUD pass: after all vanilla/Forge HUD elements, hand off to the HUD layer. Whether the
     * HUD is actually shown (no screen open, HUD not hidden, camera cursor or dev force) is decided
     * by {@link HudRoot#isShowing(Minecraft)}. A HUD failure must never break the overlay pass.
     */
    @SubscribeEvent
    public void onOverlayPost(RenderGameOverlayEvent.Post event) {
        if (event == null || event.type != RenderGameOverlayEvent.ElementType.ALL) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.gameSettings == null || mc.gameSettings.hideGUI) return;
        try {
            ScaledResolution resolution = event.resolution;
            if (resolution == null) resolution = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
            HudRoot.get().render(mc, resolution);
        } catch (Throwable ignored) {
            // The HUD must never break the whole overlay render pass.
        }
    }
}
