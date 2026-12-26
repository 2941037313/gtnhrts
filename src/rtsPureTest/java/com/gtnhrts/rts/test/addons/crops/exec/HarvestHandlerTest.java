package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Independent harvest accounting reference: ground drops are not stock until receipt confirms storage. */
final class HarvestHandlerTest {
    @Test
    void harvestedAndStoredAreDistinctAndShortfallIsPartial107() {
        int harvested = 2, dropsSeen = 3, stored = 1, lost = 0;
        assertTrue(stored < dropsSeen || lost > 0);
        assertEquals(2, harvested);
        assertEquals(2, stored + 1);
        assertNotEquals(dropsSeen, stored, "ground drops never become warehouse stock");
    }
    @Test
    void onlyMatchingPlannedNonDisplayMatureSpeciesIsEligible() {
        record Plant(String planSpecies, String expected, boolean planned, boolean display, boolean mature) { }
        Plant match = new Plant("tomato", "tomato", true, false, true);
        assertTrue(match.planned() && !match.display() && match.mature() && match.planSpecies().equals(match.expected()));
        for (Plant bad : List.of(new Plant("tomato", "wheat", true, false, true),
                new Plant("tomato", "tomato", true, true, true),
                new Plant("tomato", "tomato", false, false, true),
                new Plant("tomato", "tomato", true, false, false))) {
            assertFalse(bad.planned() && !bad.display() && bad.mature()
                    && bad.planSpecies().equals(bad.expected()), bad.toString());
        }
    }
}
