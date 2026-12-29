package com.gtnhrts.features.mining.automation;

import com.gtnhrts.world.BlockPos3;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static com.gtnhrts.features.mining.automation.VeinSurveyCycle.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

class VeinSurveyCycleTest {
    private static final MiningArea BOX = new MiningArea(0, 4, 0, 4, 30, 38);

    @Test
    void expandsAfterEmptyPredictionAndRecoversSingleOffsetOre() {
        VeinSurveyCycle cycle = new VeinSurveyCycle(17);
        BlockPos3 offset = new BlockPos3(-6, 50, 1);
        OrePocketSurvey.Probe actual = (x, y, z) -> offset.equals(new BlockPos3(x, y, z));
        OrePocketSurvey first = cycle.start(BOX, false);
        assertTrue(first.scan(4096, actual));
        assertEquals(EXPAND, cycle.afterScan(first.count(), false, 17));
        OrePocketSurvey second = cycle.start(BOX, false);
        while (!second.scan(4096, actual)) {}
        assertEquals(MINE, cycle.afterScan(second.count(), false, 17));
        assertEquals(offset, second.planRoute(offset.up()).current());
        cycle.routeFinished();
        assertEquals(COMPLETE, cycle.afterScan(0, false, 18));
        assertEquals(1, cycle.mined(18));
    }

    @Test
    void onlyFollowsConnectedOreOutsideTheBoxAndRespectsTickBudget() {
        OrePocketSurvey survey = new OrePocketSurvey(0, 1, 0, 1, 30, 30);
        Set<BlockPos3> seen = new HashSet<>();
        OrePocketSurvey.Probe probe = (x, y, z) -> {
            assertTrue(y >= 1 && y <= 254);
            assertTrue(seen.add(new BlockPos3(x, y, z)));
            return x == z && y == 30 + x && x >= 0;
        };
        while (true) {
            int before = seen.size();
            boolean done = survey.scan(3, probe);
            assertTrue(seen.size() - before <= 3);
            if (done) break;
        }
        assertEquals(9, survey.count());
        assertEquals(new BlockPos3(8, 38, 8), survey.planRoute(new BlockPos3(0, 30, 0)).current());
    }

    @Test
    void noOreOrMissingChunksNeverCountAsAnExhaustedVein() {
        VeinSurveyCycle cycle = new VeinSurveyCycle(30);
        assertEquals(EXPAND, cycle.afterScan(0, false, 30));
        assertEquals(UNLOADED, cycle.afterScan(0, true, 30));
        assertEquals(EMPTY, cycle.afterScan(0, false, 30));
    }

    @Test
    void routeWithOnlyStoneBrokenRechecksAndStopsIfStillStuck() {
        VeinSurveyCycle cycle = new VeinSurveyCycle(12);
        assertEquals(MINE, cycle.afterScan(1, false, 12));
        cycle.routeFinished();
        assertEquals(MINE, cycle.afterScan(1, false, 12));
        cycle.routeFinished();
        assertEquals(NO_PROGRESS, cycle.afterScan(1, false, 12));
        assertEquals(NO_PROGRESS, cycle.afterScan(0, false, 12));
    }

    @Test
    void variableHeightRecheckFindsNewOreAndDoesNotFinishOnPartialScan() {
        VeinSurveyCycle cycle = new VeinSurveyCycle(0);
        assertEquals(MINE, cycle.afterScan(2, false, 0));
        cycle.routeFinished();
        OrePocketSurvey survey = cycle.start(BOX, true);
        while (!survey.scan(4096, (x, y, z) -> x == 1 && z == 1 && y == 178)) {}
        assertEquals(1, survey.count());
        assertEquals(MINE, cycle.afterScan(survey.count(), false, 2));
        cycle.routeFinished();
        assertEquals(UNLOADED, cycle.afterScan(0, true, 3));
        assertEquals(COMPLETE, cycle.afterScan(0, false, 3));
    }
}
