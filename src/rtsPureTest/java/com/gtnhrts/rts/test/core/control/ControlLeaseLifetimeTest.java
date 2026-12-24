package com.gtnhrts.rts.test.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.core.control.ControlCause;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.control.InputGate;
import com.gtnhrts.rts.core.control.InputGateDecision;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ControlLeaseLifetimeTest {

    private static final TaskId TASK_A = TaskId.of(UUID.fromString("00000000-0000-0000-0000-0000000000aa"));
    private static final TaskId TASK_B = TaskId.of(UUID.fromString("00000000-0000-0000-0000-0000000000bb"));

    @Test
    void initialMachineIsAutoWithoutLeaseAndCannotSendInput() {
        ControlStateMachine machine = new ControlStateMachine(7L);
        assertEquals(ControlOwner.AUTO, machine.owner());
        assertEquals(PlayerControl.Reason.NONE, machine.reason());
        assertEquals(0L, machine.sinceTick());
        assertEquals(7L, machine.worldRevision());
        assertNull(machine.currentLease());
        assertTrue(machine.canAutoRun());
        assertEquals(InputGateDecision.NO_LEASE,
                InputGate.evaluate(machine.state(), com.gtnhrts.rts.api.nav.InputOwner.WORLD, 7L));
        assertFalse(InputGate.allowed(machine.state(), com.gtnhrts.rts.api.nav.InputOwner.WORLD, 7L));
    }

    @Test
    void onlyOneLeaseCanBeAcquiredAndIdsAreNeverReused() {
        ControlStateMachine machine = new ControlStateMachine(7L);
        ControlLease first = machine.acquireAuto(TASK_A, 3L);
        assertNotNull(first);
        assertEquals(1L, first.leaseId());
        assertEquals(TASK_A, first.taskId());
        assertEquals(3L, first.acquiredAtTick());
        assertEquals(7L, first.worldRevision());
        assertEquals(first, machine.currentLease());
        assertEquals(first, machine.state().lease());
        assertEquals(1L, machine.state().revision());
        assertEquals(3L, machine.sinceTick());
        assertEquals(ControlOwner.AUTO, machine.owner());
        assertEquals(ControlCause.LEASE_ACQUIRED, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());
        assertTrue(machine.lastTransition().leaseChanged());
        assertEquals(1L, machine.lastTransition().revision());

        assertNull(machine.acquireAuto(TASK_A, 3L));
        assertEquals(first, machine.currentLease());
        assertEquals(1L, machine.state().revision());
        assertEquals(3L, machine.sinceTick());
        assertFalse(machine.lastTransition().accepted());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());
        assertEquals(ControlCause.REJECTED, machine.lastTransition().cause());
        assertFalse(machine.lastTransition().leaseChanged());
        assertEquals(1L, machine.lastTransition().revision());

        assertNull(machine.acquireAuto(TASK_B, 4L));
        assertEquals(first, machine.currentLease());
        assertEquals(1L, machine.state().revision());

        assertTrue(machine.releaseAuto(first, 5L));
        assertNull(machine.currentLease());
        assertEquals(ControlOwner.AUTO, machine.owner());
        assertTrue(machine.canAutoRun());
        assertEquals(2L, machine.state().revision());
        assertEquals(5L, machine.sinceTick());
        assertEquals(ControlCause.LEASE_RELEASED, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().leaseChanged());
        assertTrue(machine.lastTransition().accepted());

        assertFalse(machine.releaseAuto(first, 6L));
        assertEquals(2L, machine.state().revision());
        assertEquals(5L, machine.sinceTick());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());
        assertFalse(machine.lastTransition().leaseChanged());

        ControlLease second = machine.acquireAuto(TASK_B, 7L);
        assertNotNull(second);
        assertEquals(2L, second.leaseId());
        assertNotEquals(first, second);
        assertEquals(TASK_B, second.taskId());
        assertEquals(7L, second.acquiredAtTick());
        assertEquals(3L, machine.state().revision());
    }

    @Test
    void foreignOrStaleLeaseCannotReleaseTheCurrentOne() {
        ControlStateMachine machine = new ControlStateMachine(2L);
        ControlLease current = machine.acquireAuto(TASK_A, 1L);
        ControlLease foreign = new ControlLease(99L, TASK_A, 1L, 2L);
        assertFalse(machine.releaseAuto(foreign, 2L));
        assertEquals(current, machine.currentLease());
        assertEquals(1L, machine.state().revision());
        assertEquals(1L, machine.sinceTick());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());

        assertTrue(machine.releaseAuto(new ControlLease(current.leaseId(), TASK_A, 1L, 2L), 3L));
        assertEquals(2L, machine.state().revision());
        assertNull(machine.currentLease());
        assertFalse(machine.releaseAuto(foreign, 4L));
        assertEquals(2L, machine.state().revision());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());
    }

    @Test
    void worldRevisionChangeInvalidatesOnlyTheLeaseBoundToOldRevision() {
        ControlStateMachine machine = new ControlStateMachine(5L);
        ControlLease first = machine.acquireAuto(TASK_A, 2L);
        assertEquals(1L, first.leaseId());

        assertFalse(machine.onWorldRevision(5L, 3L));
        assertEquals(1L, machine.state().revision());
        assertEquals(2L, machine.sinceTick());
        assertEquals(first, machine.currentLease());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());

        assertTrue(machine.onWorldRevision(6L, 4L));
        assertNull(machine.currentLease());
        assertEquals(ControlOwner.AUTO, machine.owner());
        assertEquals(PlayerControl.Reason.NONE, machine.reason());
        assertTrue(machine.canAutoRun());
        assertEquals(2L, machine.state().revision());
        assertEquals(4L, machine.sinceTick());
        assertEquals(6L, machine.worldRevision());
        assertEquals(ControlCause.LEASE_INVALIDATED, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().leaseChanged());
        assertTrue(machine.lastTransition().accepted());
        assertEquals("", machine.lastTransition().code());
        assertEquals(ControlOwner.AUTO, machine.lastTransition().fromOwner());
        assertEquals(ControlOwner.AUTO, machine.lastTransition().toOwner());
        assertEquals(InputGateDecision.NO_LEASE,
                InputGate.evaluate(machine.state(), com.gtnhrts.rts.api.nav.InputOwner.WORLD, 6L));

        assertFalse(machine.onWorldRevision(6L, 5L));
        assertEquals(2L, machine.state().revision());
        assertEquals(4L, machine.sinceTick());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());

        ControlLease second = machine.acquireAuto(TASK_B, 6L);
        assertNotNull(second);
        assertEquals(2L, second.leaseId());
        assertEquals(6L, second.worldRevision());
        assertEquals(3L, machine.state().revision());
        assertEquals(6L, machine.sinceTick());
        assertFalse(machine.releaseAuto(first, 7L));
        assertEquals(second, machine.currentLease());
        assertEquals(InputGateDecision.ALLOWED,
                InputGate.evaluate(machine.state(), com.gtnhrts.rts.api.nav.InputOwner.WORLD, 6L));
        assertFalse(InputGate.allowed(machine.state(), com.gtnhrts.rts.api.nav.InputOwner.WORLD, 5L));
    }

    @Test
    void revisionUpdateWithoutLeaseDoesNotAdvanceControlRevisionAndNextLeaseBindsIt() {
        ControlStateMachine machine = new ControlStateMachine(5L);
        assertFalse(machine.onWorldRevision(6L, 4L));
        assertEquals(6L, machine.worldRevision());
        assertEquals(0L, machine.state().revision());
        assertEquals(0L, machine.sinceTick());
        assertNull(machine.currentLease());
        assertTrue(machine.lastTransition().accepted());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        ControlLease lease = machine.acquireAuto(TASK_A, 5L);
        assertNotNull(lease);
        assertEquals(6L, lease.worldRevision());
        assertEquals(1L, lease.leaseId());
        assertEquals(1L, machine.state().revision());
    }

    @Test
    void acquireAndReleaseFailOutsideAutoOrOwnedState() {
        ControlStateMachine player = new ControlStateMachine(0L);
        player.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 1L);
        assertEquals(1L, player.state().revision());
        assertNull(player.acquireAuto(TASK_A, 2L));
        assertEquals(1L, player.state().revision());
        assertEquals("RTS-CORE-011", player.lastTransition().code());
        assertFalse(player.releaseAuto(new ControlLease(1L, TASK_A, 1L, 0L), 3L));
        assertEquals(1L, player.state().revision());
        assertEquals("RTS-CORE-011", player.lastTransition().code());

        ControlStateMachine paused = new ControlStateMachine(0L);
        paused.requestPause(PlayerControl.Reason.USER_PAUSE, 1L);
        assertNull(paused.acquireAuto(TASK_A, 2L));
        assertEquals(ControlOwner.PAUSED, paused.owner());
        assertEquals(1L, paused.state().revision());

        ControlStateMachine stopped = new ControlStateMachine(0L);
        ControlLease lease = stopped.acquireAuto(TASK_A, 1L);
        stopped.requestEmergencyStop(2L);
        assertNull(stopped.currentLease());
        assertNull(stopped.acquireAuto(TASK_B, 3L));
        assertFalse(stopped.releaseAuto(lease, 4L));
        assertEquals(ControlOwner.STOPPED, stopped.owner());
        assertEquals(2L, stopped.state().revision());
        assertEquals("RTS-CORE-011", stopped.lastTransition().code());

        ControlStateMachine autoWithLease = new ControlStateMachine(0L);
        ControlLease held = autoWithLease.acquireAuto(TASK_A, 1L);
        autoWithLease.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        assertNull(autoWithLease.acquireAuto(TASK_B, 3L));
        assertFalse(autoWithLease.releaseAuto(held, 4L));
        assertEquals(ControlOwner.PAUSED, autoWithLease.owner());
        assertEquals(2L, autoWithLease.state().revision());
    }
}
