package com.rtsforeman.ui.screen;

import com.cleanroommc.modularui.screen.CustomModularScreen;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.rtsforeman.ui.host.SingleWindowHost;
import com.rtsforeman.ui.host.WindowRequest;

/**
 * ModularUI2 screen for every RTS Foreman window. One screen wraps one main panel built by
 * {@link RtsWindowPanelFactory}; the currently only kind is the demo preview.
 *
 * <p>It does not pause the game and does not draw ModularUI2's dark backdrop: the surrounding world
 * and the HUD stay visible so the preview reads like an in-game window.</p>
 *
 * <p><b>MUI2 2.3.99 detail:</b> {@code CustomModularScreen(String)} delegates to
 * {@code ModularScreen(String)}, which calls {@code buildUI(context)} <em>from inside the super
 * constructor</em> — before any subclass field initialisers or constructor statements run. A normal
 * {@code new RtsWindowScreen(request)} therefore cannot see {@code request} in {@code buildUI}.
 * The request is carried across the {@code super(...)} call in a small thread-local set up by
 * {@link #create(WindowRequest)}; that factory is the only way to obtain a screen.</p>
 *
 * <p>On close (ESC, the panel's close button, {@code UiHost.close()}, or another screen replacing
 * ours) MUI2 calls {@link #onClose()}; we notify {@link SingleWindowHost} so its cached window is
 * dropped immediately. The tick reconciliation in {@code ClientTickHandler} is a second safety net.</p>
 */
public final class RtsWindowScreen extends CustomModularScreen {

    /** Owner id passed to ModularUI2. */
    public static final String OWNER = "rtsforeman";

    /**
     * Carries the request from {@link #create(WindowRequest)} into {@link #buildUI(ModularGuiContext)}
     * while the {@code CustomModularScreen} super constructor is still running.
     * Client-thread only; restored/removed in a finally block so nothing leaks.
     */
    private static final ThreadLocal<WindowRequest> PENDING_REQUEST = new ThreadLocal<WindowRequest>();

    private final WindowRequest request;

    /**
     * Create the screen for a request. Always use this instead of a constructor: {@code buildUI}
     * runs during {@code super(...)} and needs the request to be available statically.
     */
    public static RtsWindowScreen create(WindowRequest request) {
        WindowRequest req = request == null
            ? WindowRequest.preview(
                WindowRequest.DEFAULT_PREVIEW_TITLE,
                WindowRequest.DEFAULT_PREVIEW_WIDTH,
                WindowRequest.DEFAULT_PREVIEW_HEIGHT)
            : request;
        WindowRequest previous = PENDING_REQUEST.get();
        PENDING_REQUEST.set(req);
        try {
            return new RtsWindowScreen();
        } finally {
            if (previous == null) PENDING_REQUEST.remove();
            else PENDING_REQUEST.set(previous);
        }
    }

    private RtsWindowScreen() {
        // buildUI(context) has already run once inside super(OWNER), reading PENDING_REQUEST.
        super(OWNER);
        WindowRequest built = PENDING_REQUEST.get();
        this.request = built == null
            ? WindowRequest.preview(
                WindowRequest.DEFAULT_PREVIEW_TITLE,
                WindowRequest.DEFAULT_PREVIEW_WIDTH,
                WindowRequest.DEFAULT_PREVIEW_HEIGHT)
            : built;
        // Not strictly needed (pausesGame is false by default), but state the intent explicitly.
        pausesGame(false);
        // MUI2 defaults to drawing a dark translucent backdrop; we want the world to stay visible.
        drawDarkBackground(false);
    }

    /** The request this screen was created for; never null. */
    public WindowRequest request() {
        return request;
    }

    /** Builds the main panel. Called by ModularUI2 during construction with the pending request. */
    @Override
    public ModularPanel buildUI(ModularGuiContext context) {
        WindowRequest req = PENDING_REQUEST.get();
        if (req == null) {
            req = WindowRequest.preview(
                WindowRequest.DEFAULT_PREVIEW_TITLE,
                WindowRequest.DEFAULT_PREVIEW_WIDTH,
                WindowRequest.DEFAULT_PREVIEW_HEIGHT);
        }
        return RtsWindowPanelFactory.build(this, req);
    }

    /**
     * Called by ModularUI2 when the screen is closed (PanelManager.closeScreen -> this hook).
     * Notifies the host so {@code UiHost.current()} becomes null without waiting for the tick.
     */
    @Override
    public void onClose() {
        super.onClose();
        SingleWindowHost.INSTANCE.onScreenClosed(this);
    }
}
