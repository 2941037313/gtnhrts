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
}
