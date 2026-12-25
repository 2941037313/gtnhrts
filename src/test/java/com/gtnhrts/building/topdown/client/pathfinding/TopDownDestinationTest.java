package com.gtnhrts.building.topdown.client.pathfinding;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TopDownDestinationTest {
    @Test void collisionTopsAreWorldCoordinatesAndLowerSlabsUseFeetHeight() {
        assertEquals(65.0, TopDownDestination.surface(64, 65.0, 64));
        assertEquals(64.5, TopDownDestination.surface(64, 64.5, Double.NaN));
        assertEquals(64, TopDownDestination.surface(64, Double.NaN, 64));
        assertEquals(64, TopDownDestination.surface(64, Double.NaN, Double.NaN));
        assertEquals(new TopDownDestination(65, true),
                TopDownDestination.resolve(64, 64.5, 1, 76, true, true, false));
    }

    @Test void singleClickFliesAtCurrentHeightOrClimbsToAHigherPlatform() {
        assertEquals(new TopDownDestination(81, false),
                TopDownDestination.resolve(64, 65, 0, 81, true, true, true));
        assertEquals(new TopDownDestination(87, false),
                TopDownDestination.resolve(86, 87, 0, 81, true, true, false));
    }

    @Test void onlySupportedDestinationsCanRequestLanding() {
        assertEquals(new TopDownDestination(65, true),
                TopDownDestination.resolve(64, 65, 1, 78, true, true, false));
        assertEquals(new TopDownDestination(65, false),
                TopDownDestination.resolve(65, 65, 1, 78, true, false, true));
        assertEquals(new TopDownDestination(68, false),
                TopDownDestination.resolve(64, 65, 4, 78, true, true, true));
        assertTrue(TopDownDestination.resolve(64, 65, 0, 64, false, true, true).land());
    }
}
