package com.gtnhrts.rts.automation.storage.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** P036 provider/cache tests (boundaries 4, 6, 9, 10): grid revision, isolation over read-only API. */
final class Ae2TerminalProviderTest {

    private static StorageEntry storageEntry(Ae2TerminalIdentity identity, String item, long amount, long tick) {
        return new StorageEntry(new SlotRef(identity.storageId(), -1),
                Ae2GridIdentityTest.Fixtures.key(item), amount, Unit.COUNT, 0, Confidence.CONFIRMED, tick);
    }

    private static StorageSnapshot snapshot(Ae2TerminalIdentity identity, long tick, long revision,
            Confidence confidence, Source source, List<StorageEntry> entries) {
        return new StorageSnapshot(identity.storageId(), tick, revision, source, confidence, entries, List.of());
    }

    @Test
    void cacheAcceptsOnlyConfirmedAe2SnapshotsKeepsGridIsolationAndRejectsOldRevisions() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2TerminalIdentity a = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
        Ae2TerminalIdentity a2SameGrid = new Ae2TerminalIdentity(a.storageId(), a.grid(),
                Ae2GridIdentityTest.Fixtures.ITEM_B, 2L);
        Ae2TerminalIdentity b = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-2",
                Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
        Ae2GridKey gridB = new Ae2GridKey("world-A", "grid-2");
        Ae2TerminalCache cache = new Ae2TerminalCache();
        List<StorageEntry> entriesA1 = List.of(storageEntry(a, "minecraft:iron_ingot", 64L, 10));
        StorageSnapshot snapA1 = snapshot(a, 10, 1, Confidence.CONFIRMED, Source.AE2_TERMINAL, entriesA1);
        assertTrue(cache.commit(a, snapA1));
        assertEquals(Optional.of(snapA1), cache.get(a.grid()));
        assertEquals(Optional.of(snapA1), cache.get(a));
        assertEquals(1, cache.size());

        // UNKNOWN/ESTIMATED/wrong source/wrong id never overwrite or clear.
        assertFalse(cache.commit(a, snapshot(a, 11, 2, Confidence.UNKNOWN, Source.AE2_TERMINAL, List.of())));
        assertFalse(cache.commit(a, snapshot(a, 11, 2, Confidence.ESTIMATED, Source.AE2_TERMINAL, List.of())));
        assertFalse(cache.commit(a, snapshot(a, 11, 2, Confidence.CONFIRMED, Source.CONTAINER, entriesA1)));
        StorageSnapshot wrongId = new StorageSnapshot(b.storageId(), 11, 2, Source.AE2_TERMINAL,
                Confidence.CONFIRMED, List.of(storageEntry(b, "minecraft:iron_ingot", 1L, 11)), List.of());
        assertFalse(cache.commit(a, wrongId));
        assertEquals(Optional.of(snapA1), cache.get(a.grid()));
        assertTrue(cache.get(b.grid()).isEmpty());

        // Same grid/other terminal uses the same storage id and cache key; newer revision replaces.
        List<StorageEntry> entriesA2 = List.of(storageEntry(a2SameGrid, "minecraft:iron_ingot", 32L, 20));
        StorageSnapshot snapA2 = snapshot(a2SameGrid, 20, 2, Confidence.CONFIRMED, Source.AE2_TERMINAL, entriesA2);
        assertTrue(cache.commit(a2SameGrid, snapA2));
        assertEquals(Optional.of(snapA2), cache.get(a.grid()));
        assertEquals(1, cache.size());
        assertFalse(cache.commit(a, snapA1), "older revision cannot replace newer cache");
        assertEquals(Optional.of(snapA2), cache.get(a.grid()));

        StorageSnapshot snapB = snapshot(b, 20, 1, Confidence.CONFIRMED, Source.AE2_TERMINAL,
                List.of(storageEntry(b, "minecraft:gold_ingot", 7L, 20)));
        assertTrue(cache.commit(b, snapB));
        assertEquals(2, cache.size());
        assertEquals(List.of(a.grid(), gridB), cache.grids());
        // Confirmed empty clears only grid A; other grid remains.
        StorageSnapshot emptyA = snapshot(a2SameGrid, 30, 3, Confidence.CONFIRMED, Source.AE2_TERMINAL, List.of());
        assertTrue(cache.commit(a2SameGrid, emptyA));
        assertTrue(cache.get(a.grid()).isEmpty());
        assertTrue(cache.get(b.grid()).isPresent());
        assertEquals(1, cache.size());
        // Old revision cannot resurrect grid A after the confirmed-empty high-water mark.
        assertFalse(cache.commit(a, snapA2));
        assertFalse(cache.commit(a, snapA1));
        assertTrue(cache.get(a.grid()).isEmpty());
        assertEquals(Optional.of(snapB), cache.get(b.grid()));
        cache.clear();
        assertEquals(0, cache.size());
        assertTrue(cache.grids().isEmpty());
        assertTrue(cache.get((Ae2GridKey) null).isEmpty());
        assertTrue(cache.get((Ae2TerminalIdentity) null).isEmpty());
    }

    @Test
    void confirmedSnapshotUsesAggregatedNetworkEntriesWithStorageLevelVirtualSlots() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2TerminalCache cache = new Ae2TerminalCache();
        Ae2GridIdentityTest.FakeGateway gateway = new Ae2GridIdentityTest.FakeGateway();
        Ae2TerminalProvider provider = new Ae2TerminalProvider(gateway, catalog, cache);
        Ae2TerminalIdentity identity = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
        StorageRef ref = Ae2GridIdentityTest.Fixtures.storageRef(identity);
        long tick = 10L;
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identity, tick, 1,
                List.of(Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 3L, tick),
                        Ae2GridIdentityTest.Fixtures.entry("minecraft:gold_ingot", 2L, tick),
                        Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 4L, tick))));
        StorageSnapshot snapshot = provider.read(ref, tick);
        assertEquals(Confidence.CONFIRMED, snapshot.confidence());
        assertEquals(Source.AE2_TERMINAL, snapshot.source());
        assertEquals(identity.storageId(), snapshot.id());
        assertEquals(tick, snapshot.observedAt());
        assertEquals(1, snapshot.revision());
        assertTrue(snapshot.diagnosticCodes().isEmpty());
        assertEquals(2, snapshot.entries().size());
        Map<String, Long> amounts = snapshot.entries().stream().collect(Collectors.toMap(
                e -> ((ItemKey) e.key()).itemId(), StorageEntry::amount));
        assertEquals(7L, amounts.get("minecraft:iron_ingot"));
        assertEquals(2L, amounts.get("minecraft:gold_ingot"));
        for (StorageEntry entry : snapshot.entries()) {
            ItemKey key = (ItemKey) entry.key();
            assertEquals(Unit.COUNT, entry.unit());
            assertEquals(key.unit(), entry.unit());
            assertEquals(-1, entry.slot().index());
            assertEquals(identity.storageId(), entry.slot().storageId());
            assertEquals(0, entry.slotCapacity());
            assertEquals(Confidence.CONFIRMED, entry.confidence());
            assertEquals(tick, entry.observedAt());
        }
        assertEquals(Optional.of(snapshot), cache.get(identity.grid()));
        assertEquals(Optional.of(snapshot), cache.get(identity));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.entries().add(snapshot.entries().get(0)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.diagnosticCodes().add("x"));
        assertTrue(provider.supports(ref));
        assertEquals(Ae2Codes.PROVIDER_ID, provider.providerId());
    }

    @Test
    void everyReadReObservesAndNeverSubstitutesCacheForUnknownOrOldObservation() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2TerminalCache cache = new Ae2TerminalCache();
        Ae2GridIdentityTest.FakeGateway gateway = new Ae2GridIdentityTest.FakeGateway();
        Ae2TerminalProvider provider = new Ae2TerminalProvider(gateway, catalog, cache);
        Ae2TerminalIdentity identity = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
        StorageRef ref = Ae2GridIdentityTest.Fixtures.storageRef(identity);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identity, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot first = provider.read(ref, 10);
        assertEquals(1, first.revision());
        StorageSnapshot cachedFirst = cache.get(identity.grid()).orElseThrow();

        gateway.next = Optional.empty();
        StorageSnapshot unavailable = provider.read(ref, 11);
        assertEquals(Confidence.UNKNOWN, unavailable.confidence());
        assertTrue(unavailable.entries().isEmpty());
        assertTrue(unavailable.diagnosticCodes().contains(Ae2Codes.RTS_RES_013));
        assertEquals(first.revision(), unavailable.revision(), "missing observation does not invent revision");
        assertEquals(cachedFirst, cache.get(identity.grid()).orElseThrow());

        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identity, 12, 2,
                List.of(Ae2GridIdentityTest.Fixtures.entry("minecraft:diamond", 1L, 12))));
        StorageSnapshot second = provider.read(ref, 12);
        assertEquals(Confidence.CONFIRMED, second.confidence());
        assertEquals(2, second.revision());
        assertEquals(1, second.entries().size());
        StorageSnapshot cachedSecond = cache.get(identity.grid()).orElseThrow();

        // A lower observation revision cannot overwrite the newer confirmed snapshot.
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identity, 13, 1,
                Ae2GridIdentityTest.Fixtures.entries(13)));
        StorageSnapshot stale = provider.read(ref, 13);
        assertEquals(Confidence.UNKNOWN, stale.confidence());
        assertTrue(stale.entries().isEmpty());
        assertEquals(cachedSecond, cache.get(identity.grid()).orElseThrow());
        assertEquals(second.revision(), stale.revision());

        // A new UNKNOWN observation updates probe/revision but still leaves cache intact.
        gateway.next = Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.SYNCING, 14, 2,
                Ae2Codes.RTS_RES_013));
        StorageSnapshot syncing = provider.read(ref, 14);
        assertEquals(Confidence.UNKNOWN, syncing.confidence());
        assertEquals(3, syncing.revision());
        assertEquals(cachedSecond, cache.get(identity.grid()).orElseThrow());
        assertEquals(Ae2SyncState.SYNCING, provider.probe().syncState(identity.storageId()));
        assertFalse(provider.probe().canWithdrawExisting(identity.storageId(), 14));
        assertEquals(5, gateway.observeCalls);
        assertEquals(List.of(10L, 11L, 12L, 13L, 14L), gateway.observeTicks);
    }

    @Test
    void twoTerminalsOnSameGridShareOneStorageIdAndCacheWhileOtherWorldDoesNot() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2TerminalCache cache = new Ae2TerminalCache();
        Ae2GridIdentityTest.FakeGateway gateway = new Ae2GridIdentityTest.FakeGateway();
        Ae2TerminalProvider provider = new Ae2TerminalProvider(gateway, catalog, cache);
        Ae2GridKey gridA = new Ae2GridKey("world-A", "grid-1");
        // Terminal B is the current binding on the shared grid; terminal A is another item terminal.
        Ae2TerminalCatalog.BindResult boundB = catalog.bind(Ae2GridIdentityTest.Fixtures.ITEM_B, gridA, 3L,
                Ae2GridIdentityTest.Fixtures.windowFor(Ae2GridIdentityTest.Fixtures.ITEM_B));
        assertTrue(boundB.success());
        Ae2TerminalIdentity identityB = boundB.identity().orElseThrow();
        Ae2TerminalIdentity identityA = new Ae2TerminalIdentity(identityB.storageId(), gridA,
                Ae2GridIdentityTest.Fixtures.ITEM_A, 3L);
        assertEquals(identityA.storageId(), identityB.storageId());
        StorageRef ref = Ae2GridIdentityTest.Fixtures.storageRef(identityB);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identityA, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot fromA = provider.read(ref, 10);
        assertEquals(Confidence.CONFIRMED, fromA.confidence());
        assertEquals(identityB.storageId(), fromA.id());
        assertEquals(2, fromA.entries().size());
        StorageSnapshot firstCache = cache.get(gridA).orElseThrow();

        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(identityB, 11, 2,
                Ae2GridIdentityTest.Fixtures.entries(11)));
        StorageSnapshot fromB = provider.read(ref, 11);
        assertEquals(identityA.storageId(), fromB.id());
        assertEquals(2, fromB.entries().size(), "same grid inventory is not double-counted");
        assertEquals(1, cache.size(), "both terminals share one grid cache entry");
        assertEquals(fromB, cache.get(gridA).orElseThrow());
        assertFalse(firstCache.equals(fromB));

        gateway.next = Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.PERMISSION_DENIED, 12, 3, ""));
        provider.read(ref, 12);
        assertEquals(fromB, cache.get(gridA).orElseThrow(), "one terminal UNKNOWN does not clear shared cache");

        // Same grid id in another world is a distinct StorageId and cache entry (no cross-world reuse).
        Ae2TerminalIdentity otherWorld = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-B", "grid-1",
                Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
        assertFalse(otherWorld.storageId().equals(identityA.storageId()));
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(otherWorld, 10, 1,
                List.of(Ae2GridIdentityTest.Fixtures.entry("minecraft:emerald", 9L, 10))));
        StorageSnapshot fromOtherWorld = provider.read(Ae2GridIdentityTest.Fixtures.storageRef(otherWorld), 10);
        assertEquals(Confidence.CONFIRMED, fromOtherWorld.confidence());
        assertEquals(2, cache.size());
        assertEquals(fromB, cache.get(gridA).orElseThrow());
        assertTrue(cache.get(otherWorld.grid()).isPresent());
    }
}
