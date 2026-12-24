package com.gtnhrts.rts.test.core.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.event.EventCodes;
import com.gtnhrts.rts.core.view.InMemoryViewStore;
import com.gtnhrts.rts.core.view.ViewKey;
import com.gtnhrts.rts.core.view.ViewPublishOutcome;
import com.gtnhrts.rts.core.view.ViewPublishResult;
import com.gtnhrts.rts.core.view.ViewSnapshot;
import com.gtnhrts.rts.core.view.ViewSubscriptionId;
import com.gtnhrts.rts.core.view.ViewSubscriber;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ViewStoreTest {

    @Test
    void revisionsUseCasSemanticsAndNeverOverwriteWithStaleOrConflictingValues() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey key = new ViewKey("task", "task-1");
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, key, 1L, 10L, "v1").outcome());
        ViewPublishResult second = store.publish(String.class, key, 2L, 11L, "v2");
        assertEquals(ViewPublishOutcome.APPLIED, second.outcome());
        assertEquals(2L, second.revision());
        assertEquals("", second.code());
        ViewSnapshot<String> current = store.find(String.class, key).orElseThrow();
        assertEquals("v2", current.value());
        assertEquals(2L, current.revision());
        assertEquals(11L, current.tick());
        assertEquals(key, current.key());

        ViewPublishResult duplicate = store.publish(String.class, key, 2L, 12L, "v2");
        assertEquals(ViewPublishOutcome.DUPLICATE, duplicate.outcome());
        assertEquals(2L, duplicate.revision());
        assertEquals("", duplicate.code());
        ViewPublishResult conflict = store.publish(String.class, key, 2L, 12L, "different");
        assertEquals(ViewPublishOutcome.CONFLICT, conflict.outcome());
        assertEquals(2L, conflict.revision());
        assertEquals(EventCodes.CONFLICT, conflict.code());
        assertEquals("v2", store.find(String.class, key).orElseThrow().value());
        ViewPublishResult stale = store.publish(String.class, key, 1L, 12L, "old");
        assertEquals(ViewPublishOutcome.STALE, stale.outcome());
        assertEquals(2L, stale.revision());
        assertEquals(EventCodes.STALE, stale.code());

        ViewPublishResult gap = store.publish(String.class, key, 4L, 13L, "v4");
        assertEquals(ViewPublishOutcome.APPLIED, gap.outcome());
        assertEquals(4L, gap.revision());
        assertEquals(ViewPublishOutcome.STALE,
                store.publish(String.class, key, 3L, 14L, "late-v3").outcome());
        assertEquals("v4", store.find(String.class, key).orElseThrow().value());
        assertEquals(EventCodes.TYPE_MISMATCH,
                store.publish(Integer.class, key, 5L, 15L, 5).code());
        assertEquals(ViewPublishOutcome.TYPE_MISMATCH,
                store.publish(Integer.class, key, 5L, 15L, 5).outcome());
        assertEquals("v4", store.find(String.class, key).orElseThrow().value());
        IllegalArgumentException mismatch = assertThrows(IllegalArgumentException.class,
                () -> store.find(Integer.class, key));
        assertTrue(mismatch.getMessage().contains(EventCodes.TYPE_MISMATCH));
        assertEquals(Optional.empty(), store.find(Integer.class, new ViewKey("task", "other")));
    }

    @Test
    void keysAreSortedByDomainAndIdAndReturnedAsImmutableCopy() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey taskZ = new ViewKey("task", "z");
        ViewKey taskA = new ViewKey("task", "a");
        ViewKey planB = new ViewKey("plan", "b");
        store.publish(String.class, taskZ, 1L, 0L, "z");
        store.publish(String.class, taskA, 1L, 0L, "a");
        store.publish(String.class, planB, 1L, 0L, "b");
        assertEquals(List.of(planB, taskA, taskZ), store.keys());
        List<ViewKey> snapshot = store.keys();
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(new ViewKey("x", "y")));
        store.publish(String.class, new ViewKey("a", "first"), 1L, 0L, "first");
        assertEquals(List.of(new ViewKey("a", "first"), planB, taskA, taskZ), store.keys());
        assertEquals(List.of(planB, taskA, taskZ), snapshot);
        assertThrows(IllegalArgumentException.class, () -> new ViewKey("Bad_Domain", "x"));
        assertThrows(IllegalArgumentException.class, () -> new ViewKey("task", "bad id"));
        assertThrows(IllegalArgumentException.class, () -> new ViewKey(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ViewSnapshot<String>(null, 1L, 0L, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ViewSnapshot<String>(taskA, 0L, 0L, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ViewSnapshot<String>(taskA, 1L, -1L, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ViewSnapshot<String>(taskA, 1L, 0L, null));
    }

    @Test
    void viewCapacityAndClosedStoreRules() {
        InMemoryViewStore store = new InMemoryViewStore(1, null);
        ViewKey first = new ViewKey("task", "one");
        ViewKey second = new ViewKey("task", "two");
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, first, 1L, 0L, "v1").outcome());
        ViewPublishResult full = store.publish(String.class, second, 1L, 0L, "v2");
        assertEquals(ViewPublishOutcome.REJECTED, full.outcome());
        assertEquals(EventCodes.VIEW_CAPACITY, full.code());
        assertEquals(0L, full.revision());
        assertFalse(store.find(String.class, second).isPresent());
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, first, 2L, 1L, "updated").outcome());
        assertFalse(store.isClosed());
        store.close();
        store.close();
        assertTrue(store.isClosed());
        assertEquals("updated", store.find(String.class, first).orElseThrow().value());
        assertEquals(List.of(first), store.keys());
        ViewPublishResult closedExisting = store.publish(String.class, first, 3L, 2L, "x");
        assertEquals(ViewPublishOutcome.REJECTED, closedExisting.outcome());
        assertEquals(EventCodes.REJECTED, closedExisting.code());
        assertEquals(2L, closedExisting.revision());
        ViewPublishResult closedNew = store.publish(String.class, second, 1L, 2L, "x");
        assertEquals(ViewPublishOutcome.REJECTED, closedNew.outcome());
        assertEquals(0L, closedNew.revision());
        IllegalArgumentException closedSub = assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(new ViewSubscriptionId("late"), String.class, first, snapshot -> { }));
        assertTrue(closedSub.getMessage().contains(EventCodes.REJECTED));
        assertThrows(IllegalArgumentException.class, () -> new InMemoryViewStore(0, null));
        assertThrows(IllegalArgumentException.class, () -> store.publish(String.class, first, 0L, 0L, "x"));
        assertThrows(IllegalArgumentException.class, () -> store.publish(String.class, first, 3L, -1L, "x"));
        assertThrows(IllegalArgumentException.class, () -> store.publish(null, first, 3L, 0L, "x"));
        assertThrows(IllegalArgumentException.class, () -> store.publish(String.class, first, 3L, 0L, null));
    }

    @Test
    void publishResultRejectsInvalidCombinationsAndOutcomeOrderIsFrozen() {
        assertEquals(List.of(ViewPublishOutcome.APPLIED, ViewPublishOutcome.DUPLICATE, ViewPublishOutcome.STALE,
                ViewPublishOutcome.CONFLICT, ViewPublishOutcome.TYPE_MISMATCH, ViewPublishOutcome.REJECTED),
                List.of(ViewPublishOutcome.values()));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewPublishResult(ViewPublishOutcome.APPLIED, 0L, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewPublishResult(ViewPublishOutcome.STALE, 1L, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewPublishResult(ViewPublishOutcome.REJECTED, 0L, "RTS-EVT-001"));
        new ViewPublishResult(ViewPublishOutcome.REJECTED, 0L, EventCodes.REJECTED);
        new ViewPublishResult(ViewPublishOutcome.REJECTED, 0L, EventCodes.VIEW_CAPACITY);
    }
}
