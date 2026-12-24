package com.gtnhrts.rts.test.core.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.event.DomainEvent;
import com.gtnhrts.rts.core.event.EventCodes;
import com.gtnhrts.rts.core.event.EventDraft;
import com.gtnhrts.rts.core.event.EventSubscriber;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.event.PublishOutcome;
import com.gtnhrts.rts.core.event.PublishResult;
import com.gtnhrts.rts.core.event.SubscriptionId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class EventSubscriptionTest {

    @Test
    void subscribeIsIdempotentForSameBindingAndRejectsConflicts() {
        InMemoryEventBus bus = new InMemoryEventBus();
        SubscriptionId id = new SubscriptionId("sub-1");
        List<Long> received = new ArrayList<>();
        EventSubscriber subscriber = event -> received.add(event.seq());
        LinkedHashSet<String> topics = new LinkedHashSet<>(List.of(EventTopics.TASK, EventTopics.PLAN));
        bus.subscribe(id, topics, subscriber);
        bus.subscribe(id, new LinkedHashSet<>(List.of(EventTopics.PLAN, EventTopics.TASK)), subscriber);
        assertEquals(1L, bus.publish(new EventDraft(1L, EventTopics.TASK, "a", 1L, Map.of())).seq());
        assertEquals(List.of(1L), received);
        IllegalArgumentException conflictTopics = assertThrows(IllegalArgumentException.class,
                () -> bus.subscribe(id, Set.of(EventTopics.TASK), subscriber));
        assertTrue(conflictTopics.getMessage().contains(EventCodes.SUBSCRIPTION_CONFLICT));
        IllegalArgumentException conflictSubscriber = assertThrows(IllegalArgumentException.class,
                () -> bus.subscribe(id, topics, event -> received.add(event.seq())));
        assertTrue(conflictSubscriber.getMessage().contains(EventCodes.SUBSCRIPTION_CONFLICT));
        assertEquals(2L, bus.publish(new EventDraft(2L, EventTopics.PLAN, "a", 1L, Map.of())).seq());
        assertEquals(List.of(1L, 2L), received);
        assertTrue(bus.unsubscribe(id));
        assertFalse(bus.unsubscribe(id));
        bus.publish(new EventDraft(3L, EventTopics.TASK, "a", 2L, Map.of()));
        assertEquals(List.of(1L, 2L), received);
        assertThrows(IllegalArgumentException.class, () -> bus.subscribe(id, Set.of(), subscriber));
        assertThrows(IllegalArgumentException.class, () -> bus.subscribe(id, Set.of("BAD"), subscriber));
        assertThrows(IllegalArgumentException.class, () -> bus.subscribe(id, Set.of(EventTopics.TASK), null));
        assertThrows(IllegalArgumentException.class, () -> bus.subscribe(null, Set.of(EventTopics.TASK), subscriber));
        assertThrows(IllegalArgumentException.class, () -> bus.unsubscribe(null));
        assertFalse(bus.unsubscribe(new SubscriptionId("never")));
    }

    @Test
    void reentrantPublishAndChangesDuringDispatchFollowSnapshotAndQueueRules() {
        InMemoryEventBus bus = new InMemoryEventBus(16, null);
        List<String> log = new ArrayList<>();
        SubscriptionId a = new SubscriptionId("a");
        SubscriptionId b = new SubscriptionId("b");
        SubscriptionId c = new SubscriptionId("c");
        EventSubscriber first = new EventSubscriber() {
            @Override
            public void onEvent(DomainEvent event) {
                log.add("a:" + event.seq());
                if (event.revision() == 1L) {
                    assertTrue(bus.unsubscribe(b));
                    bus.subscribe(c, Set.of(EventTopics.TASK), nested -> log.add("c:" + nested.seq()));
                    PublishResult inner = bus.publish(new EventDraft(2L, EventTopics.TASK, "agg", 2L, Map.of()));
                    assertEquals(PublishOutcome.ACCEPTED, inner.outcome());
                    assertEquals(2L, inner.seq());
                    assertEquals(List.of("a:1", "a:2", "c:2"), log);
                }
            }
        };
        bus.subscribe(a, Set.of(EventTopics.TASK), first);
        bus.subscribe(b, Set.of(EventTopics.TASK), event -> log.add("b:" + event.seq()));
        PublishResult outer = bus.publish(new EventDraft(1L, EventTopics.TASK, "agg", 1L, Map.of()));
        assertEquals(PublishOutcome.ACCEPTED, outer.outcome());
        assertEquals(1L, outer.seq());
        assertEquals(List.of("a:1", "a:2", "c:2"), log);
        assertEquals(2L, bus.lastSeq());
    }

    @Test
    void subscriberAddedForSameEventTopicDoesNotReceiveCurrentEvent() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<String> log = new ArrayList<>();
        bus.subscribe(new SubscriptionId("a"), Set.of("task"), event -> {
            log.add("a:" + event.seq());
            bus.subscribe(new SubscriptionId("late"), Set.of("task"), later -> log.add("late:" + later.seq()));
        });
        bus.publish(new EventDraft(1L, "task", "x", 1L, Map.of()));
        assertEquals(List.of("a:1"), log);
        bus.publish(new EventDraft(2L, "task", "x", 2L, Map.of()));
        assertEquals(List.of("a:1", "a:2", "late:2"), log);
    }
}
