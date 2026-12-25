package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class FormationCacheTest {
    private static FormationCacheKey key(int rev) {
        return new FormationCacheKey("gt.ebf", 0, new GridPos(11, 64, 20), rev, "5.09.46.0", "", "gt.ebf");
    }
    private static FormationResult result(FormationState state) {
        return new FormationResult(state, new GridPos(11, 64, 20), List.of(), "fixture");
    }
    @Test
    void onlyFormedAndIncompleteCacheAndUnknownNeverDoes() {
        FormationCache cache = new FormationCache();
        assertTrue(cache.put(key(7), result(FormationState.FORMED)));
        assertTrue(cache.put(key(8), result(FormationState.INCOMPLETE)));
        assertFalse(cache.put(key(9), result(FormationState.UNKNOWN)));
        assertEquals(2, cache.size());
        assertEquals(FormationState.FORMED, cache.get(key(7)).orElseThrow().state());
        assertEquals(FormationState.INCOMPLETE, cache.get(key(8)).orElseThrow().state());
        assertTrue(cache.get(key(9)).isEmpty());
        cache.invalidate(key(7));
        assertEquals(1, cache.size());
        cache.clear();
        assertEquals(0, cache.size());
    }
    @Test
    void differentRevisionVersionMachineOrDimensionMissAndCapacityIsBoundedLru() {
        FormationCache cache = new FormationCache();
        FormationCacheKey base = key(7);
        assertNotEquals(base, new FormationCacheKey("gt.ebf", 0, new GridPos(11, 64, 20), 8, "5.09.46.0", "", "gt.ebf"));
        assertNotEquals(base, new FormationCacheKey("gt.ebf", 0, new GridPos(11, 64, 20), 7, "5.09.45.2", "", "gt.ebf"));
        assertNotEquals(base, new FormationCacheKey("gt.ebf", 0, new GridPos(11, 64, 20), 7, "5.09.46.0", "", "gt.vacuum_freezer"));
        assertNotEquals(base, new FormationCacheKey("gt.ebf", 1, new GridPos(11, 64, 20), 7, "5.09.46.0", "", "gt.ebf"));
        for (int i = 0; i < FormationCache.CAPACITY; i++) assertTrue(cache.put(key(1000 + i), result(FormationState.FORMED)));
        assertEquals(FormationCache.CAPACITY, cache.size());
        // Access key 1000 makes it recently used, then insert one more evicts the least-recently used key 1001.
        assertTrue(cache.get(key(1000)).isPresent());
        assertTrue(cache.put(key(5000), result(FormationState.FORMED)));
        assertEquals(FormationCache.CAPACITY, cache.size());
        assertTrue(cache.get(key(1000)).isPresent());
        assertTrue(cache.get(key(1001)).isEmpty());
        assertTrue(cache.get(key(5000)).isPresent());
    }
}
