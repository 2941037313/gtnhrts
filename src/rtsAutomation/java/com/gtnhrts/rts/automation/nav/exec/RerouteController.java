package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Objects;
import java.util.Optional;

/** Calls the injected P039 NavigationService.plan only; bounds retries by policy maxRecalculations. */
public final class RerouteController {
    public record Result(Optional<Path> path, String code, String reason, int attemptsUsed) {
        public boolean success() {
            return path.isPresent();
        }
    }

    private final NavigationService planner;
    private int attemptsUsed;

    public RerouteController(NavigationService planner) {
        this.planner = planner;
    }

    public int attemptsUsed() {
        return attemptsUsed;
    }

    public Result reroute(NavigationRequest original, Path current, WorldSnapshot latest, long tick, int nodeIndex) {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(latest, "latest");
        int max = original.policy().maxRecalculations();
        if (planner == null) {
            return failed(PathExecutionDiagnostics.STUCK, "reroute-unavailable", original, current, latest, tick,
                    nodeIndex);
        }
        if (attemptsUsed >= max) {
            return failed(PathExecutionDiagnostics.STUCK, "recalc-exhausted", original, current, latest, tick,
                    nodeIndex);
        }
        attemptsUsed++;
        try {
            WorldPos currentFeet = latest.player().feet();
            WorldPos start = new WorldPos(original.start().dimension(), currentFeet.pos());
            NavigationRequest request = new NavigationRequest(original.requestId(), original.generation(), latest,
                    start, original.target(), original.policy());
            Path next = planner.plan(request);
            if (next == null || next.status() != NavigationStatus.PLANNED || next.nodes().isEmpty()) {
                String code = next != null && next.diagnosticCode() != null ? next.diagnosticCode()
                        : PathExecutionDiagnostics.STUCK;
                if (!isSupportedCode(code)) {
                    code = PathExecutionDiagnostics.STUCK;
                }
                String reason = code.equals(PathExecutionDiagnostics.NO_PATH)
                        || code.equals(PathExecutionDiagnostics.NO_STANDING) ? "no-path" : "reroute-plan-failed";
                return failed(code, reason, original, current, latest, tick, nodeIndex);
            }
            if (next.generation() != original.generation() || !next.target().equals(original.target())
                    || next.worldRevision() != latest.revision()) {
                return failed(PathExecutionDiagnostics.STALE, "stale-reroute-result", original, current, latest, tick,
                        nodeIndex);
            }
            return new Result(Optional.of(next), null, null, attemptsUsed);
        } catch (RuntimeException unavailable) {
            return failed(PathExecutionDiagnostics.STUCK, "reroute-plan-failed", original, current, latest, tick,
                    nodeIndex);
        }
    }

    private static boolean isSupportedCode(String code) {
        return switch (code) {
            case PathExecutionDiagnostics.NO_STANDING, PathExecutionDiagnostics.STANDING_UNVERIFIED,
                    PathExecutionDiagnostics.STALE, PathExecutionDiagnostics.NO_PATH, PathExecutionDiagnostics.STUCK,
                    PathExecutionDiagnostics.UNSUPPORTED_FLIGHT -> true;
            default -> false;
        };
    }

    private Result failed(String code, String reason, NavigationRequest original, Path current,
            WorldSnapshot latest, long tick, int nodeIndex) {
        return new Result(Optional.empty(), code, reason, attemptsUsed);
    }
}
