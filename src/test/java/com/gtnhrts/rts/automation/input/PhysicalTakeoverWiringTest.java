package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Physical world input observed by the Forge host path yields AUTO to the player in the same tick,
 * releases all synthetic state and never resumes by itself. After an explicit player re-arm a new
 * P019 lease is required (old lease stays withheld); replay of old events stays impossible.
 */
final class PhysicalTakeoverWiringTest {

    @Test
    void physicalMovementKeyYieldsReleasesSyntheticAndNeverAutoResumes() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));
        assertEquals(List.of("+17"), h.keys);
        assertTrue(h.live.bridge().pressedKeys().contains(InputWiringHarness.KEY_FORWARD));
        assertEquals(InputWiringHarness.WORLD_REVISION, h.revision);
        assertTrue(h.diagnostics().errors().isEmpty(), "healthy guarded send must not record errors");

        // Physical W press observed by the Forge host while AUTO: yield + release in the same tick.
        assertTrue(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_FORWARD, true, false));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, h.control.reason());
        assertEquals(2L, h.control.sinceTick());
        assertNull(h.control.state().lease(), "P019 drops the AUTO lease when the player takes over");
        assertTrue(h.live.bridge().registry().isEmpty());
        assertEquals(List.of("+17", "-17"), h.keys);
        assertTrue(h.buttons.isEmpty());
        assertEquals(List.of("+17", "-17"), h.keys, "physical W is observed, never synthesized");
        assertEquals(h.lease.leaseId(), h.live.bridge().withheldLeaseId(),
                "old AUTO lease is withheld until P019 rechecks");

        // Next ticks: route stays fresh/WORLD, but nothing is held and control is PLAYER.
        h.tick(2L);
        h.tick(3L);
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertTrue(h.live.lastVerdict().allowed(), "idle guard tick is not needed and records no conflict");

        // Synthetic input stays blocked while the player owns control.
        assertFalse(h.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.YIELDED, h.lastError().code());
        assertEquals("player", h.lastError().reason());
        assertEquals(List.of("+17", "-17"), h.keys, "blocked send never reaches the sink");
        assertEquals(ControlOwner.PLAYER, h.control.owner(), "bridge never re-acquires control");

        // Explicit player re-arm (W7 P-key / UI start path) + P019 recheck grants a fresh lease.
        if (!h.live.rearmAfterPlayer(4L)) {
            throw new AssertionError("explicit re-arm must move PLAYER back to AUTO");
        }
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertNull(h.control.state().lease());
        com.gtnhrts.rts.api.nav.ControlLease renewed = h.control.acquireAuto(InputWiringHarness.TASK, 4L);
        assertNotNull(renewed);
        assertTrue(renewed.leaseId() > h.lease.leaseId(), "P019 recheck issues a new lease id");
        h.tick(5L);
        assertTrue(h.live.lastVerdict().allowed());
        assertNull(h.live.bridge().withheldLeaseId(), "new lease clears the withheld old lease");
        assertTrue(h.pressSyntheticKey(5L, InputWiringHarness.KEY_LEFT));
        assertEquals("+30", h.keys.get(h.keys.size() - 1));
        assertEquals(ControlOwner.AUTO, h.control.owner());
    }

    @Test
    void physicalMouseButtonYieldsButOtherButtonsAndCameraNudgesDoNotByDefault() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));

        assertFalse(h.adapter.onPhysicalMouseButton(2L, 2, true), "middle click is not manual movement/mouse");
        assertFalse(h.adapter.onPhysicalMouseMove(2L, 12.0d, -8.0d), "camera motion is opt-in only");
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(List.of("+17"), h.keys);

        assertTrue(h.adapter.onPhysicalMouseButton(2L, 0, true));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, h.control.reason());
        assertEquals(List.of("+17", "-17"), h.keys);
        assertTrue(h.buttons.isEmpty(), "physical click never synthesizes a mouse button");
        assertTrue(h.live.bridge().registry().isEmpty());

        // The matching physical release is observed but changes nothing once control is PLAYER.
        assertTrue(h.adapter.onPhysicalMouseButton(2L, 0, false));
        assertTrue(h.adapter.onPhysicalMouseButton(2L, 1, true));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(2L, h.control.sinceTick());
        assertEquals(List.of("+17", "-17"), h.keys);
        assertTrue(h.buttons.isEmpty());
    }

    @Test
    void optedInCameraMotionYieldsOnlyForFiniteNonZeroDeltas() {
        InputWiringHarness h = new InputWiringHarness(true).acquired();
        h.tick(1L);
        assertFalse(h.adapter.onPhysicalMouseMove(2L, 0.0d, 0.0d));
        assertFalse(h.adapter.onPhysicalMouseMove(2L, Double.NaN, 1.0d));
        assertFalse(h.adapter.onPhysicalMouseMove(2L, 1.0d, Double.POSITIVE_INFINITY));
        assertEquals(ControlOwner.AUTO, h.control.owner());

        assertTrue(h.adapter.onPhysicalMouseMove(2L, 4.5d, -2.0d));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, h.control.reason());
        assertTrue(h.keys.isEmpty(), "camera takeover synthesizes nothing");
        assertTrue(h.buttons.isEmpty());
    }

    @Test
    void nonAutoOwnersAreNeverModifiedByPhysicalInput() {
        for (ControlOwner expected : List.of(ControlOwner.PAUSED, ControlOwner.PLAYER, ControlOwner.WAITING_PLAYER,
                ControlOwner.STOPPED)) {
            InputWiringHarness h = new InputWiringHarness().acquired();
            h.tick(1L);
            switch (expected) {
                case PAUSED -> h.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
                case PLAYER -> h.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
                case WAITING_PLAYER -> h.control.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 2L);
                case STOPPED -> h.control.requestEmergencyStop(2L);
                default -> throw new AssertionError();
            }
            PlayerControl.Reason beforeReason = h.control.reason();
            long beforeSince = h.control.sinceTick();
            // Forwarded as an observation, but P044 only yields when the owner is AUTO.
            assertTrue(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_FORWARD, true, false), expected.name());
            assertTrue(h.adapter.onPhysicalMouseButton(2L, 0, true), expected.name());
            h.tick(2L);
            assertEquals(expected, h.control.owner(), expected.name());
            assertEquals(beforeReason, h.control.reason(), expected.name());
            assertEquals(beforeSince, h.control.sinceTick(), expected.name());
            assertTrue(h.keys.isEmpty(), expected.name());
            assertTrue(h.buttons.isEmpty(), expected.name());
            if (expected == ControlOwner.PAUSED || expected == ControlOwner.STOPPED) {
                assertFalse(h.live.rearmAfterPlayer(3L), "PAUSED/STOPPED cannot be re-armed this way");
                assertEquals(expected, h.control.owner());
            } else {
                assertTrue(h.live.rearmAfterPlayer(3L), "explicit re-arm accepts PLAYER/WAITING_PLAYER");
                assertEquals(ControlOwner.AUTO, h.control.owner());
            }
        }
    }
}
