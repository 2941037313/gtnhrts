package com.gtnhrts.rts.automation.nav.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest.Fixture;
import java.util.List;
import org.junit.jupiter.api.Test;

final class StuckAndRerouteTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);
    private static final WorldPos NODE1 = PathExecutionContractTest.pos(1, 64, 0);
    private static final WorldPos FINAL = PathExecutionContractTest.pos(2, 64, 0);
    private static final BlockPos TARGET = new BlockPos(3, 64, 0);

    private static Path path(Fixture f, String id, long revision) {
        return f.planningPath(id, 1L, revision,
                List.of(f.node(START, MoveKind.WALK, 0), f.node(NODE1, MoveKind.WALK, 1),
                        f.node(FINAL, MoveKind.WALK, 1)),
                f.standingSpot(FINAL));
    }

    @Test
    void stuckDetectorStopsInputReroutesOnceAndContinuesToStanding() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        NavigationRequest request = f.request("stuck", 1L, PathExecutionContractTest.policy(2, 2, 1.5d));
        Path original = path(f, "nav:stuck:1", 7L);
        PathHandle handle = f.service.start(request, original);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertEquals(1, f.input.events.size());
        assertEquals(f.config.forwardKey(), f.input.events.get(0).keyCode());

        // No snapshot movement for two ticks => stuckTicks threshold reached; old inputs stop.
        Path replanned = path(f, "nav:stuck:1", 7L);
        f.planner.results.add(replanned);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertEquals(1, f.planner.planCalls);
        assertEquals(1, f.input.events.size(), "stuck tick performs local reroute instead of old input");
        assertTrue(f.input.releaseAllReasons.contains("reroute"));
        assertEquals(request.requestId(), handle.requestId());
        assertEquals(request.snapshot().revision(), f.planner.lastRequest.snapshot().revision());
        assertEquals(1L, f.planner.lastRequest.generation());
        assertEquals(START, new WorldPos(0, f.planner.lastRequest.start().pos()));
        assertEquals(0, f.diagnostics.entries().stream().filter(e -> e.code().equals(
                PathExecutionDiagnostics.STUCK)).count(), "successful bounded reroute is not a failure diagnostic");
        assertEquals(replanned.nodes(), handle.currentPath().nodes());
        assertEquals(7L, handle.currentPath().worldRevision());
        f.moveFeet(NODE1, 3L);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertTrue(f.input.releaseAllReasons.contains("node-reached"));
        f.moveFeet(FINAL, 4L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), handle.currentPath().diagnosticCode());
        assertEquals(1, f.planner.planCalls, "successful reroute is not repeated at arrival");
        assertEquals("nav:stuck:1", handle.currentPath().pathId());
    }

    @Test
    void deviationAndRerouteFailureOrExhaustionTerminateWith013WithoutInput() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        Path original = path(f, "nav:deviation:1", 7L);
        PathHandle handle = f.service.start(f.request("deviation", 1L,
                PathExecutionContractTest.policy(1, 40, 1.5d)), original);
        f.moveFeet(PathExecutionContractTest.pos(10, 64, 10), 1L); // far outside maxDeviation=1.5
        handle.tick();
        assertEquals(NavigationStatus.FAILED, handle.status());
        assertEquals(PathExecutionDiagnostics.STUCK, handle.currentPath().diagnosticCode());
        assertEquals(1, f.planner.planCalls, "one bounded reroute attempt, no plan result => stop");
        assertTrue(f.input.events.isEmpty(), "deviation detected before sending any old-path input");
        assertTrue(f.input.releaseAllReasons.contains("reroute"));
        assertTrue(f.input.releaseAllReasons.contains("failed"));
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.code().equals(PathExecutionDiagnostics.STUCK)
                && e.reason().equals("reroute-plan-failed")));
        assertEquals(original.generation(), handle.currentPath().generation());
        assertEquals(original.nodes(), handle.currentPath().nodes());
        handle.tick();
        assertEquals(1, f.planner.planCalls, "terminal failed handle never retries");

        Fixture exhausted = new Fixture(START, TARGET, 7L);
        exhausted.acquire();
        PathHandle eh = exhausted.service.start(exhausted.request("exhausted", 1L,
                PathExecutionContractTest.policy(0, 40, 1.5d)), path(exhausted, "nav:exhausted:1", 7L));
        exhausted.moveFeet(PathExecutionContractTest.pos(10, 64, 10), 1L);
        eh.tick();
        assertEquals(NavigationStatus.FAILED, eh.status());
        assertEquals(PathExecutionDiagnostics.STUCK, eh.currentPath().diagnosticCode());
        assertEquals(0, exhausted.planner.planCalls, "maxRecalculations=0 forbids even the first replan");
        assertTrue(exhausted.diagnostics.entries().stream().anyMatch(e -> e.reason().equals("recalc-exhausted")));
        assertTrue(exhausted.input.events.isEmpty());
    }

    @Test
    void executionTickBudgetIsFiniteAndFailsWithReleaseNoInfiniteRetry() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        List<PathNode> zeroTickNodes = List.of(f.node(START, MoveKind.WALK, 0), f.node(NODE1, MoveKind.WALK, 0),
                f.node(FINAL, MoveKind.WALK, 0));
        // sum(node.ticks)=0, factor=2, stuckTicks=10, maxRecalculations=0 => maxExecutionTicks=10.
        Path deadline = f.planningPath("nav:budget:1", 1L, 7L, zeroTickNodes, f.standingSpot(FINAL));
        assertEquals(10, f.config.maxExecutionTicks(deadline, PathExecutionContractTest.policy(0, 10, 100.0d)));
        PathHandle handle = f.service.start(f.request("budget", 1L,
                PathExecutionContractTest.policy(0, 10, 100.0d)), deadline);
        for (int tick = 1; tick <= 11; tick++) {
            WorldPos feet = tick % 2 == 1 ? PathExecutionContractTest.pos(0, 64, 1) : START;
            f.moveFeet(feet, tick);
            handle.tick();
        }
        assertEquals(NavigationStatus.FAILED, handle.status());
        assertEquals(PathExecutionDiagnostics.STUCK, handle.currentPath().diagnosticCode());
        assertEquals(0, f.planner.planCalls);
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.reason().equals("budget-exhausted")));
        assertFalse(f.input.events.isEmpty());
        assertTrue(f.input.events.stream().allMatch(e -> e.tick() <= 10L));
        assertFalse(f.input.events.stream().anyMatch(e -> e.tick() == 11L), "budget failure tick sends nothing");
        assertTrue(f.input.releaseAllReasons.contains("failed"));
        assertEquals(zeroTickNodes, handle.currentPath().nodes());
        handle.tick();
        assertEquals(11, handle.usedTicks(), "terminal tick is no-op");
    }
}
