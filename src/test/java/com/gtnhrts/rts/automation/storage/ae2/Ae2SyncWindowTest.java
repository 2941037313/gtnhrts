package com.gtnhrts.rts.automation.storage.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** P036 tick-based sync state machine tests (boundaries 3, 4, 8; bridge pure/neutral). */
final class Ae2SyncWindowTest {

    private static StorageRef refFor(String world, String grid) {
        return new StorageRef(Ae2TerminalIdentity.storageIdFor(new Ae2GridKey(world, grid),
                Ae2Codes.ITEM_TERMINAL_TYPE), Ae2Codes.PROVIDER_ID);
    }

    private static Ae2TerminalBridge.TerminalRead read(long tick, String world, String grid, long openedAt,
            long contentRev, List<Ae2Entry> entries) {
        return Ae2TerminalBridge.TerminalRead.healthy(world, grid, Ae2GridIdentityTest.Fixtures.POS_A,
                Ae2Codes.ITEM_TERMINAL_TYPE, 7, 3L, 45, "layout-item-45", openedAt, contentRev, entries);
    }

    @Test
    void openingAndSyncingHoldUntilBoth25OpenTicksAnd16StableContentTicksPass() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        StorageRef ref = refFor("world-A", "grid-1");
        Ae2TerminalBridge.TerminalRead[] current = new Ae2TerminalBridge.TerminalRead[1];
        current[0] = read(0, "world-A", "grid-1", 0, 5, Ae2GridIdentityTest.Fixtures.entries(0));
        Ae2TerminalBridge bridge = new Ae2TerminalBridge(catalog, (r, tick) -> current[0], () -> true);
        Ae2TerminalObservation opening = bridge.observe(ref, 0).orElseThrow();
        assertEquals(Ae2SyncState.OPENING, opening.state());
        assertFalse(opening.stable());
        assertFalse(opening.emptyConfirmed());
        assertTrue(opening.entries().isEmpty());
        assertEquals(Ae2Codes.RTS_RES_013, opening.diagnosticCode());

        current[0] = read(24, "world-A", "grid-1", 0, 5, Ae2GridIdentityTest.Fixtures.entries(24));
        Ae2TerminalObservation open24 = bridge.observe(ref, 24).orElseThrow();
        assertEquals(Ae2SyncState.SYNCING, open24.state());
        assertFalse(open24.confirmed());
        assertTrue(open24.entries().isEmpty(), "unconfirmed content must not be exposed as confirmed entries");
        assertEquals(Ae2TerminalIdentity.storageIdFor(new Ae2GridKey("world-A", "grid-1"),
                Ae2Codes.ITEM_TERMINAL_TYPE), open24.identity().storageId());

        // Stable ticks are measured from first unchanged-content observation; 15 is not enough.
        Ae2TerminalCatalog catalog2 = new Ae2TerminalCatalog();
        Ae2TerminalBridge.TerminalRead[] second = new Ae2TerminalBridge.TerminalRead[1];
        second[0] = read(10, "world-A", "grid-2", 0, 5, Ae2GridIdentityTest.Fixtures.entries(10));
        Ae2TerminalBridge bridge2 = new Ae2TerminalBridge(catalog2, (r, tick) -> second[0], () -> true);
        StorageRef ref2 = refFor("world-A", "grid-2");
        assertEquals(Ae2SyncState.SYNCING, bridge2.observe(ref2, 10).orElseThrow().state());
        second[0] = read(25, "world-A", "grid-2", 0, 5, Ae2GridIdentityTest.Fixtures.entries(25));
        Ae2TerminalObservation stable15 = bridge2.observe(ref2, 25).orElseThrow();
        assertEquals(Ae2SyncState.SYNCING, stable15.state());
        assertFalse(stable15.stable());
        second[0] = read(26, "world-A", "grid-2", 0, 5, Ae2GridIdentityTest.Fixtures.entries(26));
        Ae2TerminalObservation stable16 = bridge2.observe(ref2, 26).orElseThrow();
        assertEquals(Ae2SyncState.STABLE, stable16.state());
        assertTrue(stable16.stable());
        assertFalse(stable16.emptyConfirmed());
        assertTrue(stable16.confirmed());
        assertEquals(Ae2Codes.RTS_RES_013, Ae2Codes.snapshotDiagnosticCodes(Ae2SyncState.SYNCING, "").get(0));
        assertTrue(Ae2Codes.snapshotDiagnosticCodes(Ae2SyncState.SYNCING, "").contains(Ae2Codes.RTS_EXEC_017));
    }

    @Test
    void contentRevisionChangeRestartsStableClockAndEntryAggregationIsDeterministic() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        StorageRef ref = refFor("world-A", "grid-1");
        Ae2TerminalBridge.TerminalRead[] current = new Ae2TerminalBridge.TerminalRead[1];
        current[0] = read(10, "world-A", "grid-1", 0, 5, List.of(
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 2L, 10),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:gold_ingot", 5L, 10),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 3L, 10)));
        Ae2TerminalBridge bridge = new Ae2TerminalBridge(catalog, (r, tick) -> current[0], () -> true);
        assertEquals(Ae2SyncState.SYNCING, bridge.observe(ref, 10).orElseThrow().state());
        // Content revision changes at tick 20: the stable clock restarts there, not at first open.
        current[0] = read(20, "world-A", "grid-1", 0, 6, List.of(
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 4L, 20)));
        Ae2TerminalObservation changed = bridge.observe(ref, 20).orElseThrow();
        assertEquals(Ae2SyncState.SYNCING, changed.state(), "content revision change restarts stable clock");
        assertFalse(changed.confirmed());
        assertTrue(changed.entries().isEmpty());
        current[0] = read(35, "world-A", "grid-1", 0, 6, List.of(
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 4L, 35),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:gold_ingot", 5L, 35),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 5L, 35)));
        Ae2TerminalObservation fifteen = bridge.observe(ref, 35).orElseThrow();
        assertEquals(Ae2SyncState.SYNCING, fifteen.state());
        assertFalse(fifteen.confirmed());
        current[0] = read(36, "world-A", "grid-1", 0, 6, List.of(
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 4L, 36),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:gold_ingot", 5L, 36),
                Ae2GridIdentityTest.Fixtures.entry("minecraft:iron_ingot", 5L, 36)));
        Ae2TerminalObservation sixteen = bridge.observe(ref, 36).orElseThrow();
        assertEquals(Ae2SyncState.STABLE, sixteen.state());
        assertEquals(2, sixteen.entries().size());
        assertEquals(9L, sixteen.entries().stream().filter(e -> e.key().itemId().equals("minecraft:iron_ingot"))
                .findFirst().orElseThrow().count());
        assertEquals(5L, sixteen.entries().stream().filter(e -> e.key().itemId().equals("minecraft:gold_ingot"))
                .findFirst().orElseThrow().count());
        assertTrue(sixteen.entries().get(0).key().canonical()
                .compareTo(sixteen.entries().get(1).key().canonical()) < 0);
    }

    @Test
    void timeoutInterruptedAndPredictedWindowsNeverConfirm() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        StorageRef ref = refFor("world-A", "grid-1");
        Ae2TerminalBridge.TerminalRead[] current = new Ae2TerminalBridge.TerminalRead[1];
        current[0] = read(41, "world-A", "grid-1", 0, 5, Ae2GridIdentityTest.Fixtures.entries(41));
        Ae2TerminalBridge bridge = new Ae2TerminalBridge(catalog, (r, tick) -> current[0], () -> true);
        Ae2TerminalObservation timeout = bridge.observe(ref, 41).orElseThrow();
        assertEquals(Ae2SyncState.WINDOW_INTERRUPTED, timeout.state());
        assertEquals(Ae2Codes.RTS_EXEC_020, timeout.diagnosticCode());
        assertFalse(timeout.stable());
        assertFalse(timeout.confirmed());
        assertTrue(timeout.entries().isEmpty());

        Ae2TerminalCatalog catalog2 = new Ae2TerminalCatalog();
        Ae2TerminalBridge.TerminalRead predicted = new Ae2TerminalBridge.TerminalRead(false, null,
                "world-A", "grid-1", Ae2GridIdentityTest.Fixtures.POS_A, Ae2Codes.ITEM_TERMINAL_TYPE, 7, 3L,
                45, "layout-item-45", 0, 5, Ae2GridIdentityTest.Fixtures.entries(24));
        Ae2TerminalBridge bridge2 = new Ae2TerminalBridge(catalog2, (r, tick) -> predicted, () -> true);
        Ae2TerminalObservation unbound = bridge2.observe(refFor("world-A", "grid-1"), 24).orElseThrow();
        assertEquals(Ae2SyncState.UNBOUND, unbound.state());
        assertEquals(Ae2Codes.RTS_RES_005, unbound.diagnosticCode());
        assertFalse(unbound.confirmed());
        assertEquals(0, catalog2.size());
        Ae2TerminalCatalog catalog3 = new Ae2TerminalCatalog();
        Ae2TerminalBridge bridge3 = new Ae2TerminalBridge(catalog3, (r, tick) -> null, () -> true);
        Ae2TerminalObservation nullRead = bridge3.observe(ref, 1).orElseThrow();
        assertEquals(Ae2SyncState.UNAVAILABLE, nullRead.state());
        assertEquals(Ae2Codes.RTS_RES_003, nullRead.diagnosticCode());
    }
}
