package com.gtnhrts.rts.automation.storage.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** P036 permission/range/interruption/unavailable probe tests (boundaries 7, 10). */
final class Ae2PermissionAndRangeTest {

    private final Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
    private final Ae2TerminalCache cache = new Ae2TerminalCache();
    private final Ae2GridIdentityTest.FakeGateway gateway = new Ae2GridIdentityTest.FakeGateway();
    private final Ae2TerminalProvider provider = new Ae2TerminalProvider(gateway, catalog, cache);
    private final Ae2TerminalIdentity gridA = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-1",
            Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);
    private final Ae2TerminalIdentity gridB = Ae2GridIdentityTest.Fixtures.bind(catalog, "world-A", "grid-2",
            Ae2GridIdentityTest.Fixtures.ITEM_A, 1L);

    @Test
    void permissionRangeWindowAndUnavailableStatesAreUnknownPreserveCacheAndBlockWithdraw() {
        StorageRef refA = Ae2GridIdentityTest.Fixtures.storageRef(gridA);
        StorageRef refB = Ae2GridIdentityTest.Fixtures.storageRef(gridB);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot initialA = provider.read(refA, 10);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridB, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot initialB = provider.read(refB, 10);
        assertEquals(Confidence.CONFIRMED, initialA.confidence());
        assertEquals(Confidence.CONFIRMED, initialB.confidence());
        StorageSnapshot cachedA = cache.get(gridA).orElseThrow();
        StorageSnapshot cachedB = cache.get(gridB).orElseThrow();
        assertTrue(provider.probe().canWithdrawExisting(gridA.storageId(), 10));

        List<Object[]> cases = List.of(
                new Object[] {Ae2SyncState.PERMISSION_DENIED, "", Ae2Codes.RTS_EXEC_018},
                new Object[] {Ae2SyncState.OUT_OF_RANGE, "", Ae2Codes.RTS_RES_013},
                new Object[] {Ae2SyncState.WINDOW_INTERRUPTED, "", Ae2Codes.RTS_EXEC_020},
                new Object[] {Ae2SyncState.UNAVAILABLE, "", Ae2Codes.RTS_RES_003},
                new Object[] {Ae2SyncState.PERMISSION_DENIED, Ae2Codes.RTS_EXEC_018, Ae2Codes.RTS_EXEC_018});
        long rev = 2L;
        long tick = 20L;
        for (Object[] item : cases) {
            Ae2SyncState state = (Ae2SyncState) item[0];
            String explicit = (String) item[1];
            String expectedCode = (String) item[2];
            gateway.next = Optional.of(new Ae2TerminalObservation(null, state, tick, rev, List.of(), false, false,
                    explicit));
            StorageSnapshot snapshot = provider.read(refA, tick);
            assertEquals(Confidence.UNKNOWN, snapshot.confidence(), state.name());
            assertTrue(snapshot.entries().isEmpty(), state.name());
            assertTrue(snapshot.diagnosticCodes().contains(expectedCode), state.name() + " " + snapshot.diagnosticCodes());
            assertTrue(snapshot.diagnosticCodes().stream().allMatch(Ae2Codes::isAllowedDiagnostic));
            assertEquals(cachedA, cache.get(gridA).orElseThrow(), "UNKNOWN must not change cache for " + state);
            assertEquals(cachedB, cache.get(gridB).orElseThrow());
            assertEquals(state, provider.probe().syncState(gridA.storageId()));
            assertFalse(provider.probe().canWithdrawExisting(gridA.storageId(), tick));
            assertFalse(provider.probe().emptyConfirmed(gridA.storageId()));
            // No cross-network fallback: A's snapshot id stays A and does not borrow B's entries.
            assertEquals(gridA.storageId(), snapshot.id());
            rev++;
            tick++;
        }
        // A later STABLE observation of the other grid does not merge/cross-contaminate A's cache.
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridB, 40, 8,
                List.of(Ae2GridIdentityTest.Fixtures.entry("minecraft:diamond", 1L, 40))));
        StorageSnapshot newerB = provider.read(refB, 40);
        assertEquals(1, newerB.entries().size());
        assertEquals(cachedA, cache.get(gridA).orElseThrow());
        assertTrue(cache.get(gridB).orElseThrow().entries().stream()
                .anyMatch(e -> e.key().canonical().contains("diamond")));
    }

    @Test
    void gatewayFailureEmptyAndStaleFailClosedWithoutTouchingOtherProvidersOrCache() {
        StorageRef refA = Ae2GridIdentityTest.Fixtures.storageRef(gridA);
        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        provider.read(refA, 10);
        StorageSnapshot cachedA = cache.get(gridA).orElseThrow();
        long priorRevision = cachedA.revision();
        gateway.next = Optional.empty();
        StorageSnapshot empty = provider.read(refA, 11);
        assertEquals(Confidence.UNKNOWN, empty.confidence());
        assertTrue(empty.entries().isEmpty());
        assertTrue(empty.diagnosticCodes().contains(Ae2Codes.RTS_RES_013));
        assertEquals(priorRevision, empty.revision(), "missing observation does not invent a new revision");
        assertEquals(cachedA, cache.get(gridA).orElseThrow());
        assertEquals(Ae2SyncState.UNBOUND, provider.probe().syncState(gridA.storageId()));
        assertFalse(provider.probe().canWithdrawExisting(gridA.storageId(), 11));

        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 12, 2,
                Ae2GridIdentityTest.Fixtures.entries(12)));
        gateway.observeFailure = new IllegalStateException("AE2 bridge failure");
        StorageSnapshot thrown = provider.read(refA, 12);
        assertEquals(Confidence.UNKNOWN, thrown.confidence());
        assertTrue(thrown.entries().isEmpty());
        assertTrue(thrown.diagnosticCodes().contains(Ae2Codes.RTS_RES_003));
        assertFalse(thrown.toString().contains("AE2 bridge failure"));
        assertEquals(cachedA, cache.get(gridA).orElseThrow());
        assertEquals(Ae2SyncState.UNAVAILABLE, provider.probe().syncState(gridA.storageId()));
        assertFalse(provider.probe().canWithdrawExisting(gridA.storageId(), 12));
        gateway.observeFailure = null;
        gateway.next = Optional.empty();
        assertEquals("RTS-RES-003", provider.read(new StorageRef(gridA.storageId(), "other.provider"), 13)
                .diagnosticCodes().get(0));
        assertEquals("RTS-RES-003", provider.read(null, 13).diagnosticCodes().get(0));
        assertEquals("RTS-RES-013", provider.read(refA, -1).diagnosticCodes().get(0));
        assertEquals("RTS-RES-013", provider.read(new StorageRef(
                Ae2TerminalIdentity.storageIdFor(new Ae2GridKey("world-A", "unbound"),
                        Ae2Codes.ITEM_TERMINAL_TYPE), Ae2Codes.PROVIDER_ID), 13).diagnosticCodes().get(0));
    }

    @Test
    void supportsProbeAndWithdrawGateOnlyPassForBoundMatchingStableNonEmptyState() {
        StorageRef refA = Ae2GridIdentityTest.Fixtures.storageRef(gridA);
        Ae2TerminalProbe probe = provider.probe();
        assertEquals(Ae2SyncState.UNBOUND, probe.syncState(gridA.storageId()));
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 10));
        assertFalse(probe.emptyConfirmed(gridA.storageId()));
        assertTrue(provider.supports(refA));
        assertFalse(provider.supports(new StorageRef(gridA.storageId(), "other.provider")));
        assertFalse(provider.supports(null));
        assertFalse(provider.supports(new StorageRef(
                Ae2TerminalIdentity.storageIdFor(new Ae2GridKey("world-A", "unbound"),
                        Ae2Codes.ITEM_TERMINAL_TYPE), Ae2Codes.PROVIDER_ID)));
        gateway.matchesResult = false;
        assertFalse(provider.supports(refA));
        gateway.matchesResult = true;
        gateway.matchesFailure = new IllegalStateException("match failure");
        assertFalse(provider.supports(refA));
        gateway.matchesFailure = null;

        gateway.next = Optional.of(Ae2TerminalObservation.confirmed(gridA, 10, 1,
                Ae2GridIdentityTest.Fixtures.entries(10)));
        StorageSnapshot confirmed = provider.read(refA, 10);
        assertEquals(Confidence.CONFIRMED, confirmed.confidence());
        assertEquals(Ae2SyncState.STABLE, probe.syncState(gridA.storageId()));
        assertTrue(probe.canWithdrawExisting(gridA.storageId(), 10));
        assertTrue(probe.canWithdrawExisting(gridA.storageId(), 11));
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 9));
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), -1));
        assertFalse(probe.canWithdrawExisting(gridB.storageId(), 10));
        assertFalse(probe.emptyConfirmed(gridA.storageId()));
        gateway.matchesResult = false;
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 10),
                "probe rechecks gateway identity and cannot fall back to stale cache");
        gateway.matchesResult = true;
        gateway.matchesFailure = new IllegalStateException("match failure");
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 10));
        gateway.matchesFailure = null;

        gateway.next = Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.SYNCING, 20, 2,
                Ae2Codes.RTS_RES_013));
        provider.read(refA, 20);
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 20));
        assertTrue(cache.get(gridA).isPresent());
        gateway.next = Optional.of(Ae2TerminalObservation.emptyConfirmed(gridA, 30, 3));
        provider.read(refA, 30);
        assertEquals(Ae2SyncState.EMPTY_CONFIRMED, probe.syncState(gridA.storageId()));
        assertTrue(probe.emptyConfirmed(gridA.storageId()));
        assertFalse(probe.canWithdrawExisting(gridA.storageId(), 30));
        assertTrue(cache.get(gridA).isEmpty());
    }

    @Test
    void bridgeMissingApiSourceFailureUnsupportedTypeAndPredictedWindowAreUnavailableOrUnbound() {
        StorageRef ref = new StorageRef(Ae2TerminalIdentity.storageIdFor(new Ae2GridKey("world-A", "grid-1"),
                Ae2Codes.ITEM_TERMINAL_TYPE), Ae2Codes.PROVIDER_ID);
        Ae2TerminalBridge.TerminalRead healthy = Ae2TerminalBridge.TerminalRead.healthy("world-A", "grid-1",
                Ae2GridIdentityTest.Fixtures.POS_A, Ae2Codes.ITEM_TERMINAL_TYPE, 7, 3L, 45, "layout-item-45",
                0L, 1L, Ae2GridIdentityTest.Fixtures.entries(24));
        Ae2TerminalCatalog c1 = new Ae2TerminalCatalog();
        Ae2TerminalBridge noApi = new Ae2TerminalBridge(c1, (r, tick) -> healthy, () -> false);
        Ae2TerminalObservation unavailable = noApi.observe(ref, 24).orElseThrow();
        assertEquals(Ae2SyncState.UNAVAILABLE, unavailable.state());
        assertEquals(Ae2Codes.RTS_RES_003, unavailable.diagnosticCode());
        assertFalse(unavailable.confirmed());
        assertEquals(0, c1.size());
        assertFalse(noApi.matches(ref, null));

        Ae2TerminalCatalog c2 = new Ae2TerminalCatalog();
        Ae2TerminalBridge throwing = new Ae2TerminalBridge(c2, (r, tick) -> {
            throw new IllegalStateException("secret bridge detail");
        }, () -> true);
        Ae2TerminalObservation thrown = throwing.observe(ref, 24).orElseThrow();
        assertEquals(Ae2SyncState.UNAVAILABLE, thrown.state());
        assertEquals(Ae2Codes.RTS_RES_003, thrown.diagnosticCode());
        assertFalse(thrown.toString().contains("secret bridge detail"));

        Ae2TerminalCatalog c3 = new Ae2TerminalCatalog();
        Ae2TerminalBridge unsupported = new Ae2TerminalBridge(c3, (r, tick) -> Ae2TerminalBridge.TerminalRead.healthy(
                "world-A", "grid-1", Ae2GridIdentityTest.Fixtures.POS_A, "ae2.terminal.fluid", 7, 3L, 45,
                "layout-item-45", 0L, 1L, Ae2GridIdentityTest.Fixtures.entries(24)), () -> true);
        Ae2TerminalObservation fluid = unsupported.observe(ref, 24).orElseThrow();
        assertEquals(Ae2SyncState.UNAVAILABLE, fluid.state());
        assertEquals(Ae2Codes.RTS_RES_003, fluid.diagnosticCode());

        Ae2TerminalCatalog c4 = new Ae2TerminalCatalog();
        Ae2TerminalBridge predicate = new Ae2TerminalBridge(c4, (r, tick) -> new Ae2TerminalBridge.TerminalRead(
                false, null, "world-A", "grid-1", Ae2GridIdentityTest.Fixtures.POS_A, Ae2Codes.ITEM_TERMINAL_TYPE,
                7, 3L, 45, "layout-item-45", 0L, 1L, Ae2GridIdentityTest.Fixtures.entries(24)), () -> true);
        Ae2TerminalObservation predicted = predicate.observe(ref, 24).orElseThrow();
        assertEquals(Ae2SyncState.UNBOUND, predicted.state());
        assertEquals(Ae2Codes.RTS_RES_005, predicted.diagnosticCode());
        assertFalse(predicted.confirmed());
        assertEquals(0, c4.size());
        assertTrue(Ae2Codes.ALLOWED_CODES.containsAll(List.of(Ae2Codes.RTS_RES_003, Ae2Codes.RTS_RES_005,
                Ae2Codes.RTS_RES_013, Ae2Codes.RTS_EXEC_017, Ae2Codes.RTS_EXEC_018, Ae2Codes.RTS_EXEC_020)));
        assertEquals(6, Ae2Codes.ALLOWED_CODES.size());
    }
}
