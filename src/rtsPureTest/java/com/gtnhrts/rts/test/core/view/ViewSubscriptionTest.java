package com.gtnhrts.rts.test.core.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.event.EventCodes;
import com.gtnhrts.rts.core.view.InMemoryViewStore;
import com.gtnhrts.rts.core.view.ViewFailureHandler;
import com.gtnhrts.rts.core.view.ViewKey;
import com.gtnhrts.rts.core.view.ViewPublishOutcome;
import com.gtnhrts.rts.core.view.ViewPublishResult;
import com.gtnhrts.rts.core.view.ViewSnapshot;
import com.gtnhrts.rts.core.view.ViewSubscriptionId;
import com.gtnhrts.rts.core.view.ViewSubscriber;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class ViewSubscriptionTest {

    @Test
    void subscriberReceivesOnlyAppliedRevisionAfterSubscription() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey key = new ViewKey("task", "task-1");
        store.publish(String.class, key, 1L, 1L, "before");
        ViewSubscriptionId id = new ViewSubscriptionId("view-sub-1");
        List<String> values = new ArrayList<>();
        List<Long> revisions = new ArrayList<>();
        ViewSubscriber<String> subscriber = snapshot -> {
            values.add(snapshot.value());
            revisions.add(snapshot.revision());
        };
        store.subscribe(id, String.class, key, subscriber);
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, key, 2L, 2L, "v2").outcome());
        assertEquals(List.of("v2"), values);
        store.publish(String.class, key, 2L, 3L, "v2");
        store.publish(String.class, key, 2L, 3L, "conflict");
        store.publish(String.class, key, 1L, 3L, "stale");
        store.publish(Integer.class, key, 3L, 3L, 3);
        assertEquals(List.of("v2"), values);
        store.publish(String.class, key, 3L, 4L, "v3");
        assertEquals(List.of("v2", "v3"), values);
        assertEquals(List.of(2L, 3L), revisions);
        assertTrue(store.unsubscribe(id));
        assertFalse(store.unsubscribe(id));
        store.publish(String.class, key, 4L, 5L, "v4");
        assertEquals(List.of("v2", "v3"), values);
    }

    @Test
    void subscriptionIdIsIdempotentAndConflictsPreserveOriginalBinding() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey key = new ViewKey("task", "task-1");
        ViewKey other = new ViewKey("task", "task-2");
        ViewSubscriptionId id = new ViewSubscriptionId("sub");
        List<String> got = new ArrayList<>();
        ViewSubscriber<String> original = snapshot -> got.add(snapshot.value());
        store.subscribe(id, String.class, key, original);
        store.subscribe(id, String.class, key, original);
        IllegalArgumentException conflictKey = assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(id, String.class, other, original));
        assertTrue(conflictKey.getMessage().contains(EventCodes.SUBSCRIPTION_CONFLICT));
        assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(id, String.class, key, snapshot -> got.add("different")));
        assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(id, Integer.class, key, snapshot -> { }));
        store.publish(String.class, key, 1L, 0L, "v1");
        assertEquals(List.of("v1"), got);
        assertThrows(IllegalArgumentException.class,
                () -> new ViewSubscriptionId("bad id!"));
        assertThrows(IllegalArgumentException.class, () -> new ViewSubscriptionId(""));
        assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(null, String.class, key, original));
        assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(new ViewSubscriptionId("x"), null, key, original));
        assertThrows(IllegalArgumentException.class,
                () -> store.subscribe(new ViewSubscriptionId("x"), String.class, key, null));
        assertThrows(IllegalArgumentException.class, () -> store.unsubscribe(null));
    }

    @Test
    void callbackFailuresAreIsolatedAndUnsubscribeOrSubscribeDuringDispatchIsHonored() {
        List<ViewSubscriptionId> failedIds = new ArrayList<>();
        AtomicInteger reporterCalls = new AtomicInteger();
        ViewFailureHandler reporter = (id, key, failure) -> {
            reporterCalls.incrementAndGet();
            failedIds.add(id);
            throw new IllegalStateException("reporter failed");
        };
        InMemoryViewStore store = new InMemoryViewStore(4096, reporter);
        ViewKey key = new ViewKey("task", "task-1");
        List<String> log = new ArrayList<>();
        ViewSubscriptionId controller = new ViewSubscriptionId("controller");
        ViewSubscriptionId skipped = new ViewSubscriptionId("skipped");
        ViewSubscriptionId failing = new ViewSubscriptionId("failing");
        ViewSubscriptionId good = new ViewSubscriptionId("good");
        ViewSubscriptionId late = new ViewSubscriptionId("late");
        store.subscribe(controller, String.class, key, snapshot -> {
            log.add("controller:" + snapshot.value());
            if ("v2".equals(snapshot.value())) {
                assertTrue(store.unsubscribe(skipped));
                store.subscribe(late, String.class, key, lateSnapshot -> log.add("late:" + lateSnapshot.value()));
            }
        });
        store.subscribe(skipped, String.class, key, snapshot -> log.add("skipped:" + snapshot.value()));
        store.subscribe(failing, String.class, key, snapshot -> {
            log.add("failing:" + snapshot.value());
            throw new RuntimeException("callback boom");
        });
        store.subscribe(good, String.class, key, snapshot -> log.add("good:" + snapshot.value()));
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, key, 2L, 1L, "v2").outcome());
        assertEquals(List.of("controller:v2", "failing:v2", "good:v2"), log);
        assertEquals(1, reporterCalls.get());
        assertEquals(List.of(failing), failedIds);
        ViewPublishResult v3 = store.publish(String.class, key, 3L, 2L, "v3");
        assertEquals(ViewPublishOutcome.APPLIED, v3.outcome());
        assertEquals(List.of("controller:v2", "failing:v2", "good:v2",
                "controller:v3", "failing:v3", "good:v3", "late:v3"), log);
        assertEquals(2, reporterCalls.get());
        assertEquals(List.of(failing, failing), failedIds);
    }

    @Test
    void reentrantPublishAllowsSixteenActiveLevelsThenRejectsWithoutChangingState() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey key = new ViewKey("task", "nested");
        AtomicInteger callbacks = new AtomicInteger();
        AtomicReference<ViewPublishResult> rejected = new AtomicReference<>();
        store.subscribe(new ViewSubscriptionId("nested"), String.class, key, snapshot -> {
            int value = Integer.parseInt(snapshot.value());
            callbacks.incrementAndGet();
            if (value < 16) {
                ViewPublishResult inner = store.publish(String.class, key,
                        snapshot.revision() + 1L, snapshot.tick() + 1L, Integer.toString(value + 1));
                assertEquals(ViewPublishOutcome.APPLIED, inner.outcome());
            } else if (value == 16) {
                rejected.set(store.publish(String.class, key,
                        snapshot.revision() + 1L, snapshot.tick() + 1L, "17"));
            }
        });
        ViewPublishResult outer = store.publish(String.class, key, 1L, 0L, "1");
        assertEquals(ViewPublishOutcome.APPLIED, outer.outcome());
        assertEquals(16, callbacks.get());
        assertEquals(ViewPublishOutcome.REJECTED, rejected.get().outcome());
        assertEquals(EventCodes.REJECTED, rejected.get().code());
        assertEquals(16L, rejected.get().revision());
        ViewSnapshot<String> current = store.find(String.class, key).orElseThrow();
        assertEquals(16L, current.revision());
        assertEquals("16", current.value());
        assertEquals(15L, current.tick());
        ViewPublishResult afterUnwind = store.publish(String.class, key, 17L, 16L, "17");
        assertEquals(ViewPublishOutcome.APPLIED, afterUnwind.outcome());
        assertEquals(17, callbacks.get());
    }

    @Test
    void closeDuringNotificationKeepsCurrentCallbackSetAndStopsFutureNotifications() {
        InMemoryViewStore store = new InMemoryViewStore();
        ViewKey key = new ViewKey("plan", "p1");
        List<String> log = new ArrayList<>();
        store.subscribe(new ViewSubscriptionId("closer"), String.class, key, snapshot -> {
            log.add("closer:" + snapshot.value());
            store.close();
        });
        store.subscribe(new ViewSubscriptionId("second"), String.class, key, snapshot -> log.add("second:" + snapshot.value()));
        assertEquals(ViewPublishOutcome.APPLIED, store.publish(String.class, key, 1L, 0L, "v1").outcome());
        assertTrue(store.isClosed());
        assertEquals(List.of("closer:v1", "second:v1"), log);
        assertEquals(ViewPublishOutcome.REJECTED, store.publish(String.class, key, 2L, 1L, "v2").outcome());
        assertEquals("v1", store.find(String.class, key).orElseThrow().value());
        assertEquals(List.of("closer:v1", "second:v1"), log);
        assertFalse(store.unsubscribe(new ViewSubscriptionId("closer")));
    }
}
