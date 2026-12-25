package com.gtnhrts.rts.automation.nav.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.input.InputRouteView;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest.Fixture;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PathStaleAndCancelTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);
    private static final WorldPos FINAL = PathExecutionContractTest.pos(1, 64, 0);
    private static final BlockPos TARGET = new BlockPos(2, 64, 0);
    private static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000045");

    @Test
    void stalePathRevisionReroutesFromCurrentPositionKeepingGenerationAndWorldRevision() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        List<PathNode> nodes = List.of(f.node(START, MoveKind.WALK, 0), f.node(FINAL, MoveKind.WALK, 1));
        Path original = f.planningPath("nav:stale:1", 1L, 7L, nodes, f.standingSpot(FINAL));
        NavigationRequest request = f.request("stale", 1L, PathExecutionContractTest.policy(2, 40, 1.5d));
        PathHandle handle = f.service.start(request, original);
        handle.tick(); // tick 1 sends toward FINAL
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertEquals(1, f.input.events.size());

        // World advances to revision 8 and P019 grants a new lease bound to that revision.
        f.revision = 8L;
        assertTrue(f.control.onWorldRevision(8L, 2L));
        ControlLease renewed = f.control.acquireAuto(TASK, 2L);
        assertEquals(8L, renewed.worldRevision());
        f.owner(InputOwner.WORLD, 2L);
        f.current = f.buildSnapshot(START, TARGET, 8L, 2L); // still at start feet, new snapshot revision
        Path replanned = f.planningPath("nav:stale:1", 1L, 8L, nodes, f.standingSpot(FINAL));
        f.planner.results.add(replanned);

        handle.tick(); // stale plan -> RTS-INT-007 + local plan succeeds, no old-path input
        assertEquals(NavigationStatus.MOVING, handle.status(), handle.currentPath().diagnosticCode());
        assertEquals(1, f.planner.planCalls);
        assertEquals(8L, f.planner.lastRequest.snapshot().revision());
        assertEquals(1L, f.planner.lastRequest.generation());
        assertEquals("stale", f.planner.lastRequest.requestId());
        assertEquals(START, f.planner.lastRequest.start());
        assertEquals(1, f.input.events.size(), "stale tick stops old input; next planned input waits for next tick");
        assertTrue(f.input.releaseAllReasons.contains("reroute"));
        assertEquals(8L, handle.currentPath().worldRevision());
        assertEquals(replanned.nodes(), handle.currentPath().nodes());
        assertEquals(1L, handle.currentPath().generation());
        assertEquals("nav:stale:1", handle.currentPath().pathId());

        f.moveFeet(FINAL, 3L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), handle.currentPath().diagnosticCode());
        assertEquals(8L, handle.currentPath().worldRevision());
        assertEquals(1L, handle.currentPath().generation());
        assertEquals(1, f.planner.planCalls);
        assertTrue(f.diagnostics.entries().stream().noneMatch(e -> e.code().equals(PathExecutionDiagnostics.STUCK)));
    }

    @Test
    void missingTargetAndUntrustedSnapshotFailClosedWith001Or002Or007WithoutInput() {
        Fixture missing = new Fixture(START, new BlockPos(1, 64, 0), 7L);
        missing.acquire();
        Path path = missing.planningPath("nav:missing:1", 1L, 7L, missing.nodes(), missing.standingSpot(FINAL));
        PathHandle missingHandle = missing.service.start(missing.request("missing", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), path);
        missingHandle.tick();
        assertEquals(NavigationStatus.MOVING, missingHandle.status());
        int eventsBefore = missing.input.events.size();
        missing.moveFeetWithoutTarget(START, 2L);
        missingHandle.tick();
        assertEquals(NavigationStatus.FAILED, missingHandle.status());
        assertEquals(PathExecutionDiagnostics.NO_STANDING, missingHandle.currentPath().diagnosticCode());
        assertEquals(eventsBefore, missing.input.events.size(), "missing target sends no old-path input");
        assertTrue(missing.input.releaseAllReasons.contains("failed"));
        assertTrue(missing.diagnostics.entries().stream().anyMatch(e -> e.code().equals("RTS-INT-002")
                && e.reason().equals("target-missing")));

        Fixture stale = new Fixture(START, new BlockPos(1, 64, 0), 7L);
        stale.acquire();
        Path stalePath = stale.planningPath("nav:stale-snap:1", 1L, 7L, stale.nodes(), stale.standingSpot(FINAL));
        PathHandle staleHandle = stale.service.start(stale.request("stale-snap", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), stalePath);
        staleHandle.tick();
        int staleEvents = stale.input.events.size();
        WorldSnapshot normal = stale.buildSnapshot(START, new BlockPos(1, 64, 0), 7L, 2L);
        stale.current = new WorldSnapshot(7L, 0, 2L,
                new Observation(2L, 7L, "test", Confidence.UNKNOWN), normal.player(), normal.blocks(),
                normal.machines());
        staleHandle.tick();
        assertEquals(NavigationStatus.FAILED, staleHandle.status());
        assertEquals(PathExecutionDiagnostics.STALE, staleHandle.currentPath().diagnosticCode());
        assertEquals(staleEvents, stale.input.events.size());
        assertTrue(stale.diagnostics.entries().stream().anyMatch(e -> e.code().equals("RTS-INT-007")
                && e.reason().equals("stale-snapshot")));
    }

    @Test
    void lateReroutePlanWithOldRevisionIsDiscardedAndNeverApplied() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        List<PathNode> nodes = List.of(f.node(START, MoveKind.WALK, 0), f.node(FINAL, MoveKind.WALK, 1));
        Path original = f.planningPath("nav:late:1", 1L, 7L, nodes, f.standingSpot(FINAL));
        PathHandle handle = f.service.start(f.request("late", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), original);
        handle.tick();
        int eventsBefore = f.input.events.size();

        f.revision = 8L;
        assertTrue(f.control.onWorldRevision(8L, 2L));
        ControlLease renewed = f.control.acquireAuto(TASK, 2L);
        assertEquals(8L, renewed.worldRevision());
        f.owner(InputOwner.WORLD, 2L);
        f.current = f.buildSnapshot(START, TARGET, 8L, 2L);
        f.planner.results.add(f.planningPath("nav:late:1", 1L, 7L, nodes, f.standingSpot(FINAL))); // old worldRevision 7
        handle.tick();
        assertEquals(NavigationStatus.FAILED, handle.status());
        assertEquals(PathExecutionDiagnostics.STALE, handle.currentPath().diagnosticCode());
        assertEquals(1, f.planner.planCalls);
        assertEquals(7L, handle.currentPath().worldRevision());
        assertEquals(original.nodes(), handle.currentPath().nodes());
        assertEquals(eventsBefore, f.input.events.size(), "stale reroute result never drives inputs");
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.code().equals("RTS-INT-007")
                && e.reason().equals("stale-reroute-result")));
        handle.tick();
        assertEquals(1, f.planner.planCalls, "failed terminal handle never retries late plan");
    }

    @Test
    void cancelIsIdempotentTerminalAndSupressesLaterTicksAndLateResults() {
        Fixture f = new Fixture(START, new BlockPos(1, 64, 0), 7L);
        f.acquire();
        Path original = f.planningPath("nav:cancel:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        PathHandle handle = f.service.start(f.request("cancel", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), original);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        int events = f.input.events.size();
        int releases = f.input.releaseAllReasons.size();
        int diagnostics = f.diagnostics.entries().size();
        handle.cancel();
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(PathExecutionDiagnostics.CANCELLED, handle.currentPath().diagnosticCode());
        assertEquals("rts.automation.nav.exec.cancelled",
                PathExecutionDiagnostics.messageKeyFor(handle.currentPath().diagnosticCode()));
        assertEquals(events, f.input.events.size());
        assertEquals(releases + 1, f.input.releaseAllReasons.size());
        assertEquals(diagnostics + 1, f.diagnostics.entries().size());
        assertEquals(NavigationStatus.CANCELLED, handle.currentPath().status());
        assertEquals(original.nodes(), handle.currentPath().nodes());
        assertEquals(original.generation(), handle.currentPath().generation());

        handle.cancel();
        handle.tick();
        f.planner.results.add(f.planningPath("nav:cancel:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL)));
        handle.tick();
        assertEquals(events, f.input.events.size());
        assertEquals(releases + 1, f.input.releaseAllReasons.size(), "cancel releases once, terminal tick no-op");
        assertEquals(diagnostics + 1, f.diagnostics.entries().size(), "cancel diagnostic not duplicated");
        assertEquals(NavigationStatus.CANCELLED, handle.status());
        assertEquals(0, f.planner.planCalls);
        assertFalse(handle.status() == NavigationStatus.AT_STANDING);
    }
}
