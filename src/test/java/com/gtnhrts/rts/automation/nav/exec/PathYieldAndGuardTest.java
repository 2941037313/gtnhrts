package com.gtnhrts.rts.automation.nav.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest.Fixture;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PathYieldAndGuardTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);
    private static final WorldPos FINAL = PathExecutionContractTest.pos(0, 64, 1);
    private static final BlockPos TARGET = new BlockPos(1, 64, 0);

    private static Fixture movingFixture() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        Path path = f.planningPath("nav:yield:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        PathHandle handle = f.service.start(f.request("yield", 1L, PathExecutionContractTest.policy(2, 40, 1.5d)), path);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertFalse(f.input.events.isEmpty());
        return f;
    }

    @Test
    void manualPlayerOwnershipYieldsWith011ReleasesAndNeverAutoResumes() {
        Fixture f = movingFixture();
        PathHandle handle = f.service.handle("yield").orElseThrow();
        int eventsBefore = f.input.events.size();
        f.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        handle.tick();
        assertEquals(NavigationStatus.YIELDED, handle.status());
        assertEquals(PathExecutionDiagnostics.YIELDED, handle.currentPath().diagnosticCode());
        assertEquals(PathExecutionDiagnostics.YIELDED_KEY, PathExecutionDiagnostics.messageKeyFor(handle.currentPath().diagnosticCode()));
        assertEquals(ControlOwner.PLAYER, f.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, f.control.reason());
        assertTrue(f.input.releaseAllReasons.contains("guard"));
        assertEquals(eventsBefore, f.input.events.size(), "yield tick sends no movement");
        handle.tick();
        assertEquals(eventsBefore, f.input.events.size());
        assertEquals(ControlOwner.PLAYER, f.control.owner(), "executor never calls requestResume/requestAutoAfterPlayer");
    }

    @Test
    void nonWorldInputOwnerAndOwnershipFailureYield014WithoutChangingControl() {
        for (InputOwner owner : List.of(InputOwner.IME_COMPOSING, InputOwner.NEI, InputOwner.PAGE,
                InputOwner.AUTOMATION_GUARD)) {
            Fixture f = new Fixture(START, TARGET, 7L);
            f.acquire();
            Path path = f.planningPath("nav:owner:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
            PathHandle handle = f.service.start(f.request("owner-" + owner.name(), 1L,
                    PathExecutionContractTest.policy(2, 40, 1.5d)), path);
            handle.tick();
            int eventsBefore = f.input.events.size();
            f.owner(owner, 2L);
            handle.tick();
            assertEquals(NavigationStatus.YIELDED, handle.status(), owner.name());
            assertEquals(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, handle.currentPath().diagnosticCode());
            assertEquals(eventsBefore, f.input.events.size(), owner.name());
            assertTrue(f.input.releaseAllReasons.contains("guard"));
            assertEquals(ControlOwner.AUTO, f.control.owner(), "owner is a P107 routing fact, not control state");
            assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.reason().equals("owner-not-world")
                    && e.code().equals(PathExecutionDiagnostics.OWNERSHIP_CONFLICT)));
        }

        Fixture missingLease = new Fixture(START, TARGET, 7L);
        Path path = missingLease.planningPath("nav:nolease:1", 1L, 7L, missingLease.nodes(),
                missingLease.standingSpot(FINAL));
        PathHandle noLease = missingLease.service.start(missingLease.request("nolease", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), path);
        noLease.tick();
        assertEquals(NavigationStatus.YIELDED, noLease.status());
        assertEquals(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, noLease.currentPath().diagnosticCode());
        assertTrue(missingLease.input.events.isEmpty());
        assertTrue(missingLease.input.releaseAllReasons.contains("guard"));

        Fixture revised = movingFixture();
        PathHandle revisedHandle = revised.service.handle("yield").orElseThrow();
        int count = revised.input.events.size();
        revised.revision = 8L; // WorldQuery revision changes while the P019 lease still binds 7.
        revisedHandle.tick();
        assertEquals(NavigationStatus.YIELDED, revisedHandle.status());
        assertEquals(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, revisedHandle.currentPath().diagnosticCode());
        assertEquals(count, revised.input.events.size());
        assertTrue(revised.input.releaseAllReasons.contains("guard"));
    }

    @Test
    void pauseAndEmergencyStopYieldWith011Or017AndNeverRecoverAutomatically() {
        Fixture paused = movingFixture();
        PathHandle pauseHandle = paused.service.handle("yield").orElseThrow();
        int pauseEvents = paused.input.events.size();
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        pauseHandle.tick();
        assertEquals(NavigationStatus.YIELDED, pauseHandle.status());
        assertEquals(PathExecutionDiagnostics.YIELDED, pauseHandle.currentPath().diagnosticCode());
        assertEquals(ControlOwner.PAUSED, paused.control.owner());
        assertEquals(pauseEvents, paused.input.events.size());
        assertTrue(paused.input.releaseAllReasons.contains("guard"));
        pauseHandle.tick();
        assertEquals(ControlOwner.PAUSED, paused.control.owner());
        assertEquals(NavigationStatus.YIELDED, pauseHandle.status());

        Fixture stopped = movingFixture();
        PathHandle stopHandle = stopped.service.handle("yield").orElseThrow();
        int stopEvents = stopped.input.events.size();
        stopped.control.requestEmergencyStop(2L);
        stopHandle.tick();
        assertEquals(NavigationStatus.YIELDED, stopHandle.status(), "guard yield is YIELDED with 017");
        assertEquals(PathExecutionDiagnostics.CANCELLED, stopHandle.currentPath().diagnosticCode());
        assertEquals(ControlOwner.STOPPED, stopped.control.owner());
        assertEquals(stopEvents, stopped.input.events.size());
        assertTrue(stopped.input.releaseAllReasons.contains("guard"));
        stopHandle.tick();
        assertEquals(ControlOwner.STOPPED, stopped.control.owner(), "STOPPED only explicit restore");
    }

    @Test
    void rejectedSyntheticInputYields014AndStopsOldAction() {
        Fixture f = movingFixture();
        PathHandle handle = f.service.handle("yield").orElseThrow();
        int eventsBefore = f.input.events.size();
        f.input.accept = false;
        // Remain at START (not the next node, within deviation, below stuck threshold) so input is attempted.
        f.moveFeet(START, 2L);
        handle.tick();
        // Not stuck yet (stuckTicks=40) and at START: attempts movement, port rejects.
        assertEquals(NavigationStatus.YIELDED, handle.status(), handle.currentPath().diagnosticCode());
        assertEquals(PathExecutionDiagnostics.OWNERSHIP_CONFLICT, handle.currentPath().diagnosticCode());
        assertEquals(eventsBefore, f.input.events.size(), "rejected send is not recorded as accepted input");
        assertTrue(f.input.releaseAllReasons.contains("guard"));
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.reason().equals("input-rejected")));
        assertEquals(ControlOwner.AUTO, f.control.owner());
    }
}
