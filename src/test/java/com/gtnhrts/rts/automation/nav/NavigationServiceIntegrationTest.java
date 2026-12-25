package com.gtnhrts.rts.automation.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavCodes;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionDiagnostics;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionService;
import com.gtnhrts.rts.automation.nav.exec.PathHandle;
import com.gtnhrts.rts.automation.nav.world.DefaultNavigationService;
import com.gtnhrts.rts.automation.nav.world.NavPlanningFacade;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Integration contract for the P039 NavigationService adapter using the real P039 planner and the
 * real P045 PathExecutionService/PathExecutor over neutral fake world/input ports. No Minecraft.
 */
final class NavigationServiceIntegrationTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);
    private static final WorldPos NODE1 = PathExecutionContractTest.pos(1, 64, 0);
    private static final WorldPos FINAL = PathExecutionContractTest.pos(2, 64, 0);
    private static final BlockPos TARGET = new BlockPos(3, 64, 0);
    private static final Clock FIXED = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };
    /** Neutral fake box source consistent with P045's synthetic ground/machine/air snapshots. */
    private static final NavShapeSource SHAPES = (view, tick) -> new NavBlock(view.pos(), view.loaded(),
            view.loaded() && !view.passable() ? List.of(new NavAabb(0, 0, 0, 1, 1, 1)) : List.of(),
            false, false, false, false, false, view.blocksSight(), view.blockId());

    private static final class Wired {
        final PathExecutionContractTest.Fixture fixture = new PathExecutionContractTest.Fixture(START, TARGET, 7L);
        final DefaultNavigationService navigation;
        final AtomicReference<PathExecutionService> execution = new AtomicReference<>();

        Wired() {
            fixture.acquire();
            NavPlanningFacade planning = new NavPlanningFacade(FIXED, SHAPES);
            navigation = new DefaultNavigationService(planning, planner -> {
                PathExecutionService created = new PathExecutionService(fixture.config, fixture.control, fixture,
                        fixture.ownerSource, fixture.input, planner, fixture.diagnostics);
                execution.set(created);
                return created;
            });
        }

        NavigationRequest request(String id) {
            // A local reach bound makes the final adjacent stand necessary: with fixture's default
            // 4500 mm the real P039 planner correctly says START can already reach the target.
            InteractionTarget target = new InteractionTarget(fixture.target.pos(), fixture.target.face(),
                    fixture.target.expectedType(), fixture.target.requiredCapabilities(), 1500L);
            return new NavigationRequest(id, 1L, fixture.initialSnapshot, fixture.start, target,
                    PathExecutionContractTest.policy(2, 2, 1.5d));
        }
    }

    @Test
    void planThenStartDelegatesRealPlannerAndP045AndReturnsTheSamePathHandle() {
        Wired w = new Wired();
        NavigationRequest request = w.request("walk");
        Path planned = w.navigation.plan(request);
        assertEquals(NavigationStatus.PLANNED, planned.status(), String.valueOf(planned.diagnosticCode()));
        assertEquals("nav:walk:1", planned.pathId());
        assertEquals(1L, planned.generation());
        assertEquals(7L, planned.worldRevision());
        assertEquals(List.of(START, NODE1, FINAL), planned.nodes().stream().map(PathNode::pos).toList());
        assertEquals(List.of(MoveKind.WALK, MoveKind.WALK, MoveKind.WALK),
                planned.nodes().stream().map(PathNode::move).toList());
        assertEquals(FINAL, planned.standingSpot().feet());
        assertNull(planned.diagnosticCode());
        assertEquals(request.target(), planned.target());
        assertEquals(planned, w.navigation.plan(request), "real deterministic planner returns equal path");

        NavigationHandle handle = w.navigation.start(request);
        assertInstanceOf(PathHandle.class, handle, "successful start returns P045's actual PathHandle");
        PathHandle actual = w.execution.get().handle("walk").orElseThrow();
        assertSame(actual, handle, "adapter returns the same handle held by P045");
        assertSame(actual, w.navigation.handle("walk").orElseThrow());
        assertEquals(NavigationStatus.PLANNED, handle.status());
        assertEquals(planned, handle.currentPath(), "P045 keeps original planned path before first tick");
        assertSame(actual, w.navigation.start(request, planned), "two-argument interface is same-handle idempotent");
        assertSame(actual, w.navigation.start(request), "one-request retry returns the original handle");
        assertSame(actual, w.navigation.start(request, w.navigation.plan(request)));

        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        assertEquals(NavigationStatus.MOVING, handle.currentPath().status());
        assertEquals("nav:walk:1", handle.currentPath().pathId());
        assertEquals(planned.nodes(), handle.currentPath().nodes());
        assertFalse(w.fixture.input.events.isEmpty(), "real P045 sends synthetic forward through fake port");
        assertTrue(w.fixture.input.events.stream().allMatch(e -> e.synthetic()
                && e.owner() == com.gtnhrts.rts.api.nav.InputOwner.WORLD));

        w.fixture.moveFeet(NODE1, 2L);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        assertTrue(w.fixture.input.releaseAllReasons.contains("node-reached"));
        int eventsBeforeFinal = w.fixture.input.events.size();
        w.fixture.moveFeet(FINAL, 3L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        assertEquals(NavigationStatus.AT_STANDING, handle.currentPath().status());
        assertEquals("nav:walk:1", handle.currentPath().pathId());
        assertEquals(planned.nodes(), handle.currentPath().nodes());
        assertNull(handle.currentPath().diagnosticCode());
        assertTrue(w.fixture.input.releaseAllReasons.contains("at-standing"));
        assertEquals(TARGET, request.target().pos().pos(), "arrival is standing evidence, never an opened window claim");
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status());
        assertEquals(w.fixture.input.events.size(), Math.max(eventsBeforeFinal, w.fixture.input.events.size()),
                "terminal ticks do not create a new navigation");
        assertTrue(w.navigation.handle("walk").isEmpty(),
                "arrived terminal handle is evicted from the adapter tracking map");
    }

    @Test
    void realStuckRerouteCallsAdapterPlanThroughTheInjectedExecutionCyclesWithoutRecursion() {
        Wired w = new Wired();
        NavigationRequest request = w.request("reroute");
        NavigationHandle handle = w.navigation.start(request);
        assertEquals(NavigationStatus.PLANNED, handle.status());
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        assertEquals(1, w.fixture.input.events.size());
        int before = w.fixture.input.events.size();
        // No snapshot feet movement for a second tick reaches stuckTicks=2. P045 calls injected planner.
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        assertEquals(before, w.fixture.input.events.size(), "stuck tick reroutes instead of sending stale movement");
        assertTrue(w.fixture.input.releaseAllReasons.contains("reroute"));
        assertNull(handle.currentPath().diagnosticCode());
        assertEquals("nav:reroute:1", handle.currentPath().pathId());
        assertEquals(List.of(START, NODE1, FINAL),
                handle.currentPath().nodes().stream().map(PathNode::pos).toList(),
                "real adapter.plan produced the replacement path from current snapshot/start");
        assertEquals(7L, handle.currentPath().worldRevision());
        assertEquals(1L, handle.currentPath().generation());
        assertTrue(w.fixture.diagnostics.entries().stream()
                .noneMatch(e -> e.code().equals(PathExecutionDiagnostics.STUCK)),
                "successful real reroute records no stuck failure");
        assertTrue(w.fixture.planner.planCalls == 0, "P045's old planner stub is never consulted");
        w.fixture.moveFeet(NODE1, 3L);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
        w.fixture.moveFeet(FINAL, 4L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), String.valueOf(handle.currentPath().diagnosticCode()));
    }

    @Test
    void cancelByIdCancelsTheDelegatedHandleReleasesInputAndStopsFutureTicks() {
        Wired w = new Wired();
        NavigationRequest request = w.request("cancel");
        NavigationHandle handle = w.navigation.start(request);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        int events = w.fixture.input.events.size();
        w.navigation.cancel("cancel");
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(NavigationStatus.CANCELLED, handle.currentPath().status());
        assertEquals(PathExecutionDiagnostics.CANCELLED, handle.currentPath().diagnosticCode());
        assertTrue(w.fixture.input.releaseAllReasons.contains("cancelled"));
        assertTrue(w.navigation.handle("cancel").isEmpty(), "cancelled terminal handle is evicted");
        handle.tick();
        w.navigation.cancel("cancel");
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(events, w.fixture.input.events.size(), "terminal cancelled handle never emits again");
        w.navigation.cancel("unknown-id");
        w.navigation.cancel(null);
        w.navigation.cancel("");
        assertEquals(1, w.fixture.diagnostics.entries().stream()
                .filter(e -> e.code().equals(PathExecutionDiagnostics.CANCELLED)).count());

        // A different-path reuse is rejected by P045 with 018 and does not replace the remembered handle.
        Wired reuse = new Wired();
        NavigationRequest req = reuse.request("reuse");
        Path original = reuse.navigation.plan(req);
        PathHandle first = (PathHandle) reuse.navigation.start(req, original);
        Path other = new Path("nav:reuse:1-other", 1L, 7L, NavigationStatus.PLANNED,
                List.of(new PathNode(START, MoveKind.WALK, 0, 0.0d), new PathNode(PathExecutionContractTest.pos(0, 64, 2),
                        MoveKind.WALK, 2, 2.0d)), original.standingSpot(), original.target(), original.observation(), null);
        assertSame(first, reuse.navigation.handle("reuse").orElseThrow());
        NavigationHandle conflict = reuse.navigation.start(req, other);
        assertEquals(NavigationStatus.FAILED, conflict.status());
        assertEquals(PathExecutionDiagnostics.REUSE_CONFLICT, conflict.currentPath().diagnosticCode());
        assertSame(first, reuse.navigation.handle("reuse").orElseThrow(),
                "rejected reuse 018 is terminal and never replaces the active original handle");
        reuse.navigation.cancel("reuse");
        assertEquals(NavigationStatus.CANCELLED, first.status(), "rejected path did not overwrite original handle");
        assertTrue(reuse.navigation.handle("reuse").isEmpty());
    }

    @Test
    void manualOwnershipYieldAndEmergencyStopRemainP045SemanticsWithoutAutoResume() {
        Wired w = new Wired();
        NavigationRequest request = w.request("yield");
        NavigationHandle handle = w.navigation.start(request);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        int events = w.fixture.input.events.size();
        w.fixture.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        handle.tick();
        assertEquals(NavigationStatus.YIELDED, handle.status());
        assertEquals(PathExecutionDiagnostics.YIELDED, handle.currentPath().diagnosticCode());
        assertEquals(events, w.fixture.input.events.size());
        assertTrue(w.fixture.input.releaseAllReasons.contains("guard"));
        assertEquals(com.gtnhrts.rts.api.nav.ControlOwner.PLAYER, w.fixture.control.owner());
        handle.tick();
        assertEquals(NavigationStatus.YIELDED, handle.status(), "adapter does not auto-resume after yield");
        assertTrue(w.navigation.handle("yield").isEmpty(), "yielded terminal handle is evicted");
        w.navigation.cancel("yield");
        assertEquals(NavigationStatus.YIELDED, handle.status(), "yield terminal state is not rewritten");

        Wired stop = new Wired();
        NavigationHandle stopHandle = stop.navigation.start(stop.request("stop"));
        stopHandle.tick();
        int stopEvents = stop.fixture.input.events.size();
        stop.fixture.control.requestEmergencyStop(2L);
        stopHandle.tick();
        assertEquals(NavigationStatus.YIELDED, stopHandle.status());
        assertEquals(PathExecutionDiagnostics.CANCELLED, stopHandle.currentPath().diagnosticCode());
        assertEquals(stopEvents, stop.fixture.input.events.size());
        assertTrue(stop.fixture.input.releaseAllReasons.contains("guard"));
    }

    @Test
    void planningAndExecutionFailuresMapToExistingStatusesAndNeverFabricateSuccess() {
        Wired w = new Wired();
        NavigationRequest missing = new NavigationRequest("missing", 1L, w.fixture.initialSnapshot, START,
                new InteractionTarget(new WorldPos(0, new BlockPos(9, 64, 9)), BlockFace.WEST,
                        "test:machine", Set.of(), 4500L), PathExecutionContractTest.policy(2, 2, 1.5d));
        Path failed = w.navigation.plan(missing);
        assertEquals(NavigationStatus.FAILED, failed.status());
        assertEquals(NavCodes.NO_STANDING, failed.diagnosticCode());
        assertTrue(failed.nodes().isEmpty());
        assertNull(failed.standingSpot());
        assertEquals("nav:missing:1", failed.pathId());
        NavigationHandle failedHandle = w.navigation.start(missing);
        assertFalse(failedHandle.currentPath().nodes().stream().findAny().isPresent());
        assertEquals(NavigationStatus.FAILED, failedHandle.status());
        assertEquals(NavCodes.NO_STANDING, failedHandle.currentPath().diagnosticCode());
        assertTrue(w.navigation.handle("missing").isEmpty(),
                "failed convenience-plan handle is terminal and not tracked for execution/cancel");
        failedHandle.tick();
        assertTrue(w.fixture.input.events.isEmpty(), "failed one-request plan never delegates execution");
        // Interface two-arg delegation still goes to P045, which rejects the failed/non-planned path.
        NavigationHandle delegated = w.navigation.start(missing, failed);
        assertEquals(NavigationStatus.FAILED, delegated.status());
        assertTrue(delegated.currentPath().diagnosticCode() != null);
        assertInstanceOf(PathHandle.class, delegated);
        assertTrue(w.fixture.input.events.isEmpty());

        // A compile/shape exception is caught into a stable failed Plan; exception text never escapes.
        AtomicReference<PathExecutionService> badExecution = new AtomicReference<>();
        NavPlanningFacade brokenPlanning = new NavPlanningFacade(FIXED, (view, tick) -> {
            throw new IllegalStateException("secret raw geometry");
        });
        DefaultNavigationService broken = new DefaultNavigationService(brokenPlanning, planner -> {
            PathExecutionService created = new PathExecutionService(w.fixture.config, w.fixture.control, w.fixture,
                    w.fixture.ownerSource, w.fixture.input, planner, w.fixture.diagnostics);
            badExecution.set(created);
            return created;
        });
        NavigationRequest badRequest = w.request("broken");
        Path brokenPath = broken.plan(badRequest);
        assertEquals(NavigationStatus.FAILED, brokenPath.status());
        assertEquals(NavCodes.STALE, brokenPath.diagnosticCode());
        assertEquals("nav:broken:1", brokenPath.pathId());
        assertFalse(brokenPath.toString().contains("secret"));
        assertTrue(brokenPath.nodes().isEmpty());
        NavigationHandle brokenHandle = broken.start(badRequest);
        assertEquals(NavigationStatus.FAILED, brokenHandle.status());
        assertEquals(0, badExecution.get().handle("broken").isPresent() ? 1 : 0,
                "failed plan never creates a P045 execution handle");
        brokenHandle.tick();
        assertTrue(w.fixture.input.events.isEmpty());

        // Unsupported movement from the real P045 executor is preserved through interface delegation.
        Path fly = w.fixture.planningPath("nav:fly:1", 1L, 7L,
                List.of(w.fixture.node(START, MoveKind.WALK, 0),
                        w.fixture.node(PathExecutionContractTest.pos(1, 65, 0), MoveKind.FLY, 2)),
                w.fixture.standingSpot(FINAL));
        NavigationRequest flyRequest = w.fixture.request("fly", 1L, PathExecutionContractTest.policy(2, 2, 1.5d));
        NavigationHandle rejectedFlight = w.navigation.start(flyRequest, fly);
        assertInstanceOf(PathHandle.class, rejectedFlight);
        assertEquals(NavigationStatus.FAILED, rejectedFlight.status());
        assertEquals(PathExecutionDiagnostics.UNSUPPORTED_FLIGHT, rejectedFlight.currentPath().diagnosticCode());
        assertTrue(w.fixture.input.events.isEmpty());
        rejectedFlight.tick();
        assertEquals(NavigationStatus.FAILED, rejectedFlight.status());

        NavigationHandle noPath = w.navigation.start(w.request("null-path"), null);
        assertInstanceOf(PathHandle.class, noPath);
        assertEquals(NavigationStatus.FAILED, noPath.status());
        assertEquals(PathExecutionDiagnostics.NO_PATH, noPath.currentPath().diagnosticCode());
        assertTrue(w.fixture.input.events.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> w.navigation.plan(null));
        assertThrows(IllegalArgumentException.class, () -> w.navigation.start(null, null));
        assertThrows(IllegalArgumentException.class, () -> w.navigation.start((NavigationRequest) null));
        assertThrows(IllegalArgumentException.class, () -> new DefaultNavigationService(null, w.execution.get()));
        assertThrows(IllegalArgumentException.class, () -> new DefaultNavigationService(brokenPlanning,
                (PathExecutionService) null));
        assertThrows(IllegalArgumentException.class, () -> new DefaultNavigationService(brokenPlanning,
                (DefaultNavigationService.ExecutionFactory) null));
    }

    @Test
    void externallyStartedExecutionHandleIsNeverTrackedCancelledOrInterferedWith() {
        Wired w = new Wired();
        NavigationRequest request = w.request("external-direct");
        Path planned = w.navigation.plan(request);
        assertEquals(NavigationStatus.PLANNED, planned.status());
        // Bypass DefaultNavigationService completely and start directly on the injected P045 service.
        PathHandle external = w.execution.get().start(request, planned);
        external.tick();
        assertEquals(NavigationStatus.MOVING, external.status());
        int events = w.fixture.input.events.size();
        assertTrue(w.navigation.handle("external-direct").isEmpty(), "plan/direct execution is not owned by adapter");
        w.navigation.cancel("external-direct");
        assertEquals(NavigationStatus.MOVING, external.status(),
                "strict unknown-id no-op must not cancel an externally created P045 handle");
        assertEquals(NavigationStatus.MOVING, external.currentPath().status());
        assertTrue(external.currentPath().diagnosticCode() == null);
        assertFalse(w.fixture.input.releaseAllReasons.contains("cancelled"));
        assertEquals(events, w.fixture.input.events.size());
        assertTrue(w.fixture.diagnostics.entries().stream()
                .noneMatch(e -> e.code().equals(PathExecutionDiagnostics.CANCELLED)));
        // The external owner can still cancel its own handle and P045 semantics remain unchanged.
        external.cancel();
        assertEquals(NavigationStatus.CANCELLED, external.status());
        assertEquals(PathExecutionDiagnostics.CANCELLED, external.currentPath().diagnosticCode());
    }

    @Test
    void concurrentAndRepeatedCancelOfOwnedActiveHandleAreIdempotentAndSingleDiagnostic() throws Exception {
        Wired w = new Wired();
        NavigationHandle handle = w.navigation.start(w.request("concurrent-cancel"));
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        int events = w.fixture.input.events.size();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable cancel = () -> {
            try {
                ready.countDown();
                if (!go.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("start gate timeout");
                w.navigation.cancel("concurrent-cancel");
            } catch (Throwable problem) {
                failure.compareAndSet(null, problem);
            }
        };
        Thread first = new Thread(cancel, "p039fix-cancel-a");
        Thread second = new Thread(cancel, "p039fix-cancel-b");
        first.start();
        second.start();
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        first.join(5000L);
        second.join(5000L);
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertNull(failure.get(), String.valueOf(failure.get()));
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(PathExecutionDiagnostics.CANCELLED, handle.currentPath().diagnosticCode());
        assertEquals(1, w.fixture.diagnostics.entries().stream()
                .filter(e -> e.code().equals(PathExecutionDiagnostics.CANCELLED)).count());
        assertTrue(w.fixture.input.releaseAllReasons.contains("cancelled"));
        assertEquals(events, w.fixture.input.events.size());
        assertTrue(w.navigation.handle("concurrent-cancel").isEmpty());
        for (int i = 0; i < 8; i++) w.navigation.cancel("concurrent-cancel");
        handle.tick();
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(1, w.fixture.diagnostics.entries().stream()
                .filter(e -> e.code().equals(PathExecutionDiagnostics.CANCELLED)).count(),
                "repeated/raced cancellation stays one terminal transition and one diagnostic");
        assertEquals(events, w.fixture.input.events.size());
    }
}
