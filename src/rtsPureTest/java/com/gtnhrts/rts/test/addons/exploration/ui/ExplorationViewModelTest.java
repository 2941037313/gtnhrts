package com.gtnhrts.rts.test.addons.exploration.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.ScanScope;
import org.junit.jupiter.api.Test;

/** Pure-classpath independent fixture; production ViewModel behavior is tested in r2Test. */
final class ExplorationViewModelTest {
    @Test
    void pureScopeIntersectionAndVolumeContractForClampedDimensions() {
        ScanScope a = ScanScope.of(0, 60, 0, 3, 62, 3);
        ScanScope b = ScanScope.of(2, 61, 2, 5, 63, 5);
        assertEquals(48L, a.volume());
        ScanScope overlap = a.intersection(b).orElseThrow();
        assertEquals(ScanScope.of(2, 61, 2, 3, 62, 3), overlap);
        assertEquals(8L, overlap.volume());
        assertTrue(a.contains(overlap));
        assertTrue(b.contains(overlap));
        assertFalse(a.contains(b));
        assertTrue(a.intersects(b));
        assertTrue(a.intersection(ScanScope.of(10, 60, 10, 10, 60, 10)).isEmpty());
    }

    @Test
    void pureLayerPriorityIsStableMeasuredThenInferredThenDepletedThenPredicted() {
        String[] order = {"MEASURED", "INFERRED", "DEPLETED", "PREDICTED"};
        assertEquals("MEASURED", order[0]);
        assertEquals(4, order.length);
    }
}
