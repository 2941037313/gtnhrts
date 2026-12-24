package com.gtnhrts.rts.core.event;

import java.util.Set;

/** Pure in-process domain event bus. Subscribers run synchronously on the publishing thread. */
public interface DomainEventBus {

    PublishResult publish(EventDraft event);

    void subscribe(SubscriptionId id, Set<String> topics, EventSubscriber subscriber);

    boolean unsubscribe(SubscriptionId id);

    long lastSeq();

    void close();

    boolean isClosed();
}
