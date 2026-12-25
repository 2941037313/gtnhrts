package com.gtnhrts.rts.test.autocore.production.shared;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.shared.SharedCapacity;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger.Contribution;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger.Feed;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P068 E02 and boundaries 2-3: one physical merged feed, one deduction, whole-batch admission. */
final class SharedInputMergeTest {
    private static SharedGroup input(String id, SharedKind kind, String fluid, int capacity) {
        return new SharedGroup(id, kind, Set.of("m1", "m2"), Set.of("p-in"), capacity, fluid, "recipe:mix");
    }

    @Test
    void mergeFeedsOnceAndAttributesOncePerOrderAndStageOnReplay() {
        SharedInputMerger merger = new SharedInputMerger();
        SharedGroup item = input("g-item", SharedKind.INPUT_ITEM, null, 2);
        List<Contribution> raw = new ArrayList<>(List.of(new Contribution("order-b", 0, 2),
                new Contribution("order-a", 0, 3)));
        Result first = merger.merge(item, "item:ore", raw, 10, 7L);
        assertTrue(first.newlyCommitted());
        assertEquals(5, first.newlyDeducted());
        assertEquals(5, first.availableAfter());
        assertEquals(1, first.feed().physicalDeposits());
        assertEquals(5, first.feed().total());
        assertEquals(List.of(new Contribution("order-a", 0, 3), new Contribution("order-b", 0, 2)),
                first.feed().contributions(), "attribution is canonical order even when input list changes");
        assertEquals(3, merger.attributedTo("order-a", 0));
        assertEquals(2, merger.attributedTo("order-b", 0));
        assertEquals(0, merger.attributedTo("order-b", 1));
        assertEquals(1, merger.feeds().size());

        // Same logical input in a different list order is a replay: no second physical feed/deduction.
        Result replay = merger.merge(item, "item:ore", List.of(raw.get(1), raw.get(0)), 5, 99L);
        assertFalse(replay.newlyCommitted());
        assertEquals(0, replay.newlyDeducted());
        assertEquals(5, replay.availableAfter());
        assertEquals(first.feed().mergeId(), replay.feed().mergeId());
        assertEquals(first.feed(), replay.feed());
        assertEquals(1, merger.feeds().size());
        assertEquals(5, merger.attributedTo("order-a", 0) + merger.attributedTo("order-b", 0));

        // Another stage/order allocation is a distinct physical feed, never merged into the old one.
        Result next = merger.merge(item, "item:ore", List.of(new Contribution("order-a", 1, 4)), 5, 10L);
        assertTrue(next.newlyCommitted());
        assertEquals(4, next.newlyDeducted());
        assertEquals(1, next.availableAfter());
        assertEquals(2, merger.feeds().size());
        assertEquals(3, merger.attributedTo("order-a", 0));
        assertEquals(4, merger.attributedTo("order-a", 1));
    }

    @Test
    void mergeRejectsDuplicateAttributionInsufficientStockWrongKindAndFluidKey() {
        SharedInputMerger merger = new SharedInputMerger();
        SharedGroup item = input("g-item", SharedKind.INPUT_ITEM, null, 2);
        SharedGroup fluid = input("g-fluid", SharedKind.INPUT_FLUID, "water", 1);
        assertRejected("RTS-EXEC-006", () -> merger.merge(item, "item:ore",
                List.of(new Contribution("o", 0, 1), new Contribution("o", 0, 2)), 10, 0));
        assertRejected("RTS-EXEC-006", () -> merger.merge(item, "item:ore",
                List.of(new Contribution("o", 0, 6)), 5, 0));
        assertRejected("RTS-EXEC-006", () -> merger.merge(item, "item:ore", List.of(), 5, 0));
        assertRejected("RTS-EXEC-006", () -> merger.merge(item, " ", List.of(new Contribution("o", 0, 1)), 5, 0));
        assertRejected("RTS-EXEC-006", () -> merger.merge(fluid, "lava", List.of(new Contribution("o", 0, 1)), 10, 0));
        assertThrows(IllegalArgumentException.class, () -> merger.merge(item, "item:ore",
                List.of(new Contribution("o", 0, 1)), -1, 0));
        assertThrows(IllegalArgumentException.class, () -> merger.merge(item, "item:ore",
                List.of(new Contribution("o", 0, 1)), 1, -1));
        assertTrue(merger.feeds().isEmpty());
        Result water = merger.merge(fluid, "water", List.of(new Contribution("o", 0, 1)), 1, 0);
        assertEquals(SharedKind.INPUT_FLUID, water.feed().kind());
        assertEquals(1, water.feed().physicalDeposits());
        assertEquals(0, water.availableAfter());
        assertTrue(new SharedInputMerger().merge(fluid, "water", List.of(new Contribution("o", 0, 1)), 1, 0)
                .feed().mergeId().equals(water.feed().mergeId()), "merge id is deterministic across instances");

        for (SharedKind kind : List.of(SharedKind.SHARED_TANK, SharedKind.OUTPUT_ITEM, SharedKind.OUTPUT_FLUID,
                SharedKind.ENERGY)) {
            String fluidKey = kind == SharedKind.SHARED_TANK || kind == SharedKind.OUTPUT_FLUID ? "water" : null;
            SharedGroup group = input("other-" + kind, kind, fluidKey, 1);
            assertRejected("RTS-EXEC-006", () -> merger.merge(group, fluidKey == null ? "item:x" : "water",
                    List.of(new Contribution("o", 0, 1)), 10, 0));
        }
        assertTrue(merger.feeds().size() == 1, "rejected merges never create feeds");
        assertThrows(NullPointerException.class, () -> merger.merge(null, "item:ore",
                List.of(new Contribution("o", 0, 1)), 5, 0));
        assertThrows(IllegalArgumentException.class, () -> new Contribution("o", -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Contribution("o", 0, 0));
    }

    @Test
    void capacityReducesConcurrencyToWholeBatchDivisorThenSerialWithoutSplitting() {
        assertAdmission(SharedCapacity.admit(4, 2, 2), SharedCapacity.Mode.PARALLEL, 2, 2, false);
        assertAdmission(SharedCapacity.admit(3, 2, 2), SharedCapacity.Mode.SERIAL, 1, 3, true);
        assertAdmission(SharedCapacity.admit(6, 3, 2), SharedCapacity.Mode.SINGLE_FEED, 2, 3, true);
        assertAdmission(SharedCapacity.admit(8, 4, 2), SharedCapacity.Mode.SINGLE_FEED, 2, 4, true);
        assertAdmission(SharedCapacity.admit(12, 40, 32), SharedCapacity.Mode.SINGLE_FEED, 12, 1, true);
        assertAdmission(SharedCapacity.admit(5, 4, 2), SharedCapacity.Mode.SERIAL, 1, 5, true);
        assertAdmission(SharedCapacity.admit(10, 2, 5), SharedCapacity.Mode.PARALLEL, 2, 5, false);
        SharedCapacity.Admission zero = SharedCapacity.admit(0, 2, 2);
        assertEquals(0, zero.machines());
        assertEquals(0, zero.batchesPerMachine());
        assertFalse(zero.needsSingleFeed());
        assertTrue(SharedCapacity.admit(3, 2, 2).reasonCode().startsWith("RTS-EXEC-006"));
        assertTrue(SharedCapacity.admit(4, 2, 2).reasonCode().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> SharedCapacity.admit(-1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> SharedCapacity.admit(1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> SharedCapacity.admit(1, 1, 0));
        assertEquals(SharedCapacity.MAX_CONCURRENT_MACHINES, 32);
        assertEquals(SharedCapacity.RETRY_BACKOFF_TICKS, 60L);
        assertEquals(SharedCapacity.MACHINE_WAIT_TIMEOUT_TICKS, 2400L);
    }

    @Test
    void waitBackoffAndTimeoutUseExplicitWaitStartNeverAcquiredTick() {
        assertEquals(160L, SharedCapacity.retryAtTick(100L));
        assertThrows(IllegalArgumentException.class, () -> SharedCapacity.retryAtTick(-1L));
        assertFalse(SharedCapacity.machineWaitTimedOut(100L, 2499L));
        assertTrue(SharedCapacity.machineWaitTimedOut(100L, 2500L));
        assertThrows(IllegalArgumentException.class, () -> SharedCapacity.machineWaitTimedOut(100L, 99L));
        // A claim acquired long ago but never used is not an expired claim; no auto-timeout exists.
        SharedGroup in = input("g-in", SharedKind.INPUT_ITEM, null, 1);
        var scheduler = new com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler(
                new SharedGroupRegistry(List.of(in), 0L));
        scheduler.observeTick(1L);
        var claim = scheduler.tryAcquire("o", 0, "g-in", Set.of("p-in"), com.gtnhrts.rts.api.plan.ClaimKind.LOAD)
                .orElseThrow();
        scheduler.observeTick(99_999L);
        assertEquals(claim, scheduler.ledger().find(claim.claimId()).orElseThrow());
        assertTrue(scheduler.occupiedPorts().contains("p-in"));
    }

    private static void assertAdmission(SharedCapacity.Admission admission, SharedCapacity.Mode mode, int machines,
            int batchesPerMachine, boolean singleFeed) {
        assertEquals(mode, admission.mode());
        assertEquals(machines, admission.machines());
        assertEquals(batchesPerMachine, admission.batchesPerMachine());
        assertEquals(admission.totalBatches(), admission.machines() * admission.batchesPerMachine());
        assertEquals(singleFeed, admission.needsSingleFeed());
        assertTrue(admission.machines() <= SharedCapacity.MAX_CONCURRENT_MACHINES);
    }

    private static void assertRejected(String code, org.junit.jupiter.api.function.Executable action) {
        SharedGroupRegistry.Rejection rejection = assertThrows(SharedGroupRegistry.Rejection.class, action);
        assertEquals(code, rejection.code());
        assertTrue(rejection.getMessage().startsWith(code));
    }
}
