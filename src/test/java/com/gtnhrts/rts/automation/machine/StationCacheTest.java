package com.gtnhrts.rts.automation.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StationCacheTest {

    private static final Observation LIVE = new Observation(20L, 10L, "world.live",
            Confidence.OBSERVED);

    @Test
    void scannerCacheHitsOnlyForTheExactRevisionTickScopeAndCatalogRevision() {
        MachineCatalogEntry crafting = MachineCatalogTable.catalog().byId("crafting.table")
                .orElseThrow();
        MachineCatalog catalogV1 = new MachineCatalog("cache.catalog", 1L, List.of(crafting));
        MachineCatalog catalogV2 = new MachineCatalog("cache.catalog", 2L, List.of(crafting));
        MutableQuery query = new MutableQuery(snapshot(10L, 20L, 0));
        StationScanner scanner = new StationScanner(query, pos -> {
            throw new AssertionError("block station must not probe");
        });
        ViewScope scopeA = new ViewScope(0, new WorldPos(0, new BlockPos(0, 64, 0)), 1);
        StationScanContext firstContext = StationScanContext.of(scopeA, 20L, catalogV1);

        StationScanResult first = scanner.scan(firstContext);
        assertFalse(first.cacheHit());
        assertEquals(1, first.snapshot().stations().size());
        StationSnapshot firstSnapshot = first.snapshot();
        StationScanResult second = scanner.scan(firstContext);
        assertTrue(second.cacheHit());
        assertSame(firstSnapshot, second.snapshot());
        assertEquals(2, query.calls);

        query.world = snapshot(10L, 21L, 0);
        StationScanResult tickChanged = scanner.scan(StationScanContext.of(scopeA, 21L, catalogV1));
        assertFalse(tickChanged.cacheHit());
        assertEquals(21L, tickChanged.snapshot().tick());

        query.world = snapshot(11L, 21L, 0);
        StationScanResult revisionChanged = scanner.scan(StationScanContext.of(scopeA, 21L, catalogV1));
        assertFalse(revisionChanged.cacheHit());
        assertEquals(11L, revisionChanged.snapshot().worldRevision());

        ViewScope scopeB = new ViewScope(0, new WorldPos(0, new BlockPos(1, 64, 0)), 1);
        query.world = snapshot(11L, 21L, 1);
        StationScanResult scopeChanged = scanner.scan(StationScanContext.of(scopeB, 21L, catalogV1));
        assertFalse(scopeChanged.cacheHit());
        assertEquals(1, scopeChanged.snapshot().stations().get(0).pos().pos().x());

        StationScanResult catalogChanged = scanner.scan(StationScanContext.of(scopeB, 21L, catalogV2));
        assertFalse(catalogChanged.cacheHit());
        assertEquals(6, query.calls);
        assertTrue(scanner.cache().get(new StationCacheKey(10L, 20L,
                StationCacheKey.scopeKey(scopeA), 1L)).isEmpty());
        assertEquals(StationSnapshotCache.CAPACITY, scanner.cache().size());
    }

    @Test
    void cacheHoldsFourEntriesUsesFifoEvictionAndSupportsInvalidation() {
        StationSnapshotCache cache = new StationSnapshotCache();
        StationCacheKey key1 = new StationCacheKey(1L, 10L, "scopeA", 1L);
        StationCacheKey key2 = new StationCacheKey(2L, 10L, "scopeA", 1L);
        StationCacheKey key3 = new StationCacheKey(3L, 10L, "scopeA", 1L);
        StationCacheKey key4 = new StationCacheKey(4L, 10L, "scopeA", 1L);
        StationCacheKey key5 = new StationCacheKey(5L, 10L, "scopeB", 1L);
        cache.put(key1, stationSnapshot(1L, 10L));
        cache.put(key2, stationSnapshot(2L, 10L));
        cache.put(key3, stationSnapshot(3L, 10L));
        cache.put(key4, stationSnapshot(4L, 10L));
        assertEquals(4, cache.size());
        cache.put(key5, stationSnapshot(5L, 10L));
        assertEquals(4, cache.size());
        assertTrue(cache.get(key1).isEmpty());
        assertTrue(cache.get(key2).isPresent());
        assertTrue(cache.get(key5).isPresent());

        StationSnapshot replacement = stationSnapshot(2L, 99L);
        cache.put(key2, replacement);
        assertSame(replacement, cache.get(key2).orElseThrow());
        assertEquals(4, cache.size());
        cache.invalidate(key2);
        assertTrue(cache.get(key2).isEmpty());
        assertEquals(3, cache.size());
        cache.invalidateScope("scopeA");
        assertEquals(1, cache.size());
        Optional<StationSnapshot> remaining = cache.get(key5);
        assertTrue(remaining.isPresent());
        assertEquals(5L, remaining.get().worldRevision());
        cache.clear();
        assertEquals(0, cache.size());
        assertTrue(cache.get(key5).isEmpty());
    }

    @Test
    void cacheKeyEqualityIncludesEveryComponentAndRejectsInvalidValues() {
        StationCacheKey base = new StationCacheKey(1L, 2L, "scope", 3L);
        assertEquals(base, new StationCacheKey(1L, 2L, "scope", 3L));
        assertNotEquals(base, new StationCacheKey(9L, 2L, "scope", 3L));
        assertNotEquals(base, new StationCacheKey(1L, 9L, "scope", 3L));
        assertNotEquals(base, new StationCacheKey(1L, 2L, "other", 3L));
        assertNotEquals(base, new StationCacheKey(1L, 2L, "scope", 9L));
        assertThrows(IllegalArgumentException.class, () -> new StationCacheKey(-1L, 0L, "scope", 0L));
        assertThrows(IllegalArgumentException.class, () -> new StationCacheKey(0L, -1L, "scope", 0L));
        assertThrows(IllegalArgumentException.class, () -> new StationCacheKey(0L, 0L, "", 0L));
        assertThrows(IllegalArgumentException.class, () -> new StationCacheKey(0L, 0L, "scope", -1L));
        assertEquals("0@1,64,-2/r3", StationCacheKey.scopeKey(
                new ViewScope(0, new WorldPos(0, new BlockPos(1, 64, -2)), 3)));
    }

    private static BlockView block(int x) {
        return new BlockView(new BlockPos(x, 64, 0), "minecraft:crafting_table", "m0", true,
                false, false, false, false, false, Set.of(), LIVE);
    }

    private static WorldSnapshot snapshot(long revision, long tick, int blockX) {
        Observation observation = new Observation(tick, revision, "world.live",
                Confidence.OBSERVED);
        WorldPos feet = new WorldPos(0, new BlockPos(0, 64, 0));
        PlayerView player = new PlayerView(feet, feet, BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, 0, tick, observation, player, List.of(block(blockX)),
                List.of());
    }

    private static StationSnapshot stationSnapshot(long revision, long tick) {
        Observation observation = new Observation(tick, revision, "world.live",
                Confidence.OBSERVED);
        return new StationSnapshot(revision, tick, observation, List.of(), List.of(), false);
    }

    private static final class MutableQuery implements WorldQuery {
        private WorldSnapshot world;
        private int calls;

        private MutableQuery(WorldSnapshot world) {
            this.world = world;
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            calls++;
            return world;
        }

        @Override
        public long revision() {
            return world.revision();
        }
    }
}
