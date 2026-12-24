package com.gtnhrts.rts.test.core.task.group;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.ledger.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.core.task.group.ChildHandoff;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ChildHandoffTest {
    private record TestKey() implements ResourceKey {
        @Override public ResourceKind kind() { return ResourceKind.ITEM; }
        @Override public Unit unit() { return Unit.COUNT; }
        @Override public String canonical() { return "test:item"; }
    }
    private static SupplyClaim claim(long id, TaskId parent, TaskId child, ClaimState state) {
        return new SupplyClaim(ReservationId.of(new UUID(0L, id)), parent, child, new TestKey(),
                10L, 0L, 0L, state, null, 0L);
    }
    @Test
    void openClaimsFiltersPendingAvailableAndSortsByClaimId() {
        TaskId parent = TaskId.of(new UUID(0L, 100));
        TaskId child = TaskId.of(new UUID(0L, 200));
        SupplyClaim pending = claim(3, parent, child, ClaimState.PENDING);
        SupplyClaim available = claim(1, parent, child, ClaimState.AVAILABLE);
        SupplyClaim consumed = claim(2, parent, child, ClaimState.CONSUMED);
        SupplyClaim released = claim(4, parent, child, ClaimState.RELEASED);
        SupplyClaim lost = claim(5, parent, child, ClaimState.LOST);
        List<SupplyClaim> open = ChildHandoff.openClaims(List.of(pending, consumed, available, released, lost));
        assertEquals(List.of(available, pending), open);
        assertThrows(UnsupportedOperationException.class, () -> open.add(pending));
        assertTrue(ChildHandoff.openClaims(List.of(consumed, released, lost)).isEmpty());
    }
    @Test
    void usableLinkAndReleaseRulesRespectParentChildAndClaimState() {
        TaskId parent = TaskId.of(new UUID(0L, 100));
        TaskId otherParent = TaskId.of(new UUID(0L, 101));
        TaskId child = TaskId.of(new UUID(0L, 200));
        TaskId otherChild = TaskId.of(new UUID(0L, 201));
        SupplyClaim pending = claim(1, parent, child, ClaimState.PENDING);
        SupplyClaim available = claim(2, parent, child, ClaimState.AVAILABLE);
        SupplyClaim consumed = claim(3, parent, child, ClaimState.CONSUMED);
        assertFalse(ChildHandoff.usableByParent(pending, parent));
        assertTrue(ChildHandoff.usableByParent(available, parent));
        assertFalse(ChildHandoff.usableByParent(available, otherParent));
        assertFalse(ChildHandoff.usableByParent(available, null));
        assertTrue(ChildHandoff.linkValid(available, parent, child));
        assertFalse(ChildHandoff.linkValid(available, parent, otherChild));
        assertFalse(ChildHandoff.linkValid(pending, otherParent, child));
        assertFalse(ChildHandoff.linkValid(null, parent, child));
        assertTrue(ChildHandoff.requiresRelease(pending, child, TaskState.CANCELLED));
        assertTrue(ChildHandoff.requiresRelease(available, child, TaskState.FAILED));
        assertFalse(ChildHandoff.requiresRelease(available, child, TaskState.COMPLETED));
        assertFalse(ChildHandoff.requiresRelease(available, otherChild, TaskState.CANCELLED));
        assertFalse(ChildHandoff.requiresRelease(consumed, child, TaskState.CANCELLED));
    }
}
