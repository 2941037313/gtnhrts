package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.Objects;

/**
 * Fail-closed guard order: main thread -> control -> canAutoRun -> lease -> world revision ->
 * fresh owner-at-WORLD. It only reads injected ports and records de-duplicated diagnostics.
 */
public final class InputGuard {
    private final InputBridgeConfig config;
    private final WorldQuery world;
    private final InputOwnerSource ownerSource;
    private final InputBridgeDiagnostics diagnostics;

    public InputGuard(InputBridgeConfig config, WorldQuery world, InputOwnerSource ownerSource,
            InputBridgeDiagnostics diagnostics) {
        this.config = Objects.requireNonNull(config, "config");
        this.world = Objects.requireNonNull(world, "world");
        this.ownerSource = Objects.requireNonNull(ownerSource, "ownerSource");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public GuardVerdict check(InputEvent event, PlayerControl control) {
        return check(event == null ? 0L : event.tick(), event == null ? null : event.kind(),
                event == null ? null : event.owner(), control);
    }

    public GuardVerdict check(long tick, PlayerControl control) {
        return check(tick, null, null, control);
    }

    private GuardVerdict check(long tick, InputKind kind, InputOwner eventOwner, PlayerControl control) {
        long safeTick = Math.max(0L, tick);
        boolean onMain;
        try {
            onMain = config.mainThreadCheck().getAsBoolean();
        } catch (RuntimeException failed) {
            onMain = false;
        }
        if (!onMain) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, null, 0L,
                    "non-main-thread");
        }
        if (control == null) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, null, 0L,
                    "control-null");
        }
        PlayerControlState state;
        ControlOwner owner;
        boolean canAuto;
        try {
            state = control.state();
            owner = control.owner();
            canAuto = control.canAutoRun();
        } catch (RuntimeException failed) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, null, 0L,
                    "control-unavailable");
        }
        if (state == null) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, null, 0L,
                    "state-null");
        }
        ControlLease lease = state.lease();
        long revision = lease == null ? 0L : lease.worldRevision();
        if (owner == ControlOwner.STOPPED || state.reason() == PlayerControl.Reason.EMERGENCY_STOP
                || state.reason() == PlayerControl.Reason.SESSION_LOST
                || state.reason() == PlayerControl.Reason.WORLD_EXIT) {
            return deny(InputBridgeDiagnostics.CANCELLED, safeTick, kind, eventOwner, lease == null ? null : lease.leaseId(),
                    revision, "stopped-or-cancelled");
        }
        if (owner != ControlOwner.AUTO || !canAuto) {
            return deny(InputBridgeDiagnostics.YIELDED, safeTick, kind, eventOwner, lease == null ? null : lease.leaseId(),
                    revision, owner == null ? "owner-null" : owner.name().toLowerCase(java.util.Locale.ROOT));
        }
        if (lease == null) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, null, 0L,
                    "lease-missing");
        }
        long worldRevision;
        try {
            worldRevision = world.revision();
        } catch (RuntimeException failed) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, lease.leaseId(),
                    lease.worldRevision(), "world-revision-unavailable");
        }
        if (lease.worldRevision() != worldRevision) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, lease.leaseId(),
                    lease.worldRevision(), "revision-changed");
        }
        InputRouteView view;
        try {
            view = ownerSource.current();
        } catch (RuntimeException failed) {
            view = null;
        }
        if (view == null || !view.available() || view.owner() == null) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, eventOwner, lease.leaseId(),
                    worldRevision, "owner-missing");
        }
        if (view.owner() != InputOwner.WORLD) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, view.owner(), lease.leaseId(),
                    worldRevision, "owner-not-world");
        }
        if (!view.freshFor(safeTick, config.maxOwnerAgeTicks())) {
            return deny(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, safeTick, kind, view.owner(), lease.leaseId(),
                    worldRevision, "owner-stale");
        }
        return GuardVerdict.allow();
    }

    private GuardVerdict deny(String code, long tick, InputKind kind, InputOwner owner, Long leaseId,
            long revision, String reason) {
        diagnostics.recordError(code, tick, kind, owner, leaseId, revision, reason);
        return GuardVerdict.deny(code);
    }
}
