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

    @Test void finalDescentKeepsTheGoalLayerOnlyAboveARealSupport() {
        for (double surface : new double[]{63.50, 63.875, 64}) {
            double y = 64.9, v = 0;
            for (int tick = 0; tick < 12 && y > surface; tick++) {
                int layer = FlightMotion.landingLayer(y, h -> h == 64 ? surface : Double.NaN);
                assertEquals(64, layer);
                var lift = FlightMotion.nativeLift(layer - y, v, true);
                if (lift == DESCEND) v -= .15;
                y = Math.max(surface, y + v);
                v *= .6;
            }
            assertEquals(surface, y);
        }
        assertEquals(63, FlightMotion.landingLayer(63.75, h -> Double.NaN));
        assertEquals(63, FlightMotion.landingLayer(63.75, h -> 63.875));
        assertEquals(63, FlightMotion.landingLayer(63.35, h -> 63.5));
    }

    @Test void feetAlreadyCenteredDoNotTriggerForwardCircles() {
        assertEquals(0, FlightMotion.horizontal(0, 0, 0, 0, .05, true).forward());
        assertEquals(0, FlightMotion.horizontal(.12, .05, .02, .01, .05, true).forward());
        assertEquals(-90f, FlightMotion.horizontal(1, 0, 0, 0, .05, false).yaw());
        var brake = FlightMotion.horizontal(.10, 0, .32, 0, .05, true);
        assertEquals(-90f, brake.yaw());
        assertEquals(-1f, brake.forward());
        assertFalse(brake.sprint());
    }

    @Test void nativeFlightPredictsTheCoastWithoutAlternatingJumpAndSneak() {
        assertEquals(COAST, FlightMotion.nativeLift(0.38, 0.15, false));
        assertEquals(COAST, FlightMotion.nativeLift(-0.38, -0.15, false));
        assertEquals(DESCEND, FlightMotion.nativeLift(0, 0, true));
        assertEquals(DESCEND, FlightMotion.nativeLift(0, -0.2, true));
        assertEquals(COAST, FlightMotion.nativeLift(0, -0.32, true));
        for (int direction : new int[]{1, -1}) {
            double y = 0, v = 0;
            int presses = 0;
            boolean held = false;
            for (int tick = 0; tick < 60; tick++) {
                var lift = FlightMotion.nativeLift(12 * direction - y, v, false);
                if (lift != COAST && !held) presses++;
                held = lift != COAST;
                v += lift == ASCEND ? .15 : lift == DESCEND ? -.15 : 0;
                y += v;
                v *= .6;
            }
            assertEquals(1, presses);
            assertEquals(12 * direction, y, .2);
        }
    }

    @Test void descentDoesNotPulseOrReturnToCruiseAltitudeWhileCentering() {
        double velocity = 0;
        for (int i = 0; i < 24; i++) {
            assertEquals(DESCEND, FlightMotion.nativeLift(0, velocity, true));
            velocity = (velocity - .15) * .6;
        }
        assertFalse(FlightMotion.descending(false, false, .12, 0, .035, 0));
        assertTrue(FlightMotion.descending(true, false, .12, 0, .035, 0));
        assertFalse(FlightMotion.descending(true, false, .18, 0, -.035, 0));
        assertTrue(FlightMotion.descending(true, true, .86, 0, .24, 0));
        assertFalse(FlightMotion.descending(true, true, 1.2, 0, 0, 0));
    }

    @Test void fastGearBrakesEarlierAndFallingThrustPackNeverCoastsIntoADive() {
        assertTrue(FlightMotion.horizontal(5, 0, .35, 0, .05, true).sprint());
        var fast = FlightMotion.horizontal(5, 0, 1.2, 0, .02, true);
        assertFalse(fast.sprint());
        assertTrue(fast.forward() < 0);
        assertFalse(FlightMotion.horizontal(40, 0, .35, 0, .05, false).sprint());
        assertEquals(ASCEND, FlightMotion.vertical(-5, -.33, false, false));
        assertFalse(FlightMotion.settled(.08, 0));
        assertFalse(FlightMotion.centered(.16, 0, -.024, 0));
    }

    @Test void aCircleCannotResetTheProgressTimer() {
        var motion = new FlightMotion.Progress();
        for (int tick = 0; tick < 35; tick++) assertFalse(motion.stuck(0, 1 + 0.02 * Math.sin(tick)));
        assertTrue(motion.stuck(0, 1));
        assertFalse(motion.stuck(1, 2));
        for (int tick = 1; tick < 50; tick++) assertFalse(motion.stuck(1, 2 - 0.03 * tick));
    }
}
