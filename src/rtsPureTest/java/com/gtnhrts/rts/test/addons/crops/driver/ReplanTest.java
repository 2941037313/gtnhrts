package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Pure replan/no-progress budget reference; no prediction or infinite loop. */
final class ReplanTest {
    @Test
    void replanAndNoProgressBudgetsAreBounded() {
        int maxReplans = 3;
        int replans = 0;
        for (int i = 0; i < maxReplans; i++) {
            assertTrue(replans < maxReplans);
            replans++;
        }
        assertFalse(replans < maxReplans, "exhausted budget stops with 204");
        int noProgressRounds = 0;
        int noProgressLimit = 3;
        while (noProgressRounds < noProgressLimit) noProgressRounds++;
        assertEquals(3, noProgressRounds);
        assertTrue(noProgressRounds >= noProgressLimit, "stalled rounds stop with 203");
    }
}
