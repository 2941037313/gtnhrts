package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JourneyMapMarkersTest {
    @Test void sameCoordinatesCannotCollideAcrossDimensionsEvenAfterHeightCorrection() {
        String label = "? Village";
        assertEquals("RTS ? Village", JourneyMapMarkers.waypointName(0, label, false));
        for (int dimension : new int[]{99, -1, 29}) {
            String pending = JourneyMapMarkers.waypointName(dimension, label, true);
            String corrected = JourneyMapMarkers.waypointName(dimension, label, false);
            assertEquals(corrected, pending.replace("RTS ~ ", "RTS ? "));
            assertNotEquals(corrected, JourneyMapMarkers.waypointName(0, label, false));
            assertNotEquals(pending, JourneyMapMarkers.waypointName(0, label, true));
        }
    }
}
