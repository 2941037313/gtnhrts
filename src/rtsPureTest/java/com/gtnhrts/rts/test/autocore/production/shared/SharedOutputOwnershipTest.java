package com.gtnhrts.rts.test.autocore.production.shared;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P068 E03-E04, X02, boundaries 5-7/10-11: single owner, whole-member/empty confirmation and handoff. */
final class SharedOutputOwnershipTest {
    private static SharedGroup output(String id, Set<String> ports, int capacity) {
        return new SharedGroup(id, SharedKind.OUTPUT_ITEM, Set.of("member-a", "member-b"), ports, capacity, null,
                "recipe:shared-output");
    }

    private static PortClaimScheduler scheduler(long rev, SharedGroup group) {
        return new PortClaimScheduler(new SharedGroupRegistry(List.of(group), rev));
    }

    private static void collectAll(PortClaimScheduler s, String claimId) {
        s.outputs().recordMemberCollected(claimId, "member-a");
        s.outputs().recordMemberCollected(claimId, "member-b");
    }

    @Test
    void firstOwnerLocksAllOutputPortsAndLateMembersOrBusyCollectorCannotStealOwnership() {
        SharedGroup group = output("out-g", Set.of("p1", "p2"), 2);
        PortClaimScheduler s = scheduler(5L, group);
        PortClaim first = s.tryAcquire("order-1", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).orElseThrow();
        assertEquals(ClaimState.HELD, first.state());
        OutputOwner expected = new OutputOwner("order-1", 0, first.claimId());
        assertEquals(Optional.of(expected), s.outputs().ownerOfGroup("out-g"));
        assertEquals(Optional.of(expected), s.outputs().ownerOfClaim(first.claimId()));
        assertEquals(Optional.of(expected), s.outputs().ownerOfPort("p1"));
        assertEquals(Optional.of(expected), s.outputs().ownerOfPort("p2"));
        assertEquals(Set.of("p1", "p2"), s.outputs().ownedPorts());
        assertEquals(Set.of("p1", "p2"), s.occupiedPorts());
        assertTrue(s.tryAcquire("order-2", 0, "out-g", Set.of("p1"), ClaimKind.COLLECT).isEmpty());
        assertTrue(s.waitReason("order-2", 0, "out-g", Set.of("p1"), ClaimKind.COLLECT)
                .startsWith("RTS-EXEC-012"));
        assertEquals(first, s.tryAcquire("order-1", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT)
                .orElseThrow(), "own retry is idempotent and cannot double-own");
        assertTrue(s.tryAcquire("order-1", 1, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).isEmpty(),
                "another stage of the same order is another claimant");

        assertRejected("RTS-EXEC-007", () -> s.outputs().recordMemberCollected(first.claimId(), "outsider"));
        assertEquals(List.of("member-a", "member-b"), s.outputs().uncollectedMembers(first.claimId()));
        s.outputs().recordMemberCollected(first.claimId(), "member-a");
        s.outputs().recordMemberCollected(first.claimId(), "member-a");
        assertEquals(List.of("member-b"), s.outputs().uncollectedMembers(first.claimId()));
        assertFalse(s.outputs().allMembersCollected(first.claimId()));
        assertEquals(Optional.of(expected), s.outputs().ownerOfPort("p1"));
    }

    @Test
    void releaseRequiresAllMembersAndEveryPortEmptyAtOneRevisionThenReleasesExactlyOnce() {
        SharedGroup group = output("out-g", Set.of("p1", "p2"), 1);
        PortClaimScheduler s = scheduler(5L, group);
        PortClaim first = s.tryAcquire("order-1", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).orElseThrow();
        String id = first.claimId();
        assertRejected("RTS-EXEC-013", () -> s.beginRelease(id));
        assertEquals(ClaimState.HELD, s.ledger().find(id).orElseThrow().state());
        assertFalse(s.outputs().canRelease(id));

        s.outputs().recordMemberCollected(id, "member-a");
        s.outputs().recordMemberCollected(id, "member-b");
        assertTrue(s.outputs().canClaim(group, Set.of("p1", "p2"), new OutputOwner("order-1", 0, id)));
        assertRejected("RTS-EXEC-013", () -> s.beginRelease(id));
        assertRejected("RTS-EXEC-013", () -> s.outputs().confirmPortEmpty(id, "not-claim-port", 5L));
        // The first call above threw before changing data.
        assertTrue(s.outputs().confirmPortEmpty(id, "p1", 5L));
        assertEquals(1, s.outputs().emptyCheckCount(id));
        assertFalse(s.outputs().confirmPortEmpty(id, "p1", 5L), "same port/revision is cached");
        assertEquals(1, s.outputs().emptyCheckCount(id));
        assertFalse(s.outputs().canRelease(id));
        assertRejected("RTS-EXEC-013", () -> s.beginRelease(id));

        assertTrue(s.outputs().confirmPortEmpty(id, "p2", 4L));
        assertFalse(s.outputs().canRelease(id), "mixed topology revisions are not a stable empty bus");
        assertEquals(Optional.empty(), s.outputs().confirmedEmptyRevision(id));
        assertTrue(s.outputs().confirmPortEmpty(id, "p2", 5L));
        assertFalse(s.outputs().confirmPortEmpty(id, "p2", 5L));
        assertEquals(3, s.outputs().emptyCheckCount(id), "only distinct port/revision confirmations count");
        assertEquals(Optional.of(5L), s.outputs().confirmedEmptyRevision(id));
        assertTrue(s.outputs().canRelease(id));
        assertTrue(s.outputs().canClaim(group, Set.of("p1", "p2"), new OutputOwner("order-1", 0, id)));

        s.beginRelease(id);
        assertEquals(ClaimState.RELEASING, s.ledger().find(id).orElseThrow().state());
        assertEquals(Optional.of(new OutputOwner("order-1", 0, id)), s.outputs().ownerOfGroup("out-g"),
                "ownership survives RELEASING until confirmed release");
        assertTrue(s.occupiedPorts().containsAll(Set.of("p1", "p2")));
        assertTrue(s.tryAcquire("order-2", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).isEmpty());
        assertTrue(s.waitReason("order-2", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT)
                .startsWith("RTS-EXEC-012"));

        s.confirmReleased(id);
        assertEquals(ClaimState.RELEASED, s.ledger().find(id).orElseThrow().state());
        assertEquals(Optional.empty(), s.outputs().ownerOfGroup("out-g"));
        assertEquals(Optional.empty(), s.outputs().ownerOfClaim(id));
        assertEquals(Optional.empty(), s.outputs().ownerOfPort("p1"));
        assertTrue(s.outputs().ownedPorts().isEmpty());
        assertTrue(s.occupiedPorts().isEmpty());
        assertRejected("RTS-EXEC-030", () -> s.beginRelease(id));
        assertRejected("RTS-EXEC-030", () -> s.confirmReleased(id));
        assertEquals(ClaimState.RELEASED, s.ledger().find(id).orElseThrow().state());
        assertTrue(s.tryAcquire("order-1", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).isEmpty(),
                "released logical claim is not replayed as active");
        assertTrue(s.waitReason("order-1", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT)
                .startsWith("RTS-EXEC-030"));

        PortClaim second = s.tryAcquire("order-2", 0, "out-g", Set.of("p1", "p2"), ClaimKind.COLLECT).orElseThrow();
        assertNotEquals(first.claimId(), second.claimId());
        assertEquals(new OutputOwner("order-2", 0, second.claimId()), s.outputs().ownerOfGroup("out-g").orElseThrow());
        assertRejected("RTS-EXEC-012", () -> s.outputs().recordMemberCollected(first.claimId(), "member-a"));
        // A previous empty confirmation does not authorize the new owner to release.
        collectAll(s, second.claimId());
        assertFalse(s.outputs().canRelease(second.claimId()));
        assertRejected("RTS-EXEC-013", () -> s.beginRelease(second.claimId()));
    }

    @Test
    void onlyOwnerIncrementAboveBaselineAndWholeBatchAllowanceCanBeCounted() {
        SharedGroup group = output("out-g", Set.of("p1"), 1);
        PortClaimScheduler s = scheduler(0L, group);
        PortClaim claim = s.tryAcquire("order-1", 0, "out-g", Set.of("p1"), ClaimKind.COLLECT).orElseThrow();
        String id = claim.claimId();
        assertEquals(0L, s.outputs().claimable(id, 200, 200, 3, 4), "old stock is not this order's output");
        assertEquals(0L, s.outputs().claimable(id, 199, 200, 3, 4));
        assertEquals(5L, s.outputs().claimable(id, 205, 200, 3, 4));
        assertEquals(12L, s.outputs().claimable(id, 220, 200, 3, 4), "capped by total batches * quantum");
        assertEquals(0L, s.outputs().claimable(id, 100, 50, 0, 4));
        assertThrows(IllegalArgumentException.class, () -> s.outputs().claimable(id, -1, 0, 1, 1));
        assertRejected("RTS-EXEC-012", () -> s.outputs().claimable("unknown-claim", 1, 0, 1, 1));
        // The coordinator records only this ownership; it never adds to stock/reservations.
        assertEquals(1, s.outputs().ownedPorts().size());
        assertEquals(ClaimState.HELD, s.ledger().find(id).orElseThrow().state());
    }

    @Test
    void directCoordinatorRejectsMissingOwnerDuplicateClaimAndInvalidCalls() {
        SharedGroup group = output("out-g", Set.of("p1"), 1);
        PortClaimScheduler s = scheduler(0L, group);
        PortClaim claim = s.tryAcquire("order-1", 0, "out-g", Set.of("p1"), ClaimKind.COLLECT).orElseThrow();
        OutputOwner owner = new OutputOwner("order-1", 0, claim.claimId());
        assertFalse(s.outputs().canClaim(group, Set.of("p1"), new OutputOwner("order-1", 0, "claim-other")));
        assertThrows(SharedGroupRegistry.Rejection.class,
                () -> s.outputs().recordMemberCollected("missing-claim", "member-a"));
        assertThrows(SharedGroupRegistry.Rejection.class,
                () -> s.outputs().release(claim.claimId()));
        assertEquals(Optional.of(owner), s.outputs().ownerOfGroup("out-g"));
        assertTrue(s.outputs().canClaim(group, Set.of("p1"), owner));
        assertFalse(s.outputs().canClaim(group, Set.of("p-other"), owner));
        SharedGroup wrongKind = new SharedGroup("wrong", SharedKind.INPUT_ITEM, Set.of("member-a"), Set.of("p1"), 1,
                null, "r");
        assertThrows(SharedGroupRegistry.Rejection.class,
                () -> s.outputs().canClaim(wrongKind, Set.of("p1"), owner));
    }

    private static void assertRejected(String code, org.junit.jupiter.api.function.Executable action) {
        SharedGroupRegistry.Rejection rejection = assertThrows(SharedGroupRegistry.Rejection.class, action);
        assertEquals(code, rejection.code());
    }
}
