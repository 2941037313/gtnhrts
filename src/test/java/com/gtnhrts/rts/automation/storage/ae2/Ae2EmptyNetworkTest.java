package com.gtnhrts.rts.automation.storage.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** P036 empty-network semantics: unsynced empty is UNKNOWN; only stable empty clears one grid. */
final class Ae2EmptyNetworkTest {

    private final Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
    private final Ae2TerminalCache cache = new Ae2TerminalCache();
    private final Ae2GridIdentityTest.FakeGateway gateway = new Ae2GridIdentityTest.FakeGateway();
    private final Ae2TerminalProvider provider = new Ae2TerminalProvider(gateway, catalog, cache);
    private final Ae2TerminalIdentity gridA = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-1",
            Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
    private final Ae2TerminalIdentity gridB = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-2",
            Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);

    @Test
    void syncingEmptyIsUnknownAndNeverClearsOldConfirmedCache() {
        StorageRef refA = Ae2GridIdentityTest.Fixtures.storageRef(gridA);
        StorageRef refB = Ae2GridIdentityTest.Fixtures.storageRef(gridB);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 10, 1, Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot initialA = provider.read(refA, 10);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridB, 10, 1, Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot initialB = provider.read(refB, 10);
        assertEquals(Confidence.CONFIRMED, initialA.confidence());
        assertEquals(2, initialA.entries().size());
        assertEquals(Confidence.CONFIRMED, initialB.confidence());
        assertTrue(cache.get(gridA).isPresent());
        assertTrue(cache.get(gridB).isPresent());
        StorageSnapshot oldA = cache.get(gridA).orElseThrow();

        // Empty entries while SYNCING is UNKNOWN, not an empty network and not a cache clear.
        gateway.next = Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.SYNCING, 11, 2,
                Ae2Codes.RTS_RES_013));
        StorageSnapshot syncing = provider.read(refA, 11);
        assertEquals(Confidence.UNKNOWN, syncing.confidence());
        assertTrue(syncing.entries().isEmpty());
        assertTrue(syncing.diagnosticCodes().contains(Ae2Codes.RTS_RES_013));
        assertTrue(syncing.diagnosticCodes().contains(Ae2Codes.RTS_EXEC_017));
        assertEquals(oldA, cache.get(gridA).orElseThrow());
        assertEquals(initialB, cache.get(gridB).orElseThrow());
        assertEquals(Ae2SyncState.SYNCING, provider.probe().syncState(gridA.storageId()));
        assertFalse(provider.probe().emptyConfirmed(gridA.storageId()));
        assertFalse(provider.probe().canWithdrawExisting(gridA.storageId(), 11));

        gateway.next = Optional.of(new Ae2TerminalObservation(null, Ae2SyncState.SYNCING, 12, 3, List.of(),
                false, false, ""));
        StorageSnapshot syncingDefault = provider.read(refA, 12);
        assertEquals(Confidence.UNKNOWN, syncingDefault.confidence());
        assertTrue(syncingDefault.diagnosticCodes().contains(Ae2Codes.RTS_RES_013));
        assertTrue(syncingDefault.diagnosticCodes().contains(Ae2Codes.RTS_EXEC_017));
        assertEquals(oldA, cache.get(gridA).orElseThrow());
    }

    @Test
    void confirmedEmptyClearsOnlyItsGridAndOldRevisionsCannotResurrectIt() {
        StorageRef refA = Ae2GridIdentityTest.Fixtures.storageRef(gridA);
        StorageRef refB = Ae2GridIdentityTest.Fixtures.storageRef(gridB);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 10, 1, Ae2GridIdentityTest.Fixtures.entries(10)));
        provider.read(refA, 10);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridB, 10, 1, Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot keepB = provider.read(refB, 10);
        gateway.next = Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.SYNCING, 20, 2, ""));
        provider.read(refA, 20);
        assertEquals(2, cache.get(gridA).orElseThrow().entries().size());

        gateway.next = Optional.of(Ae2TerminalObservation.emptyConfirmed(gridA, 30, 3));
        StorageSnapshot empty = provider.read(refA, 30);
        assertTrue(empty.id().equals(gridA.storageId()));
        assertEquals(Confidence.CONFIRMED, empty.confidence());
        assertEquals(Source.AE2_TERMINAL, empty.source());
        assertTrue(empty.entries().isEmpty());
        assertTrue(empty.diagnosticCodes().isEmpty());
        assertTrue(cache.get(gridA).isEmpty(), "confirmed empty clears the old grid-A cache");
        assertEquals(keepB, cache.get(gridB).orElseThrow(), "other grids are untouched");
        assertEquals(Ae2SyncState.EMPTY_CONFIRMED, provider.probe().syncState(gridA.storageId()));
        assertTrue(provider.probe().emptyConfirmed(gridA.storageId()));
        assertFalse(provider.probe().canWithdrawExisting(gridA.storageId(), 30));

        // Older confirmed revision after the confirmed empty must not overwrite/reinsert.
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 31, 1, Ae2GridIdentityTest.Fixtures.entries(31)));
        StorageSnapshot stale = provider.read(refA, 31);
        assertEquals(Confidence.UNKNOWN, stale.confidence());
        assertTrue(stale.entries().isEmpty());
        assertTrue(stale.diagnosticCodes().contains(Ae2Codes.RTS_RES_013));
        assertTrue(cache.get(gridA).isEmpty());
        assertFalse(cache.commit(gridA, new StorageSnapshot(gridA.storageId(), 32, 2, Source.AE2_TERMINAL,
                Confidence.CONFIRMED, initialEntries(gridA, 32), List.of())));
        assertTrue(cache.get(gridA).isEmpty());
        assertEquals(keepB, cache.get(gridB).orElseThrow());

        // Newer non-empty confirmed observation after the empty is accepted again.
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 40, 4, Ae2GridIdentityTest.Fixtures.entries(40)));
        StorageSnapshot renewed = provider.read(refA, 40);
        assertEquals(Confidence.CONFIRMED, renewed.confidence());
        assertEquals(2, renewed.entries().size());
        assertTrue(renewed.revision() > empty.revision());
        assertTrue(cache.get(gridA).isPresent());
        assertFalse(provider.probe().emptyConfirmed(gridA.storageId()));
    }

    private static List<com.gtnhrts.rts.api.storage.StorageEntry> initialEntries(Ae2TerminalIdentity identity,
            long tick) {
        return List.of(new com.gtnhrts.rts.api.storage.StorageEntry(
                new com.gtnhrts.rts.api.storage.SlotRef(identity.storageId(), -1),
                Ae2GridIdentityTest.Fixtures.key("minecraft:iron_ingot"), 9L,
                com.gtnhrts.rts.api.resource.Unit.COUNT, 0, Confidence.CONFIRMED, tick));
    }

    @Test
    void bridgeConfirmsEmptyOnlyAfterBothTickWindowsAndClearsCacheThen() {
        Ae2TerminalCatalog bridgeCatalog = new Ae2TerminalCatalog();
        Ae2TerminalCache bridgeCache = new Ae2TerminalCache();
        StorageRef ref = new StorageRef(Ae2TerminalIdentity.storageIdFor(new Ae2GridKey("world-A", "grid-1"),
                Ae2Codes.ITEM_TERMINAL_TYPE), Ae2Codes.PROVIDER_ID);
        Ae2TerminalIdentity expected = new Ae2TerminalIdentity(ref.id(), new Ae2GridKey("world-A", "grid-1"),
                Ae2GridIdentityTest.Fixtures.ITEM_A, 3L);
        // Preload the old confirmed cache at a lower revision to prove pending empty never clears it.
        assertTrue(bridgeCache.commit(expected, new StorageSnapshot(ref.id(), 1L, 1L, Source.AE2_TERMINAL,
                Confidence.CONFIRMED, initialEntries(expected, 1L), List.of())));
        Ae2TerminalBridge.TerminalRead[] current = new Ae2TerminalBridge.TerminalRead[1];
        current[0] = Ae2TerminalBridge.TerminalRead.healthy("world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.POS_A, Ae2Codes.ITEM_TERMINAL_TYPE, 7, 3L, 45, "layout-item-45",
                0L, 5L, List.of());
        Ae2TerminalBridge bridge = new Ae2TerminalBridge(bridgeCatalog, (r, tick) -> current[0], () -> true);
        Ae2TerminalProvider p = new Ae2TerminalProvider(bridge, bridgeCatalog, bridgeCache);
        StorageSnapshot at0 = p.read(ref, 0);
        assertEquals(Confidence.UNKNOWN, at0.confidence());
        assertTrue(bridgeCache.get(expected.grid()).isPresent());
        current[0] = Ae2TerminalBridge.TerminalRead.healthy("world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.POS_A, Ae2Codes.ITEM_TERMINAL_TYPE, 7, 3L, 45, "layout-item-45",
                0L, 5L, List.of());
        StorageSnapshot at24 = p.read(ref, 24);
        assertEquals(Confidence.UNKNOWN, at24.confidence());
        assertTrue(at24.entries().isEmpty());
        assertEquals(Ae2SyncState.SYNCING, p.probe().syncState(ref.id()));
        assertTrue(bridgeCache.get(expected.grid()).isPresent(), "syncing empty must not clear old cache");
        StorageSnapshot at25 = p.read(ref, 25);
        assertEquals(Confidence.CONFIRMED, at25.confidence());
        assertTrue(at25.entries().isEmpty());
        assertEquals(Ae2SyncState.EMPTY_CONFIRMED, p.probe().syncState(ref.id()));
        assertTrue(bridgeCache.get(expected.grid()).isEmpty());
        assertTrue(p.probe().emptyConfirmed(ref.id()));
        assertFalse(p.probe().canWithdrawExisting(ref.id(), 25));
        assertEquals(Ae2Codes.RTS_EXEC_017, Ae2Codes.snapshotDiagnosticCodes(Ae2SyncState.UNBOUND, "").get(1));
    }
}
