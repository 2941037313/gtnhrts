package com.gtnhrts.rts.test.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.core.control.ControlCause;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.control.ControlTransition;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PlayerControlStateMachineTest {

    private static final TaskId TASK = TaskId.of(UUID.fromString("00000000-0000-0000-0000-000000000019"));

    @Test
    void manualInputYieldsPlayerAndClearsLeaseImmediately() {
        ControlStateMachine machine = new ControlStateMachine(4L);
        assertNotNull(machine.acquireAuto(TASK, 2L));
        machine.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 10L);

        PlayerControlState state = machine.state();
        assertEquals(ControlOwner.PLAYER, state.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, state.reason());
        assertEquals(10L, state.sinceTick());
        assertEquals(2L, state.revision());
        assertNull(state.lease());
        assertNull(machine.currentLease());
        assertFalse(machine.canAutoRun());

        ControlTransition transition = machine.lastTransition();
        assertEquals(ControlOwner.AUTO, transition.fromOwner());
        assertEquals(ControlOwner.PLAYER, transition.toOwner());
        assertEquals(PlayerControl.Reason.NONE, transition.fromReason());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, transition.toReason());
        assertEquals(ControlCause.PLAYER_OWNERSHIP, transition.cause());
        assertTrue(transition.accepted());
        assertEquals("", transition.code());
        assertEquals(10L, transition.tick());
        assertEquals(2L, transition.revision());
        assertTrue(transition.leaseChanged());
    }

    @Test
    void guiAndWorldEventsWaitForPlayerWithoutTouchingTheTask() {
        PlayerControl.Reason[] reasons = {
            PlayerControl.Reason.GUI_OPEN,
            PlayerControl.Reason.DIMENSION_CHANGE,
            PlayerControl.Reason.WORLD_EXIT,
            PlayerControl.Reason.SESSION_LOST,
            PlayerControl.Reason.RECOVERY
        };
        for (PlayerControl.Reason reason : reasons) {
            ControlStateMachine machine = new ControlStateMachine(8L);
            ControlLease lease = machine.acquireAuto(TASK, 1L);
            assertNotNull(lease);
            machine.requestPlayerOwnership(reason, 5L);

            PlayerControlState state = machine.state();
            assertEquals(ControlOwner.WAITING_PLAYER, state.owner(), reason.name());
            assertEquals(reason, state.reason());
            assertEquals(5L, state.sinceTick());
            assertEquals(2L, state.revision());
            assertNull(state.lease());
            assertFalse(machine.canAutoRun());
            assertEquals(ControlCause.PLAYER_OWNERSHIP, machine.lastTransition().cause());
            assertTrue(machine.lastTransition().leaseChanged());
            assertEquals(TASK, lease.taskId());
        }
    }

    @Test
    void ownershipMappingHandlesTransitionsBetweenPlayerStatesAndNoops() {
        ControlStateMachine machine = new ControlStateMachine(0L);
        machine.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 1L);
        assertEquals(ControlOwner.WAITING_PLAYER, machine.owner());
        assertEquals(1L, machine.state().revision());

        machine.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        assertEquals(ControlOwner.PLAYER, machine.owner());
        assertEquals(2L, machine.state().revision());

        machine.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 3L);
        assertEquals(ControlOwner.WAITING_PLAYER, machine.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, machine.reason());
        assertEquals(3L, machine.state().revision());
        ControlTransition changed = machine.lastTransition();
        assertTrue(changed.accepted());
        assertEquals(ControlCause.PLAYER_OWNERSHIP, changed.cause());

        machine.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 8L);
        PlayerControlState afterNoop = machine.state();
        assertEquals(ControlOwner.WAITING_PLAYER, afterNoop.owner());
        assertEquals(3L, afterNoop.revision());
        assertEquals(3L, afterNoop.sinceTick());
        assertTrue(machine.lastTransition().accepted());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        assertEquals("", machine.lastTransition().code());
        assertEquals(8L, machine.lastTransition().tick());
        assertFalse(machine.lastTransition().leaseChanged());
    }

    @Test
    void pauseClearsLeaseAndEmergencyStopDominatesUntilExplicitResume() {
        ControlStateMachine machine = new ControlStateMachine(2L);
        assertNotNull(machine.acquireAuto(TASK, 1L));
        machine.requestPause(PlayerControl.Reason.USER_PAUSE, 5L);
        assertEquals(ControlOwner.PAUSED, machine.owner());
        assertEquals(PlayerControl.Reason.USER_PAUSE, machine.reason());
        assertNull(machine.currentLease());
        assertFalse(machine.canAutoRun());
        assertEquals(2L, machine.state().revision());
        assertEquals(5L, machine.sinceTick());
        assertEquals(ControlCause.PAUSE, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().leaseChanged());

        machine.requestPause(PlayerControl.Reason.USER_PAUSE, 6L);
        assertEquals(2L, machine.state().revision());
        assertEquals(5L, machine.sinceTick());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());

        machine.requestEmergencyStop(7L);
        assertEquals(ControlOwner.STOPPED, machine.owner());
        assertEquals(PlayerControl.Reason.EMERGENCY_STOP, machine.reason());
        assertEquals(3L, machine.state().revision());
        assertEquals(7L, machine.sinceTick());
        assertEquals(ControlCause.EMERGENCY_STOP, machine.lastTransition().cause());
        assertEquals(ControlOwner.PAUSED, machine.lastTransition().fromOwner());

        machine.requestEmergencyStop(8L);
        assertEquals(3L, machine.state().revision());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        machine.requestPause(PlayerControl.Reason.USER_PAUSE, 9L);
        assertEquals(ControlOwner.STOPPED, machine.owner());
        assertEquals(3L, machine.state().revision());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        machine.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 10L);
        assertEquals(ControlOwner.STOPPED, machine.owner());
        assertEquals(3L, machine.state().revision());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        machine.requestAutoAfterPlayer(11L);
        assertEquals(ControlOwner.STOPPED, machine.owner());
        assertEquals(3L, machine.state().revision());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());

        machine.requestResume(12L);
        assertEquals(ControlOwner.AUTO, machine.owner());
        assertEquals(PlayerControl.Reason.NONE, machine.reason());
        assertNull(machine.currentLease());
        assertTrue(machine.canAutoRun());
        assertEquals(4L, machine.state().revision());
        assertEquals(12L, machine.sinceTick());
        assertEquals(ControlCause.RESUME, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());
        assertFalse(machine.lastTransition().leaseChanged());

        machine.requestResume(13L);
        assertEquals(4L, machine.state().revision());
        assertEquals(12L, machine.sinceTick());
        assertEquals(ControlCause.NOOP, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());
    }

    @Test
    void playerStatesRequireExplicitRecheckBeforeReturningToAuto() {
        ControlStateMachine player = new ControlStateMachine(0L);
        player.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 1L);
        player.requestResume(2L);
        PlayerControlState rejected = player.state();
        assertEquals(ControlOwner.PLAYER, rejected.owner());
        assertEquals(1L, rejected.revision());
        assertEquals(1L, rejected.sinceTick());
        assertFalse(player.lastTransition().accepted());
        assertEquals("RTS-CORE-011", player.lastTransition().code());
        assertEquals(ControlCause.REJECTED, player.lastTransition().cause());
        assertEquals(2L, player.lastTransition().tick());
        assertFalse(player.lastTransition().leaseChanged());

        player.requestAutoAfterPlayer(3L);
        assertEquals(ControlOwner.AUTO, player.owner());
        assertEquals(PlayerControl.Reason.NONE, player.reason());
        assertNull(player.currentLease());
        assertEquals(2L, player.state().revision());
        assertEquals(3L, player.sinceTick());
        assertEquals(ControlCause.AUTO_AFTER_PLAYER, player.lastTransition().cause());
        assertTrue(player.lastTransition().accepted());
        assertFalse(player.lastTransition().leaseChanged());

        player.requestAutoAfterPlayer(4L);
        assertEquals(ControlOwner.AUTO, player.owner());
        assertEquals(2L, player.state().revision());
        assertEquals("RTS-CORE-011", player.lastTransition().code());
        assertFalse(player.lastTransition().accepted());

        ControlStateMachine waiting = new ControlStateMachine(0L);
        waiting.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 1L);
        waiting.requestResume(2L);
        assertEquals(ControlOwner.WAITING_PLAYER, waiting.owner());
        assertEquals("RTS-CORE-011", waiting.lastTransition().code());
        waiting.requestAutoAfterPlayer(3L);
        assertEquals(ControlOwner.AUTO, waiting.owner());
        assertEquals(2L, waiting.state().revision());

        ControlStateMachine paused = new ControlStateMachine(0L);
        paused.requestPause(PlayerControl.Reason.USER_PAUSE, 1L);
        paused.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 2L);
        assertEquals(ControlOwner.PAUSED, paused.owner());
        assertEquals(1L, paused.state().revision());
        paused.requestAutoAfterPlayer(3L);
        assertEquals(ControlOwner.PAUSED, paused.owner());
        assertEquals("RTS-CORE-011", paused.lastTransition().code());
    }

    @Test
    void invalidArgumentsFailWithoutChangingStateOrLastTransition() {
        assertThrows(IllegalArgumentException.class, () -> new ControlStateMachine(-1L));
        ControlStateMachine machine = new ControlStateMachine(3L);
        machine.requestPause(PlayerControl.Reason.USER_PAUSE, 4L);
        PlayerControlState before = machine.state();
        ControlTransition lastBefore = machine.lastTransition();

        assertThrows(NullPointerException.class, () -> machine.requestPlayerOwnership(null, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPlayerOwnership(PlayerControl.Reason.NONE, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPlayerOwnership(PlayerControl.Reason.USER_PAUSE, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPlayerOwnership(PlayerControl.Reason.EMERGENCY_STOP, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, -1L));
        assertThrows(NullPointerException.class, () -> machine.requestPause(null, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPause(PlayerControl.Reason.MANUAL_INPUT, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.requestPause(PlayerControl.Reason.USER_PAUSE, -1L));
        assertThrows(IllegalArgumentException.class, () -> machine.requestEmergencyStop(-1L));
        assertThrows(IllegalArgumentException.class, () -> machine.requestResume(-1L));
        assertThrows(IllegalArgumentException.class, () -> machine.requestAutoAfterPlayer(-1L));
        assertThrows(NullPointerException.class, () -> machine.acquireAuto(null, 5L));
        assertThrows(IllegalArgumentException.class, () -> machine.acquireAuto(TASK, -1L));
        assertThrows(NullPointerException.class, () -> machine.releaseAuto(null, 5L));
        assertThrows(IllegalArgumentException.class,
                () -> machine.releaseAuto(new ControlLease(1L, TASK, 1L, 3L), -1L));
        assertThrows(IllegalArgumentException.class, () -> machine.onWorldRevision(-1L, 5L));
        assertThrows(IllegalArgumentException.class, () -> machine.onWorldRevision(4L, -1L));

        assertEquals(before, machine.state());
        assertEquals(lastBefore, machine.lastTransition());
        assertEquals(ControlOwner.PAUSED, machine.owner());
    }

    @Test
    void stateSnapshotsAreImmutableAndEveryAcceptedChangeAdvancesRevisionOnce() {
        ControlStateMachine machine = new ControlStateMachine(0L);
        PlayerControlState initial = machine.state();
        assertEquals(new PlayerControlState(ControlOwner.AUTO, PlayerControl.Reason.NONE, 0L, 0L, null), initial);
        assertEquals(ControlCause.INIT, machine.lastTransition().cause());
        assertTrue(machine.lastTransition().accepted());

        ControlLease lease = machine.acquireAuto(TASK, 1L);
        PlayerControlState withLease = machine.state();
        assertEquals(1L, withLease.revision());
        assertEquals(lease, withLease.lease());
        assertNull(initial.lease());
        assertNotEquals(initial, withLease);
        assertEquals(initial, new PlayerControlState(ControlOwner.AUTO, PlayerControl.Reason.NONE, 0L, 0L, null));

        machine.requestAutoAfterPlayer(2L);
        assertEquals(withLease, machine.state());
        assertFalse(machine.lastTransition().accepted());
        assertEquals("RTS-CORE-011", machine.lastTransition().code());
        assertEquals(withLease.revision(), machine.lastTransition().revision());
    }
}
