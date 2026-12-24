package com.gtnhrts.rts.test.core.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.event.DomainEvent;
import com.gtnhrts.rts.core.event.EventDraft;
import com.gtnhrts.rts.core.event.EventFailureHandler;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.event.PublishOutcome;
import com.gtnhrts.rts.core.event.PublishResult;
import com.gtnhrts.rts.core.event.SubscriptionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class EventFailureIsolationTest {

    @Test
    void throwingSubscriberIsReportedOnceAndDoesNotBlockOthersOrLaterEvents() {
        List<SubscriptionId> failedIds = new ArrayList<>();
        List<Long> failedSeqs = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();
        AtomicInteger reporterCalls = new AtomicInteger();
        EventFailureHandler reporter = (id, event, failure) -> {
            reporterCalls.incrementAndGet();
            failedIds.add(id);
            failedSeqs.add(event.seq());
            failures.add(failure);
            throw new IllegalStateException("reporter also fails");
        };
        InMemoryEventBus bus = new InMemoryEventBus(16, reporter);
        List<Long> good = new ArrayList<>();
        SubscriptionId badId = new SubscriptionId("bad");
        bus.subscribe(new SubscriptionId("good-before"), Set.of(EventTopics.TASK), event -> good.add(event.seq()));
        bus.subscribe(badId, Set.of(EventTopics.TASK), event -> {
            throw new IllegalArgumentException("subscriber failure");
        });
        bus.subscribe(new SubscriptionId("good-after"), Set.of(EventTopics.TASK), event -> good.add(event.seq() + 100L));
        PublishResult first = bus.publish(new EventDraft(1L, EventTopics.TASK, "agg", 1L, Map.of()));
        PublishResult second = bus.publish(new EventDraft(2L, EventTopics.TASK, "agg", 2L, Map.of()));
        assertEquals(PublishOutcome.ACCEPTED, first.outcome());
        assertEquals(PublishOutcome.ACCEPTED, second.outcome());
        assertEquals(1L, first.seq());
        assertEquals(2L, second.seq());
        assertEquals(List.of(1L, 101L, 2L, 102L), good);
        assertEquals(2, reporterCalls.get());
        assertEquals(List.of(badId, badId), failedIds);
        assertEquals(List.of(1L, 2L), failedSeqs);
        assertEquals(2, failures.size());
        assertSame(IllegalArgumentException.class, failures.get(0).getClass());
    }

    @Test
    void nullFailureHandlerSwallowsSubscriberFailureAndContinues() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<Long> good = new ArrayList<>();
        bus.subscribe(new SubscriptionId("bad"), Set.of(EventTopics.CONTROL), event -> {
            throw new AssertionError("boom");
        });
        bus.subscribe(new SubscriptionId("good"), Set.of(EventTopics.CONTROL), event -> good.add(event.seq()));
        PublishResult result = bus.publish(new EventDraft(0L, EventTopics.CONTROL, "ctl", 1L, Map.of()));
        assertEquals(PublishOutcome.ACCEPTED, result.outcome());
        assertEquals(List.of(1L), good);
        assertEquals(1L, bus.lastSeq());
    }

    @Test
    void closeDuringDispatchRejectsNestedPublishButCompletesCurrentEvent() {
        InMemoryEventBus bus = new InMemoryEventBus(32, null);
        List<String> log = new ArrayList<>();
        List<PublishResult> nested = new ArrayList<>();
        bus.subscribe(new SubscriptionId("closer"), Set.of(EventTopics.TASK), event -> {
            log.add("closer:" + event.seq());
            bus.close();
            nested.add(bus.publish(new EventDraft(2L, EventTopics.TASK, "agg", 2L, Map.of())));
        });
        bus.subscribe(new SubscriptionId("still-current"), Set.of(EventTopics.TASK), event -> log.add("current:" + event.seq()));
        PublishResult outer = bus.publish(new EventDraft(1L, EventTopics.TASK, "agg", 1L, Map.of()));
        assertEquals(PublishOutcome.ACCEPTED, outer.outcome());
        assertTrue(bus.isClosed());
        assertEquals(List.of("closer:1", "current:1"), log);
        assertEquals(1, nested.size());
        assertEquals(PublishOutcome.REJECTED, nested.get(0).outcome());
        assertEquals(1L, bus.lastSeq());
        PublishResult after = bus.publish(new EventDraft(3L, EventTopics.TASK, "agg", 3L, Map.of()));
        assertEquals(PublishOutcome.REJECTED, after.outcome());
        assertEquals(List.of("closer:1", "current:1"), log);
        assertEquals(1L, bus.lastSeq());
    }
}
