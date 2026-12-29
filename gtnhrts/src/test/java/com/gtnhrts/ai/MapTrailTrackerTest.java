package com.gtnhrts.ai;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 地图「历史足迹」采样逻辑（纯 Java，无 Minecraft 运行时）。 */
class MapTrailTrackerTest {

    @Test
    void recordsOnlyWhenBlockChangesAndGapStartsNewSegment() {
        MapTrailTracker t = MapTrailTracker.get();
        t.clear();
        assertTrue(t.record(0, "world", 1, 64, 2, 1000L));
        assertFalse(t.record(0, "world", 1, 64, 2, 1300L), "same block is not a new point");
        assertTrue(t.record(0, "world", 2, 64, 2, 1600L));
        assertTrue(t.record(0, "world", 3, 64, 2, 2000L));

        List<MapTrailTracker.Point> pts = t.snapshot();
        assertEquals(3, pts.size());
        assertTrue(pts.get(0).start);
        assertFalse(pts.get(1).start);
        assertFalse(pts.get(2).start);

        // 空档超过 30s → 下一个点开启新的一段（页面上不连直线）
        assertTrue(t.record(0, "world", 30, 64, 40, 2000L + MapTrailTracker.SEGMENT_GAP_MS + 1));
        pts = t.snapshot();
        assertEquals(4, pts.size());
        assertTrue(pts.get(3).start);
    }

    @Test
    void dimensionOrWorldChangeResetsTrail() {
        MapTrailTracker t = MapTrailTracker.get();
        t.clear();
        t.record(0, "overworld", 1, 64, 2, 1000L);
        t.record(0, "overworld", 2, 64, 2, 1200L);
        assertEquals(2, t.size());

        t.record(0, "overworld_nether", 2, 64, 2, 1400L);
        assertEquals(1, t.size(), "world change clears the trail");

        t.record(-1, "overworld_nether", 5, 64, 5, 1600L);
        assertEquals(1, t.size(), "dimension change clears the trail");
    }

    @Test
    void trailIsCapped() {
        MapTrailTracker t = MapTrailTracker.get();
        t.clear();
        for (int i = 0; i < MapTrailTracker.MAX_POINTS + 50; i++) {
            t.record(0, "cap", i, 64, 0, 1000L + i);
        }
        assertEquals(MapTrailTracker.MAX_POINTS, t.size());
        assertEquals(MapTrailTracker.MAX_POINTS + 49, t.snapshot().get(MapTrailTracker.MAX_POINTS - 1).x);
    }
}
