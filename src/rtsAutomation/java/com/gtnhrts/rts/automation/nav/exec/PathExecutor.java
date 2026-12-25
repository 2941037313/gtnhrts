package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import java.util.Objects;

/**
 * Tick-based neutral path execution engine. It maps P039 nodes to synthetic movement input and
 * verifies progress/final standing against injected P029 snapshots. It never reads/writes the
 * live Minecraft world directly, never opens windows/clicks and never calls PlayerControl recovery.
 */
public final class PathExecutor {
    private final NavigationRequest request;
    private final PathExecutionConfig config;
    private final PlayerControl control;
    private final WorldQuery world;
    private final PathExecutionDiagnostics diagnostics;
    private final MovementGuard guard;
    private final MoveController moveController;
    private final ProgressTracker progress = new ProgressTracker();
    private final StuckDetector stuckDetector;
    private final DeviationMonitor deviationMonitor = new DeviationMonitor();
    private final RerouteController rerouteController;
    private final StandingVerifier standingVerifier = new StandingVerifier();
    private final MoveInputPlanner inputPlanner = new MoveInputPlanner();
    private final int maxTicks;
    private Path activePath;
    private NavigationStatus status;
    private String diagnosticCode;
    private int targetIndex;
    private int usedTicks;
    private long internalTick;
    private WorldPos lastKnownFeet;

    public PathExecutor(NavigationRequest request, Path path, PathExecutionConfig config, PlayerControl control,
            WorldQuery world, InputOwnerSource ownerSource, SyntheticInputPort input, NavigationService planner,
            PathExecutionDiagnostics diagnostics) {
        this.request = Objects.requireNonNull(request, "request");
        this.config = Objects.requireNonNull(config, "config");
        this.control = Objects.requireNonNull(control, "control");
        this.world = Objects.requireNonNull(world, "world");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.guard = new MovementGuard(config, world, Objects.requireNonNull(ownerSource, "ownerSource"),
                diagnostics);
        this.moveController = new MoveController(config, Objects.requireNonNull(input, "input"));
        this.stuckDetector = new StuckDetector(config);
        this.rerouteController = new RerouteController(planner);
        long worldRevision = readRevision();
        String initialCode = null;
        String initialReason = null;
        Path source = path;
        if (path == null) {
            initialCode = PathExecutionDiagnostics.NO_PATH;
            initialReason = "missing-path";
            source = PathSnapshotFactory.synthetic(request, NavigationStatus.FAILED, initialCode);
        } else if (path.nodes().isEmpty()) {
            initialCode = PathExecutionDiagnostics.NO_PATH;
            initialReason = "empty-path";
        } else if (path.generation() != request.generation()) {
            initialCode = PathExecutionDiagnostics.STALE;
            initialReason = "generation-mismatch";
        } else if (path.worldRevision() != worldRevision) {
            initialCode = PathExecutionDiagnostics.STALE;
            initialReason = "world-revision-mismatch";
        } else if (!path.target().equals(request.target())) {
            initialCode = PathExecutionDiagnostics.STALE;
            initialReason = "target-mismatch";
        } else if (path.status() != NavigationStatus.PLANNED) {
            initialCode = PathExecutionDiagnostics.STALE;
            initialReason = "path-not-planned";
        } else if (!path.nodes().get(0).pos().equals(request.start())) {
            initialCode = PathExecutionDiagnostics.STALE;
            initialReason = "start-mismatch";
        } else {
            for (PathNode node : path.nodes()) {
                if (node.move() == MoveKind.FLY) {
                    initialCode = PathExecutionDiagnostics.UNSUPPORTED_FLIGHT;
                    initialReason = "flight-node";
                    break;
                }
                if (!request.policy().allowedMoves().contains(node.move())) {
                    initialCode = PathExecutionDiagnostics.UNSUPPORTED_FLIGHT;
                    initialReason = "move-not-allowed";
                    break;
                }
            }
        }
        this.maxTicks = config.maxExecutionTicks(source, request.policy());
        this.lastKnownFeet = request.start();
        if (initialCode == null) {
            this.activePath = PathSnapshotFactory.copy(path, NavigationStatus.PLANNED, null);
            this.status = NavigationStatus.PLANNED;
            this.diagnosticCode = null;
            this.targetIndex = path.nodes().size() > 1 ? 1 : 0;
            this.progress.enterNode(targetIndex, 0L, request.start());
        } else {
            Path failed = path == null ? source : PathSnapshotFactory.copy(path, NavigationStatus.FAILED, initialCode);
            this.activePath = failed;
            this.status = NavigationStatus.FAILED;
            this.diagnosticCode = initialCode;
            this.targetIndex = path == null || path.nodes().isEmpty() ? 0 : Math.min(1, path.nodes().size() - 1);
            diagnostics.recordError(initialCode, request.requestId(), request.generation(), Math.max(0L, worldRevision),
                    path == null || path.nodes().isEmpty() ? -1 : targetIndex, 0L, initialReason);
        }
    }

    public synchronized String requestId() {
        return request.requestId();
    }

    public synchronized NavigationStatus status() {
        return status;
    }

    public synchronized Path currentPath() {
        return activePath;
    }

    public synchronized int usedTicks() {
        return usedTicks;
    }

    public synchronized int targetIndex() {
        return targetIndex;
    }

    private boolean isTerminal() {
        return status != NavigationStatus.PLANNED && status != NavigationStatus.MOVING;
    }

    public synchronized void tick() {
        if (isTerminal()) {
            return;
        }
        WorldSnapshot latest;
        try {
            latest = world.snapshot(new ViewScope(request.start().dimension(), lastKnownFeet, 16));
        } catch (RuntimeException unavailable) {
            latest = null;
        }
        long tick = latest == null ? internalTick + 1 : Math.max(internalTick + 1, latest.tick());
        internalTick = tick;
        usedTicks++;
        long revision = readRevision();
        MovementGuard.Verdict guardVerdict = guard.check(request, control, tick, targetIndex, revision);
        if (!guardVerdict.allowed()) {
            moveController.releaseAll("guard");
            status = NavigationStatus.YIELDED;
            diagnosticCode = guardVerdict.code();
            activePath = PathSnapshotFactory.copy(activePath, status, diagnosticCode);
            return;
        }
        if (usedTicks > maxTicks) {
            fail(PathExecutionDiagnostics.STUCK, "budget-exhausted", tick, revision, targetIndex);
            return;
        }
        if (latest == null || latest.revision() != revision || !trusted(latest)) {
            fail(PathExecutionDiagnostics.STALE, "stale-snapshot", tick, revision, targetIndex);
            return;
        }
        int dimension = request.start().dimension();
        WorldPos feet = latest.player().feet();
        if (latest.dimension() != dimension || feet.dimension() != dimension
                || request.target().pos().dimension() != dimension) {
            fail(PathExecutionDiagnostics.STALE, "dimension-mismatch", tick, revision, targetIndex);
            return;
        }
        lastKnownFeet = feet;
        if (latest.revision() != activePath.worldRevision()) {
            attemptReroute(latest, tick, revision, feet);
            return;
        }
        BlockView targetBlock = findBlock(latest, request.target().pos());
        if (targetBlock == null || !targetBlock.loaded()) {
            fail(PathExecutionDiagnostics.NO_STANDING, "target-missing", tick, revision, targetIndex);
            return;
        }
        if (activePath.nodes().isEmpty()) {
            fail(PathExecutionDiagnostics.NO_PATH, "empty-path", tick, revision, targetIndex);
            return;
        }
        if (targetIndex >= activePath.nodes().size()) {
            targetIndex = activePath.nodes().size() - 1;
        }
        PathNode targetNode = activePath.nodes().get(targetIndex);
        if (MoveInputPlanner.atNode(feet, targetNode.pos(), config)) {
            while (targetIndex < activePath.nodes().size() - 1
                    && MoveInputPlanner.atNode(feet, activePath.nodes().get(targetIndex).pos(), config)) {
                targetIndex++;
                progress.enterNode(targetIndex, tick, feet);
                moveController.releaseAll("node-reached");
            }
            if (targetIndex == activePath.nodes().size() - 1
                    && MoveInputPlanner.atNode(feet, activePath.nodes().get(targetIndex).pos(), config)) {
                StandingVerifier.Verdict verdict = standingVerifier.verify(latest, request, activePath, config);
                if (verdict.verified()) {
                    moveController.releaseAll("at-standing");
                    status = NavigationStatus.AT_STANDING;
                    diagnosticCode = null;
                    activePath = PathSnapshotFactory.copy(activePath, status, null);
                } else {
                    fail(verdict.code(), verdict.reason(), tick, revision, targetIndex);
                }
                return;
            }
            status = NavigationStatus.MOVING;
            diagnosticCode = null;
            activePath = PathSnapshotFactory.copy(activePath, status, null);
            return;
        }
        progress.observe(tick, feet);
        MovementPolicy policy = request.policy();
        if (deviationMonitor.exceeded(policy, feet, targetNode.pos())) {
            attemptReroute(latest, tick, revision, feet);
            return;
        }
        if (stuckDetector.isStuck(targetNode, policy, progress, tick)) {
            attemptReroute(latest, tick, revision, feet);
            return;
        }
        MoveInputPlanner.MoveIntent intent = inputPlanner.plan(targetNode, feet, latest.player().facing(), config);
        if (!moveController.apply(intent, tick, control)) {
            moveController.releaseAll("guard");
            status = NavigationStatus.YIELDED;
            diagnosticCode = PathExecutionDiagnostics.OWNERSHIP_CONFLICT;
            activePath = PathSnapshotFactory.copy(activePath, status, diagnosticCode);
            diagnostics.recordError(diagnosticCode, request.requestId(), request.generation(), revision, targetIndex,
                    tick, "input-rejected");
            return;
        }
        status = NavigationStatus.MOVING;
        diagnosticCode = null;
        activePath = PathSnapshotFactory.copy(activePath, status, null);
    }

    private void attemptReroute(WorldSnapshot latest, long tick, long revision, WorldPos feet) {
        moveController.releaseAll("reroute");
        RerouteController.Result result = rerouteController.reroute(request, activePath, latest, tick, targetIndex);
        if (!result.success()) {
            fail(result.code(), result.reason(), tick, revision, targetIndex);
            return;
        }
        Path next = result.path().orElseThrow();
        activePath = PathSnapshotFactory.copy(next, NavigationStatus.MOVING, null);
        status = NavigationStatus.MOVING;
        diagnosticCode = null;
        targetIndex = next.nodes().size() > 1 ? 1 : 0;
        progress.enterNode(targetIndex, tick, feet);
    }

    private void fail(String code, String reason, long tick, long revision, int nodeIndex) {
        moveController.releaseAll("failed");
        status = NavigationStatus.FAILED;
        diagnosticCode = code;
        activePath = PathSnapshotFactory.copy(activePath, status, code);
        diagnostics.recordError(code, request.requestId(), request.generation(), Math.max(0L, revision), nodeIndex,
                tick, reason);
    }

    public synchronized void cancel() {
        if (isTerminal()) {
            return;
        }
        moveController.releaseAll("cancelled");
        status = NavigationStatus.CANCELLED;
        diagnosticCode = PathExecutionDiagnostics.CANCELLED;
        activePath = PathSnapshotFactory.copy(activePath, status, diagnosticCode);
        diagnostics.recordError(diagnosticCode, request.requestId(), request.generation(),
                activePath.worldRevision(), targetIndex, internalTick, "cancelled-by-caller");
    }

    private long readRevision() {
        try {
            return world.revision();
        } catch (RuntimeException unavailable) {
            return -1L;
        }
    }

    private static boolean trusted(WorldSnapshot snapshot) {
        Confidence confidence = snapshot.observation().confidence();
        return confidence == Confidence.OBSERVED || confidence == Confidence.CONFIRMED;
    }

    private static BlockView findBlock(WorldSnapshot snapshot, WorldPos target) {
        for (BlockView block : snapshot.blocks()) {
            if (block != null && block.pos().equals(target.pos())) {
                return block;
            }
        }
        return null;
    }
}
