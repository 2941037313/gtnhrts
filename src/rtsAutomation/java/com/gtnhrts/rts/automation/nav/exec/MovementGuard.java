package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.InputRouteView;
import java.util.Objects;

/**
 * Read-only per-tick guard: main thread -> control AUTO/canAutoRun -> lease -> same world revision
 * -> fresh InputOwner WORLD. Failures yield (011/014/017), never mutate PlayerControl.
 */
public final class MovementGuard {
    public record Verdict(boolean allowed, String code, String reason) {
        public static Verdict allow() {
            return new Verdict(true, null, null);
        }
    }

    private final PathExecutionConfig config;
    private final WorldQuery world;
    private final InputOwnerSource ownerSource;
    private final PathExecutionDiagnostics diagnostics;

    public MovementGuard(PathExecutionConfig config, WorldQuery world, InputOwnerSource ownerSource,
            PathExecutionDiagnostics diagnostics) {
        this.config = Objects.requireNonNull(config, "config");
        this.world = Objects.requireNonNull(world, "world");
        this.ownerSource = Objects.requireNonNull(ownerSource, "ownerSource");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public Verdict check(NavigationRequest request, PlayerControl control, long tick, int nodeIndex, long revision) {
        boolean onMain;
        try {
            onMain = config.mainThreadCheck().getAsBoolean();
        } catch (RuntimeException failed) {
            onMain = false;
        }
        if (!onMain) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "non-main-thread", request, tick, nodeIndex,
                    revision);
        }
        if (control == null) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "control-null", request, tick, nodeIndex,
                    revision);
        }
        PlayerControlState state;
        ControlOwner owner;
        boolean canAuto;
        try {
            state = control.state();
            owner = control.owner();
            canAuto = control.canAutoRun();
        } catch (RuntimeException unavailable) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "control-unavailable", request, tick, nodeIndex,
                    revision);
        }
        if (state == null) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "state-null", request, tick, nodeIndex, revision);
        }
        if (owner == ControlOwner.STOPPED || state.reason() == PlayerControl.Reason.EMERGENCY_STOP
                || state.reason() == PlayerControl.Reason.SESSION_LOST
                || state.reason() == PlayerControl.Reason.WORLD_EXIT) {
            return deny(PathExecutionDiagnostics.CANCELLED, "stopped-or-cancelled", request, tick, nodeIndex,
                    revision);
        }
        if (owner != ControlOwner.AUTO || !canAuto) {
            return deny(PathExecutionDiagnostics.YIELDED, "not-auto", request, tick, nodeIndex, revision);
        }
        ControlLease lease = state.lease();
        if (lease == null) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "lease-missing", request, tick, nodeIndex,
                    revision);
        }
        long current;
        try {
            current = world.revision();
        } catch (RuntimeException unavailable) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "world-revision-unavailable", request, tick,
                    nodeIndex, revision);
        }
        if (lease.worldRevision() != current) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "revision-changed", request, tick, nodeIndex,
                    lease.worldRevision());
        }
        InputRouteView route;
        try {
            route = ownerSource.current();
        } catch (RuntimeException unavailable) {
            route = null;
        }
        if (route == null || !route.available() || route.owner() == null) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "owner-missing", request, tick, nodeIndex,
                    current);
        }
        if (route.owner() != InputOwner.WORLD) {
            return deny(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, "owner-not-world", request, tick, nodeIndex,
                    current);
        }
        return Verdict.allow();
    }

    private Verdict deny(String code, String reason, NavigationRequest request, long tick, int nodeIndex,
            long revision) {
        diagnostics.recordError(code, request.requestId(), request.generation(), revision, nodeIndex, tick, reason);
        return new Verdict(false, code, reason);
    }
}
