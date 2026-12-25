package com.gtnhrts.rts.automation.storage.lp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P037 discovery/read tests (boundaries 1-2, 10): bound 27-slot table, window and UNKNOWN rules. */
final class LpRequestTableDiscoveryTest {

    private static final WorldPos POS = new WorldPos(0, new BlockPos(12, 64, -3));
    private static final LpRequestTableRef TABLE = LpRequestTableRef.of(POS, "lp.request_table");
    private static final StorageRef REF = new StorageRef(TABLE.storageId(), LpCodes.PROVIDER_ID);
    private static final ItemKey IRON = new ItemKey("minecraft:iron_ingot", 0, "");
    private static final ItemKey GOLD = new ItemKey("minecraft:gold_ingot", 0, "");

    private static WindowIdentity window(WorldPos pos, String type, int windowId, int slotCount) {
        return new WindowIdentity(pos, type, windowId, 3L, slotCount, "layout-27");
    }

    private static LpRequestTableGateway.LpTableObservation obs(boolean confirmed, WindowIdentity window,
            int slotCount, List<LpRequestTableGateway.Slot> slots, String diagnostic) {
        return new LpRequestTableGateway.LpTableObservation(TABLE, confirmed, window, slotCount, slots, diagnostic);
    }

    private static final class FakeGateway implements LpRequestTableGateway {
        Optional<LpTableObservation> next = Optional.empty();
        RuntimeException failure;
        int calls;

        @Override
        public Optional<LpTableObservation> observe(StorageRef ref, long tick) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return next;
        }
    }

    @Test
    void boundConfirmed27SlotTableYieldsConfirmedSnapshotAndEmptyTableIsConfirmedEmpty() {
        FakeGateway gateway = new FakeGateway();
        LpRequestTableProvider provider = new LpRequestTableProvider(gateway);
        assertFalse(provider.supports(REF));
        assertTrue(provider.bind(TABLE));
        assertTrue(provider.bind(TABLE));
        assertFalse(provider.bind(new LpRequestTableRef(new StorageId("bad:id"), POS, "lp.request_table")));
        assertFalse(provider.bind(null));
        assertTrue(provider.supports(REF));
        assertFalse(provider.supports(new StorageRef(TABLE.storageId(), "other.provider")));
        assertFalse(provider.supports(null));
        assertEquals(1, provider.bindings().size());

        WindowIdentity win = window(POS, TABLE.tableType(), 7, LpCodes.SLOT_COUNT);
        gateway.next = Optional.of(obs(true, win, 27,
                List.of(new LpRequestTableGateway.Slot(0, IRON, 5L),
                        new LpRequestTableGateway.Slot(26, GOLD, 2L)), ""));
        StorageSnapshot snapshot = provider.read(REF, 50L);
        assertEquals(Confidence.CONFIRMED, snapshot.confidence());
        assertEquals(Source.LP_REQUEST_TABLE, snapshot.source());
        assertEquals(TABLE.storageId(), snapshot.id());
        assertEquals(50L, snapshot.observedAt());
        assertEquals(1L, snapshot.revision());
        assertTrue(snapshot.diagnosticCodes().isEmpty());
        assertEquals(2, snapshot.entries().size());
        StorageEntry first = snapshot.entries().get(0);
        assertEquals(new SlotRef(TABLE.storageId(), 0), first.slot());
        assertEquals(IRON, first.key());
        assertEquals(5L, first.amount());
        assertEquals(com.gtnhrts.rts.api.resource.Unit.COUNT, first.unit());
        assertEquals(0, first.slotCapacity());
        assertEquals(Confidence.CONFIRMED, first.confidence());
        assertEquals(50L, first.observedAt());
        assertEquals(new SlotRef(TABLE.storageId(), 26), snapshot.entries().get(1).slot());
        assertEquals(2L, snapshot.entries().get(1).amount());
        assertEquals(1, gateway.calls);

        gateway.next = Optional.of(obs(true, win, 27, List.of(), ""));
        StorageSnapshot empty = provider.read(REF, 60L);
        assertEquals(Confidence.CONFIRMED, empty.confidence());
        assertTrue(empty.entries().isEmpty());
        assertEquals(2L, empty.revision());
        assertTrue(provider.read(REF, 61L).revision() == 3L);
        assertTrue(provider.unbind(TABLE.storageId()));
        assertFalse(provider.supports(REF));
        assertTrue(provider.bindings().isEmpty());
    }

    @Test
    void unconfirmedPredictedOrMismatchedWindowSlotsAndDiagnosticsAreUnknown005() {
        FakeGateway gateway = new FakeGateway();
        LpRequestTableProvider provider = new LpRequestTableProvider(gateway);
        assertTrue(provider.bind(TABLE));
        WindowIdentity good = window(POS, TABLE.tableType(), 7, 27);
        List<LpRequestTableGateway.LpTableObservation> invalid = List.of(
                obs(false, good, 27, List.of(), ""),
                obs(true, window(POS, TABLE.tableType(), 0, 27), 27, List.of(), ""),
                obs(true, window(new WorldPos(0, new BlockPos(1, 2, 3)), TABLE.tableType(), 7, 27), 27, List.of(), ""),
                obs(true, window(POS, "other.table", 7, 27), 27, List.of(), ""),
                obs(true, window(POS, TABLE.tableType(), 7, 26), 27, List.of(), ""),
                obs(true, good, 26, List.of(), ""),
                obs(true, good, 28, List.of(), ""),
                obs(true, new WindowIdentity(POS, TABLE.tableType(), 7, 3L, 27, " "), 27, List.of(), ""));
        for (LpRequestTableGateway.LpTableObservation observation : invalid) {
            gateway.next = Optional.of(observation);
            StorageSnapshot snapshot = provider.read(REF, 10L);
            assertEquals(Confidence.UNKNOWN, snapshot.confidence(), observation.toString());
            assertTrue(snapshot.entries().isEmpty());
            assertEquals(List.of(LpCodes.RES_005), snapshot.diagnosticCodes());
            assertEquals(0L, snapshot.revision());
        }
        gateway.next = Optional.of(new LpRequestTableGateway.LpTableObservation(
                LpRequestTableRef.of(new WorldPos(0, new BlockPos(9, 9, 9)), "lp.request_table"), true,
                window(new WorldPos(0, new BlockPos(9, 9, 9)), TABLE.tableType(), 7, 27), 27, List.of(), ""));
        assertEquals(List.of(LpCodes.RES_005), provider.read(REF, 10L).diagnosticCodes());

        gateway.next = Optional.of(obs(true, good, 27, List.of(), LpCodes.EXEC_020));
        StorageSnapshot interrupted = provider.read(REF, 11L);
        assertEquals(Confidence.UNKNOWN, interrupted.confidence());
        assertEquals(List.of(LpCodes.EXEC_020), interrupted.diagnosticCodes());
        assertEquals(0L, interrupted.revision());
    }

    @Test
    void missingBindingUnloadedPipeOrWorkspaceFailuresAreUnknown021AndBridgeFailsClosed() {
        FakeGateway gateway = new FakeGateway();
        LpRequestTableProvider provider = new LpRequestTableProvider(gateway);
        StorageSnapshot unbound = provider.read(REF, 10L);
        assertEquals(Confidence.UNKNOWN, unbound.confidence());
        assertEquals(List.of(LpCodes.EXEC_021), unbound.diagnosticCodes());
        assertTrue(unbound.entries().isEmpty());
        assertTrue(provider.bind(TABLE));
        gateway.next = Optional.empty();
        assertEquals(List.of(LpCodes.EXEC_021), provider.read(REF, 10L).diagnosticCodes());
        gateway.failure = new IllegalStateException("not loaded");
        StorageSnapshot thrown = provider.read(REF, 11L);
        assertEquals(Confidence.UNKNOWN, thrown.confidence());
        assertEquals(List.of(LpCodes.EXEC_021), thrown.diagnosticCodes());
        assertFalse(thrown.toString().contains("not loaded"));
        gateway.failure = null;
        assertEquals(List.of(LpCodes.EXEC_021), provider.read(REF, -1L).diagnosticCodes());
        assertEquals(List.of(LpCodes.RES_005), provider.read(new StorageRef(TABLE.storageId(), "other"), 1L)
                .diagnosticCodes());
        assertEquals(2, gateway.calls, "negative tick/bad provider never reach gateway");

        AtomicInteger sourceCalls = new AtomicInteger();
        LpRequestTableGateway.LpTableObservation good = obs(true, window(POS, TABLE.tableType(), 7, 27), 27,
                List.of(), "");
        LpRequestTableBridge noApi = new LpRequestTableBridge((ref, tick) -> {
            sourceCalls.incrementAndGet();
            return Optional.of(good);
        }, () -> false);
        assertTrue(noApi.observe(REF, 1L).isEmpty());
        assertEquals(0, sourceCalls.get());
        LpRequestTableBridge bridge = new LpRequestTableBridge((ref, tick) -> {
            sourceCalls.incrementAndGet();
            return Optional.of(good);
        }, () -> true);
        assertEquals(Optional.of(good), bridge.observe(REF, 1L));
        assertEquals(1, sourceCalls.get());
        assertTrue(bridge.observe(REF, -1L).isEmpty());
        assertTrue(bridge.observe(null, 1L).isEmpty());
        LpRequestTableBridge throwing = new LpRequestTableBridge((ref, tick) -> {
            throw new IllegalStateException("LP failure text");
        }, () -> true);
        assertTrue(throwing.observe(REF, 1L).isEmpty());
        LpRequestTableBridge nullSource = new LpRequestTableBridge((ref, tick) -> null, () -> true);
        assertTrue(nullSource.observe(REF, 1L).isEmpty());
    }
}
