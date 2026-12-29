package com.rtsforeman;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.camera.AutoWalkController;
import com.rtsforeman.input.InputRouter;
import com.rtsforeman.scan.ForemanStations;
import com.rtsforeman.telemetry.TelemetrySampler;
import com.rtsforeman.ui.host.UiHosts;
import com.rtsforeman.view.ActionBus;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;

/**
 * Runs Foreman's ledger maintenance and telemetry sampling at the END of every client tick.
 *
 * <p>This intentionally does not hook gtnhrts' TaskManager.onClientTick: that method has many early
 * returns, so a TAIL injection stops running whenever a job, projection or plan is active. The FML
 * END phase always runs after gtnhrts' own START-phase tick, so reconciliation still sees whatever
 * gtnhrts wrote during the tick and can remove unbound entries before the next frame is rendered.</p>
 */
public final class ClientTickHandler {

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.END) return;
        try {
            ForemanStations.get()
                .onClientTick();
        } catch (Throwable ignored) {}
        try {
            TelemetrySampler.onGtnhrtsTick();
        } catch (Throwable ignored) {}
        try {
            CameraMode.get()
                .onClientTick(Minecraft.getMinecraft());
        } catch (Throwable t) {
            RtsForeman.LOG.error("[camera] CameraMode tick failed", t);
        }
        try {
            AutoWalkController.get()
                .onClientTick(Minecraft.getMinecraft());
        } catch (Throwable t) {
            AutoWalkController.get().cancel();
            RtsForeman.LOG.error("[camera] AutoWalk tick failed", t);
        }
        // UI intents posted by commands / HUD widgets run here, after chat has closed, so opening
        // a window can never be undone by GuiChat's own teardown. Then reconcile the window
        // against Minecraft's live currentScreen (ESC / other screens) and reset the HUD input
        // latch. Each step is isolated so one failure cannot skip the others.
        try {
            ActionBus.drain(Minecraft.getMinecraft());
        } catch (Throwable t) {
            RtsForeman.LOG.error("[ui] ActionBus drain failed", t);
        }
        try {
            UiHosts.get()
                .reconcile(Minecraft.getMinecraft());
        } catch (Throwable t) {
            RtsForeman.LOG.error("[ui] window reconcile failed", t);
        }
        try {
            InputRouter.onClientTick(Minecraft.getMinecraft());
        } catch (Throwable t) {
            RtsForeman.LOG.error("[ui] InputRouter tick failed", t);
        }
    }

    /**
     * True while this handler has temporarily switched {@code gameSettings.pauseOnLostFocus} off for
     * the camera view and still owes the original {@code true} back at RenderTick END.
     */
    private static boolean cameraPauseSuppressed;

    /**
     * Runs at the start (and now end) of every rendered frame. START accumulates mouse deltas while
     * dragging (so orbit speed is independent of frame rate) and keeps F5 from switching the vanilla
     * perspective underneath the active camera mode; it also brackets the frame with the temporary
     * {@code pauseOnLostFocus} swap described in {@link #suppressAutoPauseInCameraView(Minecraft)}.
     * END hands the original setting back the moment {@code EntityRenderer.updateCameraAndRender}
     * returns.
     */
    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event == null || event.phase == null) return;
        if (event.phase == TickEvent.Phase.START) {
            try {
                CameraMode.get()
                    .onRenderTick();
            } catch (Throwable ignored) {}
            try {
                suppressAutoPauseInCameraView(Minecraft.getMinecraft());
            } catch (Throwable t) {
                RtsForeman.LOG.error("[camera] pause suppression failed", t);
            }
            return;
        }
        if (event.phase == TickEvent.Phase.END) {
            try {
                restoreAutoPause(Minecraft.getMinecraft());
            } catch (Throwable t) {
                RtsForeman.LOG.error("[camera] pause restore failed", t);
            }
        }
    }

    /**
     * 需求（2026-12-24 晚，用户口径）：在相机光标视角里，鼠标移出 Minecraft 窗口导致失焦时，不要自动弹
     * ESC 暂停菜单。
     *
     * <p>原版 {@code EntityRenderer.updateCameraAndRender} 在 {@code !Display.isActive() &&
     * gameSettings.pauseOnLostFocus} 持续约 500ms 后调用 {@code mc.displayInGameMenu()}；它只看这个
     * 设置。所以这里在渲染帧 START（FML 的 RenderTick START 正好在 {@code updateCameraAndRender}
     * 之前）把 {@code pauseOnLostFocus} 临时压成 false，END（紧随其后的 RenderTick END）立刻还原成
     * true。只在本帧内生效：不写 options.txt、不持久化、不改用户设置；该设置原本就是 false 时不动。</p>
     *
     * <p>只在「相机激活且没有打开任何界面」时参与：有界面时原版 {@code displayInGameMenu()} 本来就是
     * no-op（它要求 currentScreen == null），而且开着设置页时临时改值可能被 saveOptions 写进
     * options.txt。手动 ESC 走的是 {@code Minecraft.runTick} 的键盘分支，不经过这个设置，照常暂停。</p>
     */
    private static void suppressAutoPauseInCameraView(Minecraft mc) {
        if (mc == null || mc.gameSettings == null) return;
        boolean want = CameraMode.isActive() && mc.currentScreen == null;
        if (!want) {
            // Camera view ended / a screen opened before END ran (e.g. a skipped END): never leak.
            restoreAutoPause(mc);
            return;
        }
        if (!cameraPauseSuppressed && mc.gameSettings.pauseOnLostFocus) {
            mc.gameSettings.pauseOnLostFocus = false;
            cameraPauseSuppressed = true;
        }
    }

    /** Restore the original {@code pauseOnLostFocus=true} this handler temporarily swapped away. */
    private static void restoreAutoPause(Minecraft mc) {
        if (!cameraPauseSuppressed) return;
        cameraPauseSuppressed = false;
        if (mc != null && mc.gameSettings != null) mc.gameSettings.pauseOnLostFocus = true;
    }
}
