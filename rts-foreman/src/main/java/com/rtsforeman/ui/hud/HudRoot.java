package com.rtsforeman.ui.hud;

import com.rtsforeman.input.InputMode;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRoot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;

import org.lwjgl.opengl.GL11;

/**
 * Entry point of the cursor-camera HUD. Owns the widget tree, decides when the HUD is shown and
 * wraps the render pass in the GL attribute push/pop the old placeholder handler used.
 *
 * <p>Shown only while no screen is open, the F3 HUD is not hidden and either the cursor camera is
 * the active input mode or a dev preview was forced through {@link #setForced(boolean)}.
 * This layer paints widgets and consumes pointer input that lands on them.</p>
 *
 * <p>Pointer lookups and dispatch rebuild the layout from a fresh {@link ScaledResolution} so the
 * hit boxes always match the last rendered frame, including after a GUI-scale change. All methods
 * run on the client thread. Rendering exceptions are intentionally not caught here: the Forge
 * overlay bridge ({@code camera.CameraOverlayHandler}) owns the try/catch around this call, while
 * the GL attribute pop lives in the {@code finally} below.</p>
 */
public final class HudRoot {

    private static final HudRoot INSTANCE = new HudRoot();

    private final UiRoot root = new UiRoot();
    private boolean widgetsBuilt;
    private boolean forced;

    private CursorWidget cursorWidget;

    private HudRoot() {}

    public static HudRoot get() {
        return INSTANCE;
    }

    /**
     * The widget tree behind the HUD, in paint order (later widgets are on top). Exposed for
     * diagnostics/other UI code; the HUD keeps ownership of it.
     */
    public UiRoot root() {
        ensureWidgets();
        return root;
    }

    private void ensureWidgets() {
        if (widgetsBuilt) return;
        widgetsBuilt = true;
        root.add(new WorkOrderWidget());
        ActionBarWidget actions = root.add(new ActionBarWidget());
        root.add(new OperationPreviewWidget(actions));
        root.add(new InventoryWidget());
        cursorWidget = root.add(new CursorWidget());
    }

    // ---- visibility ----------------------------------------------------------------------------

    /**
     * Whether the HUD may be drawn right now: no screen open, HUD not hidden, and either the dev
     * preview override is on or the cursor camera is the active input mode.
     */
    public boolean isShowing(Minecraft mc) {
        if (mc == null || mc.currentScreen != null || mc.gameSettings == null || mc.gameSettings.hideGUI) return false;
        return forced || InputMode.isCameraCursor(mc);
    }

    // ---- dev preview override ------------------------------------------------------------------

    public void setForced(boolean forced) {
        this.forced = forced;
    }

    public boolean isForced() {
        return forced;
    }

    /** Flips the dev preview override and returns the new state. */
    public boolean toggleForced() {
        this.forced = !this.forced;
        return this.forced;
    }

    // ---- render --------------------------------------------------------------------------------

    /**
     * Render pass. Does nothing unless {@link #isShowing(Minecraft)} is true. The GL attribute
     * push/pop and the colour restore mirror the old placeholder handler; the caller catches any
     * Throwable so a HUD bug can never break the whole overlay pass.
     */
    public void render(Minecraft mc, ScaledResolution resolution) {
        if (!isShowing(mc)) return;
        ensureWidgets();

        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            prepare(mc, metricsFor(mc, resolution));
            root.render(new UiDraw(mc));
        } finally {
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            GL11.glPopAttrib();
        }
    }

    // ---- hit testing / pointer dispatch --------------------------------------------------------

    /** True when the pointer is over a visible HUD widget (the cursor marker never counts). */
    public boolean isOverUi(Minecraft mc, int guiX, int guiY) {
        if (!prepareHitTest(mc)) return false;
        return root.isOverUi(guiX, guiY);
    }

    public boolean dispatchPointerDown(Minecraft mc, int guiX, int guiY, int button) {
        if (!prepareHitTest(mc)) return false;
        return root.dispatchPointerDown(guiX, guiY, button);
    }

    public boolean dispatchPointerUp(Minecraft mc, int guiX, int guiY, int button) {
        if (!prepareHitTest(mc)) return false;
        return root.dispatchPointerUp(guiX, guiY, button);
    }

    public boolean dispatchWheel(Minecraft mc, int guiX, int guiY, int amount) {
        if (!prepareHitTest(mc)) return false;
        return root.dispatchWheel(guiX, guiY, amount);
    }

    // ---- internals -----------------------------------------------------------------------------

    private boolean prepareHitTest(Minecraft mc) {
        if (!isShowing(mc)) return false;
        ensureWidgets();
        prepare(mc, metricsFor(mc, null));
        return true;
    }

    /** Refresh per-frame widget state and resolve every widget rectangle from {@code metrics}. */
    private void prepare(Minecraft mc, UiMetrics metrics) {
        cursorWidget.updateVisibility(mc);
        root.layout(metrics);
    }

    private static UiMetrics metricsFor(Minecraft mc, ScaledResolution resolution) {
        if (resolution != null) return UiMetrics.of(resolution);
        if (mc == null) return new UiMetrics(0, 0, 1);
        return UiMetrics.of(new ScaledResolution(mc, mc.displayWidth, mc.displayHeight));
    }
}
