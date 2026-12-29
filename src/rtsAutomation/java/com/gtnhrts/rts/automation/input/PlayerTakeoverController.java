package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Observes real physical input without consuming/rewriting it. World-layer manual input while
 * owned by AUTO hands ownership back to the player and releases all synthetic state in the same
 * tick. Higher UI/IME owners are P107's responsibility; here they only release synthetic keys.
 */
public final class PlayerTakeoverController implements PhysicalInputListener {
    private final PlayerControl control;
    private final InputBridge bridge;
    private final InputBridgeDiagnostics diagnostics;
    private final ImeYieldPolicy imePolicy;
    private final Predicate<InputEvent> automatedWindowEsc;

    public PlayerTakeoverController(PlayerControl control, InputBridge bridge, InputBridgeDiagnostics diagnostics,
            ImeYieldPolicy imePolicy, Predicate<InputEvent> automatedWindowEsc) {
        this.control = Objects.requireNonNull(control, "control");
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.imePolicy = Objects.requireNonNull(imePolicy, "imePolicy");
        this.automatedWindowEsc = automatedWindowEsc == null ? event -> false : automatedWindowEsc;
    }

    public PlayerTakeoverController(PlayerControl control, InputBridge bridge, InputBridgeDiagnostics diagnostics) {
        this(control, bridge, diagnostics, new ImeYieldPolicy(), event -> false);
    }

    @Override
    public void onPhysicalInput(InputEvent event) {
        if (event == null || event.synthetic()) {
            return;
        }
        boolean windowEsc = false;
        try {
            windowEsc = automatedWindowEsc.test(event);
        } catch (RuntimeException ignored) {
            windowEsc = false;
        }
        if (windowEsc) {
            if (control.owner() == ControlOwner.AUTO) {
                control.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, event.tick());
                bridge.releaseAll("gui-takeover");
            }
            return;
        }
        if (event.owner() != InputOwner.WORLD) {
            // IME/text/modal/page owners are routed by P107; never request ownership or synthesize.
            bridge.releaseAll("owner-change");
            return;
        }
        if (control.owner() != ControlOwner.AUTO) {
            return;
        }
        control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, event.tick());
        bridge.releaseAll("player_takeover");
    }

    /**
     * A non-automation window opened while the player was in the world layer. Only an AUTO owner
     * yields (to WAITING_PLAYER/GUI_OPEN); the old lease is withheld and synthetic state is
     * released in the same tick. PAUSED/STOPPED/PLAYER owners are never modified and nothing is
     * closed, resumed or re-acquired.
     */
    public void onManualWindowOpened(long tick) {
        if (control.owner() != ControlOwner.AUTO) {
            return;
        }
        control.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, tick);
        bridge.releaseAll("gui-takeover");
    }

    /**
     * An automation-owned window opened. Synthetic world input is released so no movement key
     * stays held behind a GUI, but control ownership and the lease stay untouched: the release
     * reason is not lease-withholding, so the same AUTO lease continues after the window closes.
     */
    public void onAutomationWindowOpened(long tick) {
        bridge.releaseAll("auto-window");
    }

    /**
     * Any screen closed. Synthetic state is released defensively, ownership is never changed and
     * automation is never resumed - closing a window is not an explicit player re-arm.
     */
    public void onWindowClosed(long tick) {
        bridge.releaseAll("window-closed");
    }

    /**
     * Client world unloaded / left. Requests WORLD_EXIT (P019 keeps PAUSED/STOPPED as-is and moves
     * AUTO/PLAYER/WAITING_PLAYER to WAITING_PLAYER/WORLD_EXIT) and releases all synthetic input in
     * the same tick. Never re-arms automation.
     */
    public void onWorldExit(long tick) {
        control.requestPlayerOwnership(PlayerControl.Reason.WORLD_EXIT, tick);
        bridge.releaseAll("world-exit");
    }
}
