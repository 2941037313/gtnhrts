package com.gtnhrts.navigation.pathing;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.navigation.pathing.FlightMotion.Lift.*;
import static org.junit.jupiter.api.Assertions.*;

class FlightMotionTest {
    @Test void unsupportedAirGoalNeverDescendsToAnUnrequestedFloor() {
        assertFalse(FlightMotion.canLand(68, y -> y == 68, y -> y == 64, y -> true));
        assertFalse(FlightMotion.canLand(68, y -> true, y -> false, y -> true));
        assertFalse(FlightMotion.canLand(68, y -> true, y -> y == 64, y -> y != 66));
        assertTrue(FlightMotion.canLand(68, y -> y >= 64, y -> y == 64, y -> true));
        assertTrue(FlightMotion.canLand(64, y -> y == 64, y -> y == 64, y -> false));
    }

    @Test void hoverDescentAndFallingJetpackUseDifferentBrakingInputs() {
        assertEquals(ASCEND, FlightMotion.vertical(1, 0.1, true, false));
        assertEquals(COAST, FlightMotion.vertical(0.10, 0.30, true, false));
        assertEquals(DESCEND, FlightMotion.vertical(-0.5, 0, true, false));
        assertEquals(DESCEND, FlightMotion.vertical(0, 0, true, true));
        assertEquals(COAST, FlightMotion.vertical(0, 0, false, true));
        assertEquals(ASCEND, FlightMotion.vertical(-0.2, -0.40, false, true));
        assertTrue(FlightMotion.settled(0.01, -0.05));
        assertFalse(FlightMotion.settled(0.27, 0.0));
        assertFalse(FlightMotion.settled(0.01, 0.35));
    }

    @Test void feetAlreadyCenteredDoNotTriggerForwardCircles() {
        assertTrue(Float.isNaN(FlightMotion.steer(0, 0, 0, 0)));
        assertTrue(Float.isNaN(FlightMotion.steer(.12, .05, .02, .01)));
        assertEquals(-90f, FlightMotion.steer(1, 0, 0, 0));
        assertEquals(90f, FlightMotion.steer(.10, 0, .32, 0));
    }

    @Test void aCircleCannotResetTheProgressTimer() {
        var motion = new FlightMotion.Progress();
        for (int tick = 0; tick < 35; tick++) assertFalse(motion.stuck(0, 1 + 0.02 * Math.sin(tick)));
        assertTrue(motion.stuck(0, 1));
        assertFalse(motion.stuck(1, 2));
        for (int tick = 1; tick < 50; tick++) assertFalse(motion.stuck(1, 2 - 0.03 * tick));
    }
}
