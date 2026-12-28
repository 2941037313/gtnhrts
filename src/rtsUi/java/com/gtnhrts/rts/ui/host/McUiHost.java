package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiHost;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;

/**
 * Concrete UiHost over a real Minecraft screen. Input and command semantics remain P104/P015;
 * no static singleton/ThreadLocal is used. GL/font/IME are compile-verified here and real runtime
 * interaction is a P147 item (no display is opened by headless tests).
 */
public final class McUiHost implements UiHost {
    private final HostServices services; private final HostSceneBuilder scene; private final DiagnosticSink diagnostics;
    private final FontRenderer font; private final HostViewport viewport; private final HostInputBridge input;
    private final ImeHostBridge ime = new ImeHostBridge(); private final PointerCapture pointer = new PointerCapture();
    private final RenderThrottle throttle = new RenderThrottle(); private final McDrawRenderer renderer;
    private final boolean available;
    private boolean screenOpen, textFocus, inputErrorReported, sceneErrorReported;
    private int textX, textY, textWidth, textHeight;
    private long tick, lastRevision = -1L;
    private DrawList lastFrame;
    public McUiHost(HostServices services, HostSceneBuilder scene, FontRenderer font, DiagnosticSink diagnostics) {
        this.services = services; this.scene = scene; this.font = font; this.diagnostics = Objects.requireNonNull(diagnostics);
        this.available = services != null && scene != null && font != null;
        this.viewport = new HostViewport(diagnostics); this.input = new HostInputBridge(viewport);
        this.renderer = new McDrawRenderer(diagnostics, services == null ? s -> s : services::label);
    }
    public boolean available() { return available; }
    public HostViewport viewport() { return viewport; }
    public HostInputBridge input() { return input; }
    public ImeHostBridge ime() { return ime; }
    public PointerCapture pointer() { return pointer; }
    public RenderThrottle throttle() { return throttle; }
    public synchronized DrawList lastFrame() { return lastFrame; }
    public synchronized boolean isTextInputActive() { return textFocus; }
    public synchronized int textInputX() { return textX; } public synchronized int textInputY() { return textY; }
    public synchronized int textInputWidth() { return textWidth; } public synchronized int textInputHeight() { return textHeight; }
    public synchronized long tick() { return tick; }
    @Override public void requestRender() { if (available) throttle.requestRender(); }
    @Override public synchronized void openScreen(PageId page) {
        if (!available) { unavailable("hostUnavailable"); return; }
        if (page == null) { unavailable("noPage"); return; }
        try {
            services.runtime().openPage(page); requestRender();
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return;
            if (!(mc.currentScreen instanceof McUiScreen)) mc.displayGuiScreen(new McUiScreen(this, page));
        } catch (RuntimeException failure) { unavailable("openFailed"); }
    }
    @Override public synchronized void closeScreen() {
        if (!screenOpen) return;
        try { Minecraft mc = Minecraft.getMinecraft(); if (mc != null && mc.currentScreen instanceof McUiScreen) mc.displayGuiScreen(null); else onScreenClosed(); }
        catch (RuntimeException failure) { onScreenClosed(); }
    }
    @Override public synchronized boolean isScreenOpen() { return screenOpen; }
    @Override public synchronized void capturePointer(boolean on) {
        pointer.capture(on);
        try { Minecraft mc = Minecraft.getMinecraft(); if (mc != null && mc.mouseHelper != null) { if (on) mc.mouseHelper.grabMouseCursor(); else mc.mouseHelper.ungrabMouseCursor(); } }
        catch (RuntimeException failure) { inputError("pointerCapture"); }
    }
    @Override public synchronized void setTextInput(boolean on, int x, int y, int w, int h) {
        textFocus = on; textX = x; textY = y; textWidth = Math.max(0, w); textHeight = Math.max(0, h); requestRender();
    }
    @Override public synchronized void publish(Overlay overlay) {
        if (!available || overlay == null) return; try { if (services.runtime().publishOverlay(overlay)) requestRender(); } catch (RuntimeException failure) { sceneError("overlayFailed"); }
    }
    @Override public synchronized void clearOverlays(PageId owner) {
        if (!available || owner == null) return; try { if (services.runtime().clearOverlays(owner) > 0) requestRender(); } catch (RuntimeException failure) { sceneError("clearOverlaysFailed"); }
    }
    /** Called by McUiBackend once per client tick; P104 tick handles command timeouts, no wall clock here. */
    public synchronized void onTick(long clientTick) {
        if (!available || !screenOpen) return;
        tick = Math.max(0L, clientTick);
        boolean pageChanged = false;
        try { pageChanged = scene.tick(tick); } catch (RuntimeException failure) { sceneError("sceneTickFailed"); }
        long revision = services.runtime().revisionNumber();
        if (pageChanged || revision != lastRevision) { lastRevision = revision; throttle.requestRender(); }
    }
    /** All physical input funnels through HostInputBridge then this guard/P104 router exactly once. */
    public synchronized UiInputReply routeInput(UiInputEvent event) {
        if (!available || event == null) return world();
        try {
            ImeHostBridge.Outcome handled = ime.handle(event);
            if (handled.clearComposition() || handled.consumed()) services.runtime().ime().clear();
            if (handled.requestRender()) requestRender();
            if (handled.consumed()) return new UiInputReply(true, InputOwner.IME_COMPOSING, true, true, false, false, false);
            UiInputReply reply = services.runtime().onInput(handled.event());
            applyReply(reply); return reply == null ? world() : reply;
        } catch (RuntimeException failure) {
            inputError("inputDispatch"); return new UiInputReply(true, InputOwner.PAGE, true, true, false, false, false);
        }
    }
    private void applyReply(UiInputReply reply) {
        if (reply.capturePointer()) capturePointer(true);
        if (reply.releasePointer()) capturePointer(false);
        if (reply.requestTextFocus()) textFocus = true;
        requestRender();
    }
    public synchronized void onScreenOpened(McUiScreen screen) { if (!available) return; screenOpen = true; lastRevision = -1L; requestRender(); }
    public synchronized void onScreenClosed() {
        if (!screenOpen) return;
        screenOpen = false; textFocus = false; pointer.resetTransient(); ime.reset(); throttle.invalidate();
        tick = 0L; lastRevision = -1L;
        try { Minecraft mc = Minecraft.getMinecraft(); if (mc != null && mc.mouseHelper != null) mc.mouseHelper.ungrabMouseCursor(); }
        catch (RuntimeException | LinkageError ignored) { }
        try { services.runtime().flush(); } catch (RuntimeException failure) { sceneError("flushFailed"); }
    }
    public synchronized void onFocusLost() { try { routeInput(input.focusLost()); } catch (RuntimeException failure) { inputError("focusLost"); } pointer.resetTransient(); ime.reset(); textFocus = false; }
    /** Called only by McUiScreen; same-frame viewport rebuild + dirty-only scene build + cached-frame draw. */
    public synchronized boolean drawScreen(McUiScreen screen, int mouseX, int mouseY, float partialTicks, double guiScale) {
        if (!available) return false;
        try {
            Viewport current = viewport.viewport();
            boolean dirty = throttle.beginFrame(Math.max(0L, tick));
            if (dirty) {
                try {
                    DrawList built = scene.buildScene(new HostSceneBuilder.RenderFrame(current, services.theme(), services.text(), services.runtime().revisionNumber()));
                    if (built != null) { lastFrame = built; sceneErrorReported = false; }
                    else sceneError("sceneNull");
                } catch (RuntimeException failure) { sceneError("sceneBuildFailed"); }
            }
            if (lastFrame == null) return false;
            return renderer.render(lastFrame, services.theme(), viewport, font, guiScale);
        } catch (RuntimeException failure) { inputError("renderFrame"); return false; }
    }
    public synchronized void updateViewport(double framebufferWidth, double framebufferHeight, double guiScale, double dpr) {
        long before = viewport.generation(); Viewport updated = viewport.update(framebufferWidth, framebufferHeight, guiScale, dpr);
        if (viewport.generation() != before) { pointer.resetTransient(); throttle.invalidate(); }
    }
    private static UiInputReply world() { return new UiInputReply(false, InputOwner.WORLD, false, false, false, false, false); }
    private void unavailable(String reason) { diag("RTS-UI-001", "rts.ui.host.backendUnavailable", reason); }
    private void inputError(String reason) {
        if (inputErrorReported) return; inputErrorReported = true; diag("RTS-UI-001", "rts.ui.host.inputError", reason);
    }
    private void sceneError(String reason) { if (sceneErrorReported) return; sceneErrorReported = true; diag("RTS-UI-001", "rts.ui.host.renderError", reason); }
    private void diag(String code, String messageKey, String reason) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.host", code, Severity.WARN, messageKey, "ui-host", Map.of("reason", reason), null, null)); } catch (RuntimeException ignored) { }
    }
}
