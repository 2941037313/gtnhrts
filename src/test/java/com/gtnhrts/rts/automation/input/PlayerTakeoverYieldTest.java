package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.PlayerControl;
import org.junit.jupiter.api.Test;

final class PlayerTakeoverYieldTest {

    @Test
    void manualPhysicalInputYieldsToPlayerReleasesAllAndNeverAutoResumes() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5L);
        assertTrue(f.bridge.send(f.key(5, 10), f.control));
        assertTrue(f.bridge.send(f.mouse(5, 0, 1), f.control));
        assertEquals(java.util.Set.of(10), f.bridge.pressedKeys());
        assertEquals(java.util.Set.of(0), f.bridge.pressedButtons());

        InputEvent real = f.physical(6L, InputKind.KEY, 42, 0);
        PlayerTakeoverController takeover = new PlayerTakeoverController(f.control, f.bridge, f.diagnostics);
        takeover.onPhysicalInput(real);
        assertEquals(ControlOwner.PLAYER, f.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, f.control.reason());
        assertEquals(6L, f.control.sinceTick());
        assertTrue(f.bridge.registry().isEmpty());
        assertEquals(java.util.List.of("+10", "-10"), f.keys, "real key 42 is observed, not synthesized or swallowed");
        assertEquals(java.util.List.of("+m0", "-m0"), f.buttons);
        assertEquals(f.lease.leaseId(), f.bridge.withheldLeaseId());

        f.world(7L);
        assertFalse(f.bridge.send(f.key(7, 11), f.control));
        assertEquals(InputBridgeDiagnostics.YIELDED, f.lastError().code());
        assertFalse(f.keys.contains("+11"));
        assertEquals(ControlOwner.PLAYER, f.control.owner(), "bridge must not re-acquire automatically");

        f.control.requestAutoAfterPlayer(8L);
        assertEquals(ControlOwner.AUTO, f.control.owner());
        assertNull(f.control.state().lease());
        var renewed = f.control.acquireAuto(InputBridgeFixture.TASK, 9L);
        assertNotNull(renewed);
        assertTrue(renewed.leaseId() > f.lease.leaseId(), "P019 recheck grants a new lease");
        f.world(9L);
        assertFalse(f.bridge.send(f.key(7, 11), f.control), "old event tick cannot be replayed under new lease");
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, f.lastError().code());
        assertTrue(f.bridge.send(f.key(9, 11), f.control));
        assertEquals("+11", f.keys.get(f.keys.size() - 1));
        assertNull(f.bridge.withheldLeaseId(), "new lease clears the old withheld lease after refresh");
    }

    @Test
    void syntheticPhysicalEchoesAreIgnoredAndNonAutoControlsAreNeverModified() {
        InputBridgeFixture active = InputBridgeFixture.acquired();
        active.world(5L);
        assertTrue(active.bridge.send(active.key(5, 10), active.control));
        PlayerTakeoverController takeover = new PlayerTakeoverController(active.control, active.bridge,
                active.diagnostics);
        takeover.onPhysicalInput(new InputEvent(5L, InputKind.KEY, com.gtnhrts.rts.api.nav.InputOwner.WORLD, 42, 0,
                0, 0, true));
        assertEquals(ControlOwner.AUTO, active.control.owner());
        assertTrue(active.bridge.pressedKeys().contains(10));
        assertEquals(java.util.List.of("+10"), active.keys);

        for (ControlOwner expected : java.util.List.of(ControlOwner.PAUSED, ControlOwner.PLAYER,
                ControlOwner.WAITING_PLAYER, ControlOwner.STOPPED)) {
            InputBridgeFixture f = InputBridgeFixture.acquired();
            switch (expected) {
                case PAUSED -> f.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
                case PLAYER -> f.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
                case WAITING_PLAYER -> f.control.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 2L);
                case STOPPED -> f.control.requestEmergencyStop(2L);
                default -> throw new AssertionError();
            }
            PlayerControl.Reason beforeReason = f.control.reason();
            long beforeSince = f.control.sinceTick();
            new PlayerTakeoverController(f.control, f.bridge, f.diagnostics)
                    .onPhysicalInput(f.physical(3L, InputKind.KEY, 42, 0));
            assertEquals(expected, f.control.owner());
            assertEquals(beforeReason, f.control.reason());
            assertEquals(beforeSince, f.control.sinceTick());
            assertTrue(f.keys.isEmpty());
            assertTrue(f.buttons.isEmpty());
        }
    }

    @Test
    void automatedWindowEscapeUsesGuiOpenSemanticsAndNeverClosesOrResumesAnything() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5L);
        assertTrue(f.bridge.send(f.key(5, 10), f.control));
        PlayerTakeoverController takeover = new PlayerTakeoverController(f.control, f.bridge, f.diagnostics,
                new ImeYieldPolicy(), event -> event.kind() == InputKind.KEY && event.keyCode() == 256);
        takeover.onPhysicalInput(f.physical(6L, InputKind.KEY, 256, 0));
        assertEquals(ControlOwner.WAITING_PLAYER, f.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, f.control.reason());
        assertEquals(6L, f.control.sinceTick());
        assertTrue(f.bridge.registry().isEmpty());
        assertEquals(java.util.List.of("+10", "-10"), f.keys);
        assertFalse(f.keys.contains("+256"));

        InputBridgeFixture paused = InputBridgeFixture.acquired();
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        new PlayerTakeoverController(paused.control, paused.bridge, paused.diagnostics, new ImeYieldPolicy(),
                event -> event.kind() == InputKind.KEY && event.keyCode() == 256)
                .onPhysicalInput(paused.physical(3L, InputKind.KEY, 256, 0));
        assertEquals(ControlOwner.PAUSED, paused.control.owner());
        assertEquals(PlayerControl.Reason.USER_PAUSE, paused.control.reason());
    }
}
