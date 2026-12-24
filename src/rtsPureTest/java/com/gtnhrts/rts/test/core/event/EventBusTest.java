package com.gtnhrts.rts.test.core.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.event.DomainEvent;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.EventCodes;
import com.gtnhrts.rts.core.event.EventDraft;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.event.PublishOutcome;
import com.gtnhrts.rts.core.event.PublishResult;
import com.gtnhrts.rts.core.event.SubscriptionId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class EventBusTest {

    @Test
    void acceptsDeduplicatesAndRejectsInvalidDraftsWithoutConsumingSequence() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<DomainEvent> received = new ArrayList<>();
        bus.subscribe(new SubscriptionId("listener-1"), Set.of(EventTopics.TASK), received::add);
        EventDraft first = draft("task-1", 1L, 10L, Map.of("state", "RUNNING"));
        PublishResult accepted = bus.publish(first);
        assertEquals(PublishOutcome.ACCEPTED, accepted.outcome());
        assertEquals(1L, accepted.seq());
        assertEquals("", accepted.code());
        assertTrue(accepted.delivered());
        assertEquals(1L, bus.lastSeq());
        assertEquals(1, received.size());
        assertEquals("task-1", received.get(0).aggregateId());
        assertEquals("RUNNING", received.get(0).fields().get("state"));

        PublishResult duplicate = bus.publish(draft("task-1", 1L, 11L, Map.of("state", "RUNNING")));
        assertEquals(PublishOutcome.DUPLICATE, duplicate.outcome());
        assertEquals(0L, duplicate.seq());
        assertEquals("", duplicate.code());
        assertFalse(duplicate.delivered());
        assertEquals(1L, bus.lastSeq());
        assertEquals(1, received.size());

        IllegalArgumentException badRevision = assertThrows(IllegalArgumentException.class,
                () -> draft("task-2", 0L, 1L, Map.of()));
        assertTrue(badRevision.getMessage().contains(EventCodes.INVALID_EVENT));
        IllegalArgumentException badTopic = assertThrows(IllegalArgumentException.class,
                () -> new EventDraft(1L, "Bad_Topic", "task-2", 1L, Map.of()));
        assertTrue(badTopic.getMessage().contains(EventCodes.INVALID_EVENT));
        IllegalArgumentException badField = assertThrows(IllegalArgumentException.class,
                () -> draft("task-2", 1L, 1L, Map.of("api_key", "x")));
        assertTrue(badField.getMessage().contains(EventCodes.INVALID_EVENT));
        assertEquals(1L, bus.lastSeq());
        assertEquals(1, received.size());
    }

    @Test
    void staleAndSkippedRevisionsNeverDeliver() {
        DomainEventBus bus = new InMemoryEventBus();
        List<DomainEvent> received = new ArrayList<>();
        bus.subscribe(new SubscriptionId("listener"), Set.of(EventTopics.TASK), received::add);
        assertEquals(1L, bus.publish(draft("agg", 3L, 1L, Map.of("state", "RUNNING"))).seq());
        PublishResult stale = bus.publish(draft("agg", 2L, 2L, Map.of("state", "OLD")));
        assertEquals(PublishOutcome.STALE, stale.outcome());
        assertEquals(0L, stale.seq());
        assertEquals(EventCodes.STALE, stale.code());
        assertFalse(stale.delivered());
        assertEquals(1L, bus.lastSeq());
        assertEquals(1, received.size());
        assertEquals(3L, received.get(0).revision());

        PublishResult gap = bus.publish(draft("agg", 5L, 3L, Map.of("state", "READY")));
        assertEquals(PublishOutcome.ACCEPTED, gap.outcome());
        assertEquals(2L, gap.seq());
        assertEquals(2, received.size());
        assertEquals(5L, received.get(1).revision());
        assertEquals(1, received.get(0).seq());
        assertEquals(2, received.get(1).seq());
        PublishResult duplicate = bus.publish(draft("agg", 5L, 4L, Map.of("state", "READY")));
        assertEquals(PublishOutcome.DUPLICATE, duplicate.outcome());
        assertEquals(2L, bus.lastSeq());
        assertEquals(2, received.size());
    }

    @Test
    void fieldsAreCopiedImmutableAndGuarded() {
        LinkedHashMap<String, String> mutable = new LinkedHashMap<>();
        mutable.put("state", "READY");
        mutable.put("phase", "one");
        EventDraft draft = draft("agg", 1L, 0L, mutable);
        mutable.put("state", "CHANGED");
        assertEquals("READY", draft.fields().get("state"));
        assertThrows(UnsupportedOperationException.class, () -> draft.fields().put("x", "y"));

        LinkedHashMap<String, String> maxFields = new LinkedHashMap<>();
        for (int i = 0; i < EventDraft.MAX_FIELDS; i++) {
            maxFields.put("field-" + i, "x".repeat(EventDraft.MAX_VALUE_LENGTH));
        }
        EventDraft boundary = draft("agg", 1L, 0L, maxFields);
        assertEquals(EventDraft.MAX_FIELDS, boundary.fields().size());
        maxFields.put("field-extra", "x");
        assertThrows(IllegalArgumentException.class, () -> draft("agg", 1L, 0L, maxFields));

        for (String forbidden : List.of("token", "user-token", "client_secret", "password", "apiKey".toLowerCase(),
                "authorization", "session_cookie", "chatlog", "world.seed", "server_address", "playerName".toLowerCase())) {
            IllegalArgumentException rejected = assertThrows(IllegalArgumentException.class,
                    () -> draft("agg", 1L, 0L, Map.of(forbidden, "redacted")));
            assertTrue(rejected.getMessage().contains(EventCodes.INVALID_EVENT));
        }
        assertThrows(IllegalArgumentException.class,
                () -> draft("agg", 1L, 0L, Map.of("state", "x".repeat(257))));
        assertThrows(IllegalArgumentException.class,
                () -> draft("agg", 1L, 0L, Map.of("UpperCase", "x")));
        assertThrows(IllegalArgumentException.class, () -> new EventDraft(1L, "task", "agg", 1L, null));
        @SuppressWarnings({"rawtypes", "unchecked"})
        Map<String, String> nullValue = (Map) new LinkedHashMap(Map.of("state", "x"));
        ((Map) nullValue).put("bad", null);
        assertThrows(IllegalArgumentException.class, () -> new EventDraft(1L, "task", "agg", 1L, nullValue));
        assertTrue(EventTopics.isValid("task"));
        assertTrue(EventTopics.isValid("custom-topic-1"));
        assertFalse(EventTopics.isValid("Task"));
        assertFalse(EventTopics.isValid("a".repeat(33)));
        assertFalse(EventTopics.isValid(null));
        EventDraft finalAsyncFields = new EventDraft(9L, EventTopics.ASYNC, "async-1", 1L, Map.of(
                "operationKey", "op-1",
                "state", "APPLIED",
                "code", "",
                "label", "recalc",
                "submittedTick", "10",
                "completedTick", "12",
                "elapsedMs", "5"));
        assertEquals("op-1", finalAsyncFields.fields().get("operationKey"));
        assertEquals("12", finalAsyncFields.fields().get("completedTick"));
        assertEquals("5", finalAsyncFields.fields().get("elapsedMs"));
        IllegalArgumentException leadingUpperCase = assertThrows(IllegalArgumentException.class,
                () -> new EventDraft(1L, "task", "agg", 1L, Map.of("OperationKey", "x")));
        assertTrue(leadingUpperCase.getMessage().contains(EventCodes.INVALID_EVENT));
        assertThrows(IllegalArgumentException.class,
                () -> new EventDraft(1L, "task", "agg", 1L, Map.of("operationToken", "x")));
        assertEquals(9, EventTopics.BUILT_IN_TOPICS.size());
        assertThrows(IllegalArgumentException.class, () -> new SubscriptionId("bad id!"));
        assertEquals("s-1", new SubscriptionId("s-1").value());
        assertThrows(IllegalArgumentException.class, () -> new SubscriptionId(""));
        assertThrows(IllegalArgumentException.class, () -> new DomainEvent(0L, 1L, "task", "a", 1L, Map.of()));
        assertEquals("RTS-EVT-001", EventCodes.INVALID_EVENT);
        assertEquals("RTS-EVT-008", EventCodes.VIEW_CAPACITY);
    }

    @Test
    void reentrantPublishIsDeliveredInSequenceBeforeOuterReturns() {
        InMemoryEventBus bus = new InMemoryEventBus(8, null);
        List<Long> seqs = new ArrayList<>();
        bus.subscribe(new SubscriptionId("reentrant"), Set.of(EventTopics.TASK), event -> {
            seqs.add(event.seq());
            if (event.revision() == 1L) {
                PublishResult nested = bus.publish(draft("agg", 2L, 2L, Map.of("state", "SECOND")));
                assertEquals(PublishOutcome.ACCEPTED, nested.outcome());
                assertEquals(2L, nested.seq());
            }
        });
        PublishResult outer = bus.publish(draft("agg", 1L, 1L, Map.of("state", "FIRST")));
        assertEquals(PublishOutcome.ACCEPTED, outer.outcome());
        assertEquals(1L, outer.seq());
        assertEquals(List.of(1L, 2L), seqs);
        assertEquals(2L, bus.lastSeq());
    }

    @Test
    void reentrantPublishIsRejectedWhenPendingCapacityIncludingInFlightIsFull() {
        InMemoryEventBus bus = new InMemoryEventBus(1, null);
        List<Long> seqs = new ArrayList<>();
        List<PublishResult> nestedResults = new ArrayList<>();
        bus.subscribe(new SubscriptionId("nested"), Set.of(EventTopics.TASK), event -> {
            seqs.add(event.seq());
            if (event.revision() == 1L) {
                nestedResults.add(bus.publish(draft("agg", 2L, 2L, Map.of("state", "SECOND"))));
            }
        });
        PublishResult outer = bus.publish(draft("agg", 1L, 1L, Map.of("state", "FIRST")));
        assertEquals(PublishOutcome.ACCEPTED, outer.outcome());
        assertEquals(List.of(1L), seqs);
        assertEquals(1, nestedResults.size());
        assertEquals(PublishOutcome.REJECTED, nestedResults.get(0).outcome());
        assertEquals(EventCodes.REJECTED, nestedResults.get(0).code());
        assertEquals(0L, nestedResults.get(0).seq());
        assertEquals(1L, bus.lastSeq());
        PublishResult later = bus.publish(draft("agg", 2L, 3L, Map.of("state", "SECOND")));
        assertEquals(PublishOutcome.ACCEPTED, later.outcome());
        assertEquals(2L, later.seq());
        assertEquals(List.of(1L, 2L), seqs);
    }

    @Test
    void closeIsIdempotentRejectsNewPublishesAndKeepsLastSeq() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<Long> got = new ArrayList<>();
        bus.subscribe(new SubscriptionId("s"), Set.of(EventTopics.TASK), event -> got.add(event.seq()));
        assertFalse(bus.isClosed());
        assertEquals(1L, bus.publish(draft("a", 1L, 1L, Map.of())).seq());
        bus.close();
        bus.close();
        assertTrue(bus.isClosed());
        PublishResult rejected = bus.publish(draft("a", 2L, 2L, Map.of()));
        assertEquals(PublishOutcome.REJECTED, rejected.outcome());
        assertEquals(EventCodes.REJECTED, rejected.code());
        assertEquals(0L, rejected.seq());
        assertEquals(1L, bus.lastSeq());
        assertEquals(List.of(1L), got);
        IllegalArgumentException sub = assertThrows(IllegalArgumentException.class,
                () -> bus.subscribe(new SubscriptionId("late"), Set.of(EventTopics.TASK), event -> { }));
        assertTrue(sub.getMessage().contains(EventCodes.REJECTED));
        assertFalse(bus.unsubscribe(new SubscriptionId("s")));
        assertThrows(IllegalArgumentException.class, () -> bus.publish(null));
        assertThrows(IllegalArgumentException.class, () -> bus.subscribe(new SubscriptionId("n"), null, event -> { }));
    }

    @Test
    void concurrentPublishersReceiveUniqueContiguousSequences() throws InterruptedException {
        int threads = 4;
        int perThread = 50;
        InMemoryEventBus bus = new InMemoryEventBus(1024, null);
        Set<Long> seqs = java.util.concurrent.ConcurrentHashMap.newKeySet();
        AtomicInteger deliveries = new AtomicInteger();
        bus.subscribe(new SubscriptionId("all"), Set.of(EventTopics.TASK), event -> {
            seqs.add(event.seq());
            deliveries.incrementAndGet();
        });
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        PublishResult result = bus.publish(draft("agg-" + Thread.currentThread().getName() + "-" + i,
                                1L, 1L, Map.of("state", "RUNNING")));
                        assertEquals(PublishOutcome.ACCEPTED, result.outcome());
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }, "p026-bus-" + t);
            worker.setDaemon(true);
            worker.start();
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        int total = threads * perThread;
        assertEquals(total, deliveries.get());
        assertEquals(total, seqs.size());
        for (long expected = 1L; expected <= total; expected++) {
            assertTrue(seqs.contains(expected));
        }
        assertEquals(total, bus.lastSeq());
    }

    private static EventDraft draft(String aggregate, long revision, long tick, Map<String, String> fields) {
        return new EventDraft(tick, EventTopics.TASK, aggregate, revision, fields);
    }
}
