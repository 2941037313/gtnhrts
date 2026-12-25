package com.gtnhrts.rts.test.autocore.production.shared;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P068 E01/E03/E04, boundary 1/11/12: explicit group claims, idempotence, release and recovery. */
final class SharedPortSchedulerTest {
    private static SharedGroup group(String id, SharedKind kind, Set<String> ports, int capacity, String fluid) {
        return new SharedGroup(id, kind, Set.of("m1", "m2"), ports, capacity, fluid, "recipe:shared");
    }

    private static PortClaimScheduler scheduler(long rev, SharedGroup... groups) {
        return new PortClaimScheduler(new SharedGroupRegistry(List.of(groups), rev));
    }

    @Test
    void firstExplicitInputClaimWinsSecondWaitsAndOnlyExplicitPortsCanBeRequested() {
        SharedGroup in = group("g-in", SharedKind.INPUT_ITEM, Set.of("p-in", "p2"), 2, null);
        PortClaimScheduler s = scheduler(1L, in);
        s.observeTick(12L);
        Optional<PortClaim> first = s.tryAcquire("order-1", 0, "g-in", Set.of("p-in"), ClaimKind.LOAD);
        assertTrue(first.isPresent());
        assertEquals(ClaimState.HELD, first.orElseThrow().state());
        assertEquals(12L, first.orElseThrow().acquiredTick());
        assertEquals(Set.of("p-in"), s.occupiedPorts());
        assertEquals(List.of(first.orElseThrow()), s.heldBy("g-in"));
        assertFalse(s.canDispatch("order-2", 0, "g-in", Set.of("p-in"), ClaimKind.LOAD));
        assertTrue(s.waitReason("order-2", 0, "g-in", Set.of("p-in"), ClaimKind.LOAD).startsWith("RTS-EXEC-006"));
        assertTrue(s.tryAcquire("order-2", 0, "g-in", Set.of("p-in"), ClaimKind.LOAD).isEmpty());
        assertEquals(1, s.ledger().active().size(), "failed competitor creates no partial claim");
        assertTrue(s.tryAcquire("order-1", 0, "g-in", Set.of("p-in"), ClaimKind.LOAD).orElseThrow()
                .equals(first.orElseThrow()));
        assertEquals(1, s.ledger().all().size(), "same logical retry is idempotent");
        assertTrue(s.waitReason("order-1", 0, "g-in", Set.of("p2"), ClaimKind.LOAD)
                .startsWith("RTS-EXEC-030"));
        assertTrue(s.tryAcquire("order-1", 0, "g-in", Set.of("p-in"), ClaimKind.RUN).isEmpty());
        assertTrue(s.tryAcquire("unknown-order", 0, "no-such-group", Set.of("p-in"), ClaimKind.LOAD).isEmpty());
        assertTrue(s.waitReason("unknown-order", 0, "no-such-group", Set.of("p-in"), ClaimKind.LOAD)
                .startsWith("RTS-EXEC-007"));
        assertTrue(s.waitReason("order-3", 0, "g-in", Set.of("p-adjacent"), ClaimKind.LOAD)
                .startsWith("RTS-EXEC-007"));
        assertTrue(s.tryAcquire("order-3", 0, "g-in", Set.of(), ClaimKind.LOAD).isEmpty(),
                "empty non-energy port request is not inferred from adjacency");
        assertThrows(IllegalArgumentException.class, () -> s.tryAcquire("o", -1, "g-in", Set.of("p-in"), ClaimKind.LOAD));
        assertThrows(NullPointerException.class, () -> s.tryAcquire("o", 0, "g-in", Set.of("p-in"), null));
    }

    @Test
    void groupCapacityCountsHeldAndReleasingClaimsAndReleaseIsSingleDirectional() {
        SharedGroup cap1 = group("g-cap", SharedKind.INPUT_ITEM, Set.of("p-a", "p-b"), 1, null);
        PortClaimScheduler s = scheduler(0L, cap1);
        PortClaim held = s.tryAcquire("o1", 0, "g-cap", Set.of("p-a"), ClaimKind.LOAD).orElseThrow();
        assertTrue(s.tryAcquire("o2", 0, "g-cap", Set.of("p-b"), ClaimKind.LOAD).isEmpty());
        assertTrue(s.waitReason("o2", 0, "g-cap", Set.of("p-b"), ClaimKind.LOAD).startsWith("RTS-EXEC-006"));
        s.beginRelease(held.claimId());
        PortClaim releasing = s.ledger().find(held.claimId()).orElseThrow();
        assertEquals(ClaimState.RELEASING, releasing.state());
        assertTrue(s.occupiedPorts().contains("p-a"), "RELEASING retains occupancy/capacity");
        assertTrue(s.tryAcquire("o2", 0, "g-cap", Set.of("p-b"), ClaimKind.LOAD).isEmpty());
        s.confirmReleased(held.claimId());
        assertEquals(ClaimState.RELEASED, s.ledger().find(held.claimId()).orElseThrow().state());
        assertTrue(s.occupiedPorts().isEmpty());
        assertTrue(s.heldBy("g-cap").isEmpty());
        PortClaim next = s.tryAcquire("o2", 0, "g-cap", Set.of("p-b"), ClaimKind.LOAD).orElseThrow();
        assertEquals(ClaimState.HELD, next.state());
        assertThrows(SharedGroupRegistry.Rejection.class, () -> s.beginRelease(held.claimId()));
        assertThrows(SharedGroupRegistry.Rejection.class, () -> s.confirmReleased(held.claimId()));
        assertEquals(ClaimState.RELEASED, s.ledger().find(held.claimId()).orElseThrow().state());
        assertEquals(List.of(next), s.heldBy("g-cap"));
        SharedGroupRegistry.Rejection unknown = assertThrows(SharedGroupRegistry.Rejection.class,
                () -> s.beginRelease("claim-unknown"));
        assertEquals("RTS-EXEC-030", unknown.code());
    }

    @Test
    void revisionChangeMakesOccupancyStaleAndRecoveryRetainsUnconfirmedClaimsWithoutReplay() {
        SharedGroup in = group("g-rev", SharedKind.INPUT_ITEM, Set.of("p1", "p2"), 2, null);
        PortClaimScheduler s = scheduler(1L, in);
        PortClaim claim = s.tryAcquire("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).orElseThrow();
        assertEquals("", s.waitReason("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD));
        assertFalse(s.observeTopologyRevision(1L));
        assertTrue(s.observeTopologyRevision(2L));
        assertTrue(s.topologyStale());
        assertTrue(s.waitReason("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).startsWith("RTS-EXEC-007"));
        assertTrue(s.tryAcquire("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).isEmpty());
        assertEquals(ClaimState.HELD, s.ledger().find(claim.claimId()).orElseThrow().state());

        s.reconcile(2L, Set.of(claim.claimId()));
        assertFalse(s.topologyStale());
        assertEquals(claim, s.tryAcquire("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).orElseThrow());
        PortClaim second = s.tryAcquire("o2", 0, "g-rev", Set.of("p2"), ClaimKind.LOAD).orElseThrow();
        assertEquals(2, s.heldBy("g-rev").size());

        // A new revision; only second is confirmed still observed. First is unconfirmed and stays held.
        assertTrue(s.observeTopologyRevision(3L));
        s.observeTick(9000L);
        s.reconcile(3L, Set.of(second.claimId()));
        assertEquals(Set.of(claim.claimId()), s.unconfirmedClaimIds());
        assertEquals(ClaimState.HELD, s.ledger().find(claim.claimId()).orElseThrow().state());
        assertEquals(2, s.heldBy("g-rev").size(), "unconfirmed claim is retained blocking, never replayed");
        assertTrue(s.waitReason("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).startsWith("RTS-EXEC-008"));
        assertTrue(s.tryAcquire("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).isEmpty());
        assertTrue(s.tryAcquire("o3", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).isEmpty());
        // acquiredTick (default 0) is not a timeout baseline; explicit timeout needs a wait-start tick.
        assertFalse(SharedCapacityProbe.timedOutByAcquiredTickOnly(s, claim));
        assertFalse(com.gtnhrts.rts.autocore.production.shared.SharedCapacity.machineWaitTimedOut(9000L, 9000L));
        assertTrue(com.gtnhrts.rts.autocore.production.shared.SharedCapacity.machineWaitTimedOut(9000L, 11400L));
        assertEquals(2, s.ledger().all().size(), "recovery never creates duplicate claims");
        s.reconcile(3L, Set.of(claim.claimId(), second.claimId()));
        assertTrue(s.unconfirmedClaimIds().isEmpty());
        assertEquals(claim, s.tryAcquire("o1", 0, "g-rev", Set.of("p1"), ClaimKind.LOAD).orElseThrow());
        assertThrows(SharedGroupRegistry.Rejection.class, () -> s.reconcile(3L, Set.of("unknown-claim")));
        assertThrows(IllegalArgumentException.class, () -> s.observeTopologyRevision(-1L));
    }

    @Test
    void registryRejectsInvalidAndDuplicateExplicitGroupsWithoutInference() {
        SharedGroup valid = group("g", SharedKind.INPUT_ITEM, Set.of("p"), 1, null);
        assertEquals("g", new SharedGroupRegistry(List.of(valid), 0L).require("g").groupId());
        assertEquals(List.of(valid), new SharedGroupRegistry(List.of(valid), 0L).groups());
        for (SharedGroup bad : List.of(
                group("zero", SharedKind.INPUT_ITEM, Set.of("p"), 0, null),
                group("fluid", SharedKind.SHARED_TANK, Set.of("p"), 1, null),
                group("item-fluid", SharedKind.INPUT_ITEM, Set.of("p"), 1, "water"),
                group("no-ports", SharedKind.INPUT_ITEM, Set.of(), 1, null))) {
            SharedGroupRegistry.Rejection rejection = assertThrows(SharedGroupRegistry.Rejection.class,
                    () -> new SharedGroupRegistry(List.of(bad), 0L));
            assertEquals("RTS-EXEC-007", rejection.code(), bad.groupId());
        }
        assertThrows(SharedGroupRegistry.Rejection.class,
                () -> new SharedGroupRegistry(List.of(valid, valid), 0L));
        assertTrue(new SharedGroupRegistry(List.of(valid), 0L).find("absent").isEmpty());
        assertThrows(SharedGroupRegistry.Rejection.class, () -> new SharedGroupRegistry(List.of(valid), 0L).require("absent"));
    }

    /** Tiny test helper: scheduler has no acquiredTick timeout; only an explicit wait-start helper does. */
    private static final class SharedCapacityProbe {
        static boolean timedOutByAcquiredTickOnly(PortClaimScheduler scheduler, PortClaim claim) {
            scheduler.observeTick(claim.acquiredTick() + 100_000L);
            return scheduler.ledger().find(claim.claimId()).orElseThrow().state() != ClaimState.HELD;
        }
    }
}
