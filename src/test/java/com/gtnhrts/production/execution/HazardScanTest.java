package com.gtnhrts.production.execution;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HazardScanTest {
    @Test void referenceAndInPlaceItemMetaCountAndTagChangesInvalidateOnlyThatSlot() {
        var calls = new AtomicInteger();
        var cache = new HazardScan<int[]>(int[]::clone, Arrays::equals, s -> {
            calls.incrementAndGet();
            return s[3] != 0;
        });
        int[][] bag = {{1, 0, 1, 0}, null, {2, 0, 1, 0}};
        cache.scan(bag);
        long initial = cache.revision();
        for (int i = 0; i < 50; i++) cache.scan(bag);
        assertEquals(initial, cache.revision());
        assertEquals(2, calls.get());
        for (int i = 0; i < 4; i++) {
            bag[0][i]++;
            cache.scan(bag);
            assertEquals(initial + i + 1, cache.revision());
            assertEquals(i == 3, cache.hazardous(0));
        }
        bag[0] = bag[0].clone();
        cache.scan(bag);
        assertEquals(7, calls.get());
        bag[0] = null;
        cache.scan(bag);
        assertFalse(cache.hazardous(0));
        assertEquals(initial + 6, cache.revision());
    }
}
