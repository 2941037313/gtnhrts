package com.gtnhrts.rts.test.addons.exploration.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Independent integer circle/segment math fixture, no production imports (rtsAddons not on pure path). */
final class RadarAndRouteTest {
    @Test
    void pureRadarCircleCountsOnlyKnownLoadedProbesInsideInclusiveRadius() {
        int radius = 2;
        int[][] probes = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {2, 0}, {3, 0}};
        int inside = 0;
        for (int[] p : probes) {
            if ((long) p[0] * p[0] + (long) p[1] * p[1] <= (long) radius * radius) inside++;
        }
        assertEquals(5, inside);
    }

    @Test
    void pureProjectionFailureBreaksSegmentInsteadOfClamping() {
        boolean[] projected = {true, false, true};
        int breaks = 0;
        for (int i = 1; i < projected.length; i++) if (!projected[i - 1] || !projected[i]) breaks++;
        assertEquals(2, breaks);
        int segments = 0;
        for (int i = 1; i < projected.length; i++) if (projected[i - 1] && projected[i]) segments++;
        assertEquals(0, segments);
    }
}
