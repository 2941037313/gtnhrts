package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Neutral policy adapter for the Forge input host. The host reads raw Minecraft/Forge events and
 * passes already-classified facts here; this class turns them into P044 calls:
 *
 * <ul>
 *   <li>World-layer physical movement keys and left/right mouse buttons become non-synthetic
 *       {@link InputEvent}s so {@link PlayerTakeoverController} can yield AUTO to the player.
 *       RTS bindings (B/G/P and the Shift+P chord), menu/chat keys and raw modifier keys are never
 *       forwarded here, so their own handlers keep their semantics.</li>
 *   <li>A window (GuiOpenEvent) is classified with the injected auto-window probe. A screen opened
 *       while another screen is already open is always player-owned, even if the probe still
 *       reports an automation session underneath (e.g. NEI opened on top of an automation
 *       container).</li>
 *   <li>Vanilla transient/loading screens (multiplayer join terrain download, end credits) are
 *       neither automation nor player windows: they never change ownership and never make the
 *       route non-WORLD, so a fresh world load does not strand automation in WAITING_PLAYER. The
 *       Forge host decides which screens are transient from their vanilla classes.</li>
 *   <li>No window is ever closed, no event is consumed and automation is never re-armed. Route
 *       ownership for P044 is derived from world presence, screen presence and the latched
 *       automation-window classification: out of world is fail-closed, the world layer and an
 *       automation-owned container are WORLD, every other screen is PAGE.</li>
 * </ul>
 *
 * <p>Kept free of Minecraft/Forge types so the complete policy is headless-testable; the Forge host
 * supplies the probe, the clock and the raw event reads.</p>
 */
public final class ForgeInputAdapter {
    public static final int MOUSE_BUTTON_LEFT = 0;
    public static final int MOUSE_BUTTON_RIGHT = 1;

    private final PhysicalInputPolicy policy;
    private final LiveInputOwnership live;
    private final BooleanSupplier autoWindowProbe;
    private boolean screenOpen;
    private boolean automationWindowOpen;
    private boolean transientWindowOpen;

    public ForgeInputAdapter(PhysicalInputPolicy policy, LiveInputOwnership live, BooleanSupplier autoWindowProbe) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.live = Objects.requireNonNull(live, "live");
        this.autoWindowProbe = Objects.requireNonNull(autoWindowProbe, "autoWindowProbe");
    }

    /**
     * Observes a world-layer key event. Only non-repeat presses/releases of forwardable movement
     * keys are forwarded; everything else (RTS/menu keys, modifiers, repeats) is ignored.
     *
     * @return true when the event was forwarded to P044
     */
    public boolean onPhysicalKey(long tick, int keyCode, boolean down, boolean repeat) {
        if (repeat || keyCode <= 0 || !policy.isForwardablePhysicalKey(keyCode)) {
            return false;
        }
        live.onPhysicalInput(new InputEvent(safeTick(tick), InputKind.KEY, InputOwner.WORLD,
                down ? keyCode : -keyCode, 0, 0.0d, 0.0d, false));
        return true;
    }

    /**
     * Observes a world-layer left/right mouse button event. Both press and release are forwarded;
     * {@code keyCode} carries the press/release sign and {@code mouseButton} the button index.
     *
     * @return true when the event was forwarded to P044
     */
    public boolean onPhysicalMouseButton(long tick, int button, boolean down) {
        if (button != MOUSE_BUTTON_LEFT && button != MOUSE_BUTTON_RIGHT) {
            return false;
        }
        live.onPhysicalInput(new InputEvent(safeTick(tick), InputKind.MOUSE_BUTTON, InputOwner.WORLD,
                down ? button + 1 : -(button + 1), button, 0.0d, 0.0d, false));
        return true;
    }

    /**
     * Observes a world-layer mouse motion event. Camera motion only counts as manual input when the
     * policy opts in ({@link PhysicalInputPolicy#mouseMotionTakeover()}); it is off by default so an
     * incidental camera nudge does not abort an order. Physical look itself is applied by vanilla;
     * nothing is synthesized here.
     *
     * @return true when the event was forwarded to P044
     */
    public boolean onPhysicalMouseMove(long tick, double deltaX, double deltaY) {
        if (!policy.mouseMotionTakeover() || !Double.isFinite(deltaX) || !Double.isFinite(deltaY)
                || (deltaX == 0.0d && deltaY == 0.0d)) {
            return false;
        }
        live.onPhysicalInput(new InputEvent(safeTick(tick), InputKind.MOUSE_MOVE, InputOwner.WORLD,
                0, 0, deltaX, deltaY, false));
        return true;
    }

    /**
     * Handles a GuiOpenEvent with a non-null screen. A screen requested while another screen is
     * already showing is always treated as player-owned (even if the probe still reports an
     * automation session underneath), because the automation only opens its own container from the
     * world layer; this also covers a foreign overlay (e.g. NEI) on top of an automation container.
     * The route view is refreshed immediately so the next scheduler tick sees the new owner.
     *
     * @return true when classified as an automation-owned window
     */
    public boolean onWindowOpened(long tick) {
        long safeTick = safeTick(tick);
        boolean anotherScreenOpen = screenOpen;
        boolean automation = !anotherScreenOpen && probe();
        screenOpen = true;
        automationWindowOpen = automation;
        transientWindowOpen = false;
        if (automation) {
            live.takeover().onAutomationWindowOpened(safeTick);
        } else {
            live.takeover().onManualWindowOpened(safeTick);
        }
        live.refreshRoute(safeTick);
        return automation;
    }

    /**
     * Handles a vanilla transient screen (terrain download, end credits): never automation-owned
     * and never player-owned. Ownership is untouched, synthetic state is released defensively (no
     * withholding reason) and the route stays WORLD so loading a fresh world does not yield.
     */
    public void onTransientWindowOpened(long tick) {
        long safeTick = safeTick(tick);
        screenOpen = true;
        automationWindowOpen = false;
        transientWindowOpen = true;
        live.takeover().onWindowClosed(safeTick);
        live.refreshRoute(safeTick);
    }

    /**
     * Handles a GuiOpenEvent with a null screen (any screen closed). Never changes ownership and
     * never resumes automation; the latched automation-window flag is cleared.
     */
    public void onWindowClosed(long tick) {
        long safeTick = safeTick(tick);
        screenOpen = false;
        automationWindowOpen = false;
        transientWindowOpen = false;
        live.takeover().onWindowClosed(safeTick);
        // Publish WORLD right now: a player may have an explicit start pending and the next
        // scheduler tick must not observe the route from while the screen was still open.
        live.refreshRoute(safeTick);
    }

    /** Client world left/unloaded: WORLD_EXIT + release, latched state cleared. */
    public void onWorldExit(long tick) {
        screenOpen = false;
        automationWindowOpen = false;
        transientWindowOpen = false;
        live.takeover().onWorldExit(safeTick(tick));
    }

    /** Per-tick route refresh + guard; delegates to the installed component. */
    public GuardVerdict onTick(long tick) {
        return live.tick(tick);
    }

    public boolean automationWindowOpen() {
        return automationWindowOpen;
    }

    public boolean transientWindowOpen() {
        return transientWindowOpen;
    }

    /** Event-tracked screen presence (GuiOpenEvent fires before the screen field flips). */
    public boolean screenOpen() {
        return screenOpen;
    }

    public PhysicalInputPolicy policy() {
        return policy;
    }

    public LiveInputOwnership live() {
        return live;
    }

    /**
     * Route owner reported to P044/P107. Null out of world (fail-closed without per-tick noise in
     * menus), WORLD in the world layer and while the automation owns the open container, PAGE for
     * any other screen.
     */
    public InputOwner routeOwner(boolean worldPresent) {
        if (!worldPresent) {
            return null;
        }
        if (!screenOpen || automationWindowOpen || transientWindowOpen) {
            return InputOwner.WORLD;
        }
        return InputOwner.PAGE;
    }

    private boolean probe() {
        try {
            return autoWindowProbe.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static long safeTick(long tick) {
        return Math.max(0L, tick);
    }
}
