package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SupplyVisitsTest {
    private final SupplyVisits visits = new SupplyVisits();
    private final SupplyVisits.Source source =
            new SupplyVisits.Source(ItemKey.of("test:steel"), new BlockPos3(1, 64, 5));

    @Test void aRestockReleasesTheLocationOnlyOnANewerReading() {
        visits.remember(source, 10, 0, 1, true);
        assertFalse(visits.retry(source, 9, 64));
        assertFalse(visits.retry(source, 11, 0));
        assertTrue(visits.retry(source, 12, 64));
        assertFalse(visits.retry(source, 13, 64));
    }

    @Test void repeatedTelemetryOfTheSameUnreachableSteelCannotCauseEndlessTrips() {
        visits.remember(source, 10, 64, 1, false);
        assertFalse(visits.retry(source, 10, 64));
        assertTrue(visits.retry(source, 11, 64));
        visits.remember(source, 12, 64, 1, false);
        assertFalse(visits.retry(source, 13, 64));
        assertTrue(visits.retry(source, 14, 72));
        visits.remember(source, 15, 72, 1, false);
        assertFalse(visits.retry(source, 16, 73));
        visits.deposited(source.pos());
        visits.remember(source, 17, 73, 1, false);
        assertTrue(visits.retry(source, 18, 73));
    }
}
