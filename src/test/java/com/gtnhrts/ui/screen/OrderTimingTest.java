package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ProductionTimeline;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderTimingTest {
    @Test void clockRoundsRemainingUpAndElapsedDown() {
        assertEquals("0:00", OrderTiming.duration(0));
        assertEquals("0:01", OrderTiming.duration(1));
        assertEquals("1:00", OrderTiming.duration(1199));
        assertEquals("1:01:01", OrderTiming.duration(73220));
        assertFalse(OrderTiming.duration(Long.MAX_VALUE).contains("-"));
        var step = new ProductionTimeline.Step(ProductionTimeline.State.ACTIVE, 21, 1201, 1180, 1, true, 0);
        assertEquals("0:01 / 1:01", OrderTiming.times(step));
        assertTrue(OrderTiming.status(step).contains("~1%"));
        assertEquals("≥0:08", OrderTiming.queue(160, true, true));
        assertFalse(OrderTiming.queue(0, true, false).contains("0:00"));
    }
}
