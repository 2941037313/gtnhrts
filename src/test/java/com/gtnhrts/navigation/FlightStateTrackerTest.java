package com.gtnhrts.navigation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FlightStateTrackerTest {
    @Test void firstAltitudeCorrectionRemembersTheLaunchDoubleTap() {
        var jump = new TakeoffInput.InFlightJump();
        assertTrue(jump.launch(31, 1, false));
        assertFalse(jump.launch(32, 2, false));
        assertTrue(jump.launch(33, 3, false));
        assertTrue(jump.launch(34, 4, true));
        assertTrue(jump.apply(35, true));
        assertFalse(jump.apply(36, false));
        assertFalse(jump.apply(37, true));
        assertTrue(jump.apply(41, true));
    }
    @Test void flightSearchHasOnlyOneGroundFallbackAndNeverRetriesFailedLandings() {
        assertTrue(NavigationEngine.retryOnFoot(true, false, false));
        assertFalse(NavigationEngine.retryOnFoot(true, false, true));
        assertFalse(NavigationEngine.retryOnFoot(true, true, false));
        assertFalse(NavigationEngine.retryOnFoot(false, false, false));
    }

    @Test
    void automaticTakeoffProducesExactlyTwoPressesEvenAfterAHeldJump() {
        boolean previous = true;
        int presses = 0;
        for (int tick = 0; tick < 12; tick++) {
            boolean down = TakeoffInput.jumpDown(tick, false);
            if (!previous && down) {
                assertEquals(presses == 0 ? 1 : 3, tick);
                presses++;
            }
            previous = down;
        }
        assertEquals(2, presses);
        assertTrue(TakeoffInput.jumpDown(2, true));
    }

    @Test
    void standingJumpingAndFallingDoNotStartFlightWithAnEnabledQuantumJetpack() {
        FlightStateTracker tracker = new FlightStateTracker();
        assertFalse(tracker.sample(0, true, false, true, true, false, false, 0.0));
        double[] velocities = {0.42, 0.33, 0.25, 0.16, 0.08, 0.0, -0.08, -0.16, -0.24};
        for (int i = 0; i < velocities.length; i++) {
            assertFalse(tracker.sample(i + 1, false, false, true, true, true, false, velocities[i]));
        }
    }

    @Test
    void genuineThrustEnablesFlightUntilLandingOrEquipmentSwitchOff() {
        FlightStateTracker tracker = new FlightStateTracker();
        assertFalse(tracker.sample(0, true, false, true, false, true, false, 0.0));
        assertFalse(tracker.sample(1, false, false, true, false, true, false, 0.2));
        assertTrue(tracker.sample(2, false, false, true, false, true, false, 0.3));
        assertTrue(tracker.sample(3, false, false, true, false, false, false, -0.1));
        assertFalse(tracker.sample(4, true, false, true, false, false, false, 0.0));
        assertFalse(tracker.sample(5, false, false, true, false, true, false, 0.2));
        assertTrue(tracker.sample(6, false, false, true, false, true, false, 0.3));
        assertFalse(tracker.sample(7, false, false, false, false, false, false, 0.1));
    }

    @Test
    void passiveHoverCanBeRecognizedButPathingJumpCannotPromoteItself() {
        FlightStateTracker tracker = new FlightStateTracker();
        assertFalse(tracker.sample(0, true, false, false, false, false, true, 0.0));
        for (int tick = 1; tick < 6; tick++) {
            assertFalse(tracker.sample(tick, false, false, true, true, false, false, 0.0));
        }
        assertFalse(tracker.sample(6, true, false, true, true, false, false, 0.0));
        assertFalse(tracker.sample(7, false, false, true, true, false, false, 0.0));
        assertTrue(tracker.sample(8, false, false, true, true, false, false, 0.0));
    }

    @Test
    void vanillaFlightSwitchIsObservedImmediatelyInAir() {
        FlightStateTracker tracker = new FlightStateTracker();
        assertFalse(tracker.sample(0, true, true, false, false, false, false, 0.0));
        assertTrue(tracker.sample(1, false, true, false, false, false, false, 0.0));
        assertFalse(tracker.sample(2, false, false, false, false, false, false, -0.1));
    }
}
