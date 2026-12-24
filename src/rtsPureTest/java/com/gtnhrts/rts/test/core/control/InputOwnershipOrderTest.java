package com.gtnhrts.rts.test.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.control.InputGate;
import com.gtnhrts.rts.core.control.InputGateDecision;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class InputOwnershipOrderTest {

    private static final TaskId TASK = TaskId.of(UUID.fromString("00000000-0000-0000-0000-000000000044"));

    @Test
    void decisionOrderIsFrozen() {
        assertEquals(List.of(
                InputGateDecision.ALLOWED,
                InputGateDecision.NOT_AUTO,
                InputGateDecision.NO_LEASE,
                InputGateDecision.INPUT_NOT_WORLD,
                InputGateDecision.LEASE_STALE),
                Arrays.asList(InputGateDecision.values()));
    }

    @Test
    void nonAutoIsRejectedBeforeEveryOtherCondition() {
        for (ControlOwner owner : List.of(ControlOwner.PLAYER, ControlOwner.WAITING_PLAYER,
                ControlOwner.PAUSED, ControlOwner.STOPPED)) {
            PlayerControlState state = new PlayerControlState(owner, PlayerControl.Reason.MANUAL_INPUT, 1L, 2L, null);
            assertEquals(InputGateDecision.NOT_AUTO,
                    InputGate.evaluate(state, InputOwner.IME_COMPOSING, -5L), owner.name());
            assertFalse(InputGate.allowed(state, InputOwner.WORLD, 0L));
        }
    }

    @Test
    void autoWithoutLeaseIsRejectedBeforeInputOwnerCheck() {
        PlayerControlState state = new PlayerControlState(ControlOwner.AUTO, PlayerControl.Reason.NONE, 0L, 0L, null);
        for (InputOwner inputOwner : InputOwner.values()) {
            assertEquals(InputGateDecision.NO_LEASE, InputGate.evaluate(state, inputOwner, 999L));
            assertFalse(InputGate.allowed(state, inputOwner, 999L));
        }
    }

    @Test
    void nonWorldInputIsRejectedBeforeStaleLeaseCheck() {
        PlayerControlState state = validState(5L);
        for (InputOwner inputOwner : InputOwner.values()) {
            if (inputOwner == InputOwner.WORLD) {
                continue;
            }
            assertEquals(InputGateDecision.INPUT_NOT_WORLD,
                    InputGate.evaluate(state, inputOwner, 6L), inputOwner.name());
            assertFalse(InputGate.allowed(state, inputOwner, 5L), inputOwner.name());
        }
    }

    @Test
    void staleLeaseIsRejectedEvenForWorldInput() {
        PlayerControlState state = validState(5L);
        assertEquals(InputGateDecision.LEASE_STALE, InputGate.evaluate(state, InputOwner.WORLD, 6L));
        assertEquals(InputGateDecision.LEASE_STALE, InputGate.evaluate(state, InputOwner.WORLD, 4L));
        assertFalse(InputGate.allowed(state, InputOwner.WORLD, 6L));
    }

    @Test
    void onlyWorldInputWithAutoAndMatchingLeaseIsAllowed() {
        PlayerControlState state = validState(5L);
        PlayerControlState before = state;
        assertEquals(InputGateDecision.ALLOWED, InputGate.evaluate(state, InputOwner.WORLD, 5L));
        assertTrue(InputGate.allowed(state, InputOwner.WORLD, 5L));
        assertEquals(before, state);
        assertEquals(ControlOwner.AUTO, state.owner());
        assertEquals(5L, state.lease().worldRevision());
    }

    @Test
    void stateMachineLeaseFlowsThroughInputGate() {
        ControlStateMachine machine = new ControlStateMachine(5L);
        assertEquals(InputGateDecision.NO_LEASE,
                InputGate.evaluate(machine.state(), InputOwner.WORLD, 5L));
        ControlLease lease = machine.acquireAuto(TASK, 1L);
        assertEquals(InputGateDecision.ALLOWED,
                InputGate.evaluate(machine.state(), InputOwner.WORLD, lease.worldRevision()));
        assertEquals(InputGateDecision.INPUT_NOT_WORLD,
                InputGate.evaluate(machine.state(), InputOwner.NEI, lease.worldRevision()));
        assertEquals(InputGateDecision.LEASE_STALE,
                InputGate.evaluate(machine.state(), InputOwner.WORLD, lease.worldRevision() + 1L));
        machine.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        assertEquals(InputGateDecision.NOT_AUTO,
                InputGate.evaluate(machine.state(), InputOwner.WORLD, lease.worldRevision()));
    }

    @Test
    void nullArgumentsThrowWithoutSideEffects() {
        PlayerControlState state = validState(5L);
        assertThrows(NullPointerException.class, () -> InputGate.evaluate(null, InputOwner.WORLD, 5L));
        assertThrows(NullPointerException.class, () -> InputGate.evaluate(state, null, 5L));
        assertThrows(NullPointerException.class, () -> InputGate.allowed(null, InputOwner.WORLD, 5L));
        assertThrows(NullPointerException.class, () -> InputGate.allowed(state, null, 5L));
    }

    private static PlayerControlState validState(long worldRevision) {
        ControlLease lease = new ControlLease(1L, TASK, 3L, worldRevision);
        return new PlayerControlState(ControlOwner.AUTO, PlayerControl.Reason.NONE, 3L, 1L, lease);
    }
}
