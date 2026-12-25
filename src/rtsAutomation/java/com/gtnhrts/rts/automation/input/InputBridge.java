package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The single SyntheticInputPort implementation. KEY uses keyCode sign as action
 * (positive=press, negative=release, abs=bound code); MOUSE_BUTTON uses mouseButton 0/1 and the
 * sign of keyCode as press/release action. MOUSE_MOVE cursorX/Y are yaw/pitch degree deltas.
 * This sign convention is a local package contract because frozen InputEvent has no action flag.
 */
public final class InputBridge implements SyntheticInputPort {
    private final InputBridgeConfig config;
    private final InputGuard guard;
    private final InputBridgeDiagnostics diagnostics;
    private final PressedInputRegistry registry;
    private final SyntheticKeySender keySender;
    private final SyntheticMouseSender mouseSender;
    private final SyntheticLookSender lookSender;
    private long currentTick = -1L;
    private int eventsThisTick;
    private String lastReleaseReason = "none";
    private Long activeLeaseId;
    private Long withheldLeaseId;

    public InputBridge(InputBridgeConfig config, InputGuard guard, InputBridgeDiagnostics diagnostics,
            PressedInputRegistry registry, SyntheticKeySender keySender, SyntheticMouseSender mouseSender,
            SyntheticLookSender lookSender) {
        this.config = Objects.requireNonNull(config, "config");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.keySender = Objects.requireNonNull(keySender, "keySender");
        this.mouseSender = Objects.requireNonNull(mouseSender, "mouseSender");
        this.lookSender = Objects.requireNonNull(lookSender, "lookSender");
    }

    public static InputBridge create(InputBridgeConfig config, WorldQuery world, InputOwnerSource ownerSource,
            SyntheticKeySender.KeySink keySink, SyntheticMouseSender.MouseSink mouseSink,
            SyntheticLookSender.LookSink lookSink, InputBridgeDiagnostics diagnostics) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(diagnostics, "diagnostics");
        InputGuard guard = new InputGuard(config, world, ownerSource, diagnostics);
        return new InputBridge(config, guard, diagnostics, new PressedInputRegistry(),
                new SyntheticKeySender(config.allowedKeyCodes(), keySink),
                new SyntheticMouseSender(mouseSink),
                new SyntheticLookSender(config.maxLookYawDelta(), config.maxLookPitchDelta(), lookSink));
    }

    @Override
    public boolean send(InputEvent event, PlayerControl control) {
        if (event == null) {
            guard.check(0L, control);
            releaseAll("guard");
            return false;
        }
        GuardVerdict verdict = guard.check(event, control);
        if (!verdict.allowed()) {
            releaseAll("guard");
            return false;
        }
        Long lease = leaseId(control);
        if (withheldLeaseId != null) {
            if (withheldLeaseId.equals(lease)) {
                diagnostics.recordError(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, event.tick(), event.kind(),
                        event.owner(), lease, revision(control), "recheck-required");
                releaseAll("guard");
                return false;
            }
            withheldLeaseId = null;
        }
        activeLeaseId = lease;
        if (!event.synthetic()) {
            return reject(InputBridgeDiagnostics.REPLAY_FORBIDDEN, event, control, "non-synthetic");
        }
        if (event.owner() != InputOwner.WORLD) {
            return reject(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, event, control, "event-owner");
        }
        if (event.tick() < currentTick) {
            return reject(InputBridgeDiagnostics.REPLAY_FORBIDDEN, event, control, "stale-tick");
        }
        if (event.tick() > currentTick) {
            currentTick = event.tick();
            eventsThisTick = 0;
        }
        return switch (event.kind()) {
            case KEY -> handleKey(event, control);
            case MOUSE_BUTTON -> handleMouseButton(event, control);
            case MOUSE_MOVE -> handleLook(event, control);
            default -> reject(InputBridgeDiagnostics.UNSUPPORTED, event, control, "unsupported-kind");
        };
    }

    private boolean handleKey(InputEvent event, PlayerControl control) {
        int code = event.keyCode();
        if (code == 0 || code == Integer.MIN_VALUE) {
            return reject(InputBridgeDiagnostics.UNSUPPORTED, event, control, "invalid-key");
        }
        boolean press = code > 0;
        int key = Math.abs(code);
        if (!config.allowedKeyCodes().contains(key)) {
            return reject(InputBridgeDiagnostics.UNSUPPORTED, event, control, "forbidden-key");
        }
        if (press) {
            if (registry.hasKey(key)) {
                return true;
            }
            if (!reserveEventSlot(event, control)) {
                return false;
            }
            keySender.press(key);
            registry.pressKey(key);
            return true;
        }
        if (!registry.hasKey(key)) {
            return reject(InputBridgeDiagnostics.REPLAY_FORBIDDEN, event, control, "untracked-release");
        }
        if (!reserveEventSlot(event, control)) {
            return false;
        }
        registry.releaseKey(key);
        keySender.release(key);
        return true;
    }

    private boolean handleMouseButton(InputEvent event, PlayerControl control) {
        int button = event.mouseButton();
        if (button != 0 && button != 1) {
            return reject(InputBridgeDiagnostics.UNSUPPORTED, event, control, "mouse-button");
        }
        int action = event.keyCode();
        if (action == 0 || action == Integer.MIN_VALUE) {
            return reject(InputBridgeDiagnostics.UNSUPPORTED, event, control, "missing-button-action");
        }
        if (action > 0) {
            if (registry.hasButton(button)) {
                return true;
            }
            if (!reserveEventSlot(event, control)) {
                return false;
            }
            mouseSender.press(button);
            registry.pressButton(button);
            return true;
        }
        if (!registry.hasButton(button)) {
            return reject(InputBridgeDiagnostics.REPLAY_FORBIDDEN, event, control, "untracked-release");
        }
        if (!reserveEventSlot(event, control)) {
            return false;
        }
        registry.releaseButton(button);
        mouseSender.release(button);
        return true;
    }

    private boolean handleLook(InputEvent event, PlayerControl control) {
        if (!reserveEventSlot(event, control)) {
            return false;
        }
        lookSender.apply(event.cursorX(), event.cursorY());
        return true;
    }

    private boolean reserveEventSlot(InputEvent event, PlayerControl control) {
        if (eventsThisTick >= config.maxEventsPerTick()) {
            diagnostics.recordError(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, event.tick(), event.kind(),
                    event.owner(), leaseId(control), revision(control), "event-limit");
            releaseAll("event-limit");
            return false;
        }
        eventsThisTick++;
        return true;
    }

    private boolean reject(String code, InputEvent event, PlayerControl control, String reason) {
        diagnostics.recordError(code, event.tick(), event.kind(), event.owner(), leaseId(control), revision(control),
                reason);
        // Invalid, forbidden or stale attempts never leave previously accepted synthetic state alive.
        releaseAll(InputBridgeDiagnostics.UNSUPPORTED.equals(code) ? "rejected" : "guard");
        return false;
    }

    /** Called every tick by the service: refreshes event window and runs the same fail-closed guard. */
    public GuardVerdict onTick(long tick, PlayerControl control) {
        if (tick > currentTick) {
            currentTick = tick;
            eventsThisTick = 0;
        }
        GuardVerdict verdict = guard.check(tick, control);
        if (!verdict.allowed()) {
            releaseAll("guard");
            return verdict;
        }
        Long lease = leaseId(control);
        if (withheldLeaseId != null) {
            if (withheldLeaseId.equals(lease)) {
                diagnostics.recordError(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, Math.max(0L, tick), null, null,
                        lease, revision(control), "recheck-required");
                releaseAll("guard");
                return GuardVerdict.deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT);
            }
            withheldLeaseId = null;
        }
        activeLeaseId = lease;
        return verdict;
    }

    @Override
    public void releaseAll(String reason) {
        String safeReason = InputBridgeDiagnostics.sanitize(reason);
        lastReleaseReason = safeReason;
        if ((safeReason.equals("guard") || safeReason.equals("owner-change") || safeReason.equals("player_takeover")
                || safeReason.equals("gui-takeover") || safeReason.equals("event-limit"))
                && activeLeaseId != null) {
            withheldLeaseId = activeLeaseId;
        }
        if (registry.isEmpty()) {
            return;
        }
        List<Integer> keys = registry.drainKeys();
        List<Integer> buttons = registry.drainButtons();
        boolean failed = false;
        for (int key : keys) {
            try {
                keySender.release(key);
            } catch (RuntimeException sinkFailure) {
                failed = true;
            }
        }
        for (int button : buttons) {
            try {
                mouseSender.release(button);
            } catch (RuntimeException sinkFailure) {
                failed = true;
            }
        }
        if (failed) {
            diagnostics.recordError(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, Math.max(0L, currentTick), null, null,
                    null, 0L, "release-sink-failed");
        }
        diagnostics.recordReleased(Math.max(0L, currentTick), safeReason);
    }

    public InputGuard guard() {
        return guard;
    }

    public InputBridgeDiagnostics diagnostics() {
        return diagnostics;
    }

    public PressedInputRegistry registry() {
        return registry;
    }

    public Set<Integer> pressedKeys() {
        return registry.pressedKeys();
    }

    public Set<Integer> pressedButtons() {
        return registry.pressedButtons();
    }

    public long currentTick() {
        return currentTick;
    }

    public int eventsThisTick() {
        return eventsThisTick;
    }

    public String lastReleaseReason() {
        return lastReleaseReason;
    }

    /** Lease withheld after a yield/guard until P019 rechecks and grants a new lease. */
    public Long withheldLeaseId() {
        return withheldLeaseId;
    }

    private static Long leaseId(PlayerControl control) {
        try {
            ControlLease lease = control == null || control.state() == null ? null : control.state().lease();
            return lease == null ? null : lease.leaseId();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static long revision(PlayerControl control) {
        try {
            ControlLease lease = control == null || control.state() == null ? null : control.state().lease();
            return lease == null ? 0L : lease.worldRevision();
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }
}
