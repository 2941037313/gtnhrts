package com.gtnhrts.rts.core.event;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/** Reentrant-lock, single-drainer in-memory event bus with bounded pending queue. */
public final class InMemoryEventBus implements DomainEventBus {

    public static final int DEFAULT_MAX_PENDING = 256;

    private final ReentrantLock lock = new ReentrantLock();
    private final int maxPending;
    private final EventFailureHandler failureHandler;
    private final Map<String, Map<String, Long>> lastRevisionByTopic = new HashMap<>();
    private final LinkedHashMap<SubscriptionId, Subscription> subscriptions = new LinkedHashMap<>();
    private final ArrayDeque<DomainEvent> deliveryQueue = new ArrayDeque<>();
    private long seq;
    private boolean draining;
    private boolean closed;

    public InMemoryEventBus(int maxPending, EventFailureHandler failureHandler) {
        if (maxPending < 1) {
            throw new IllegalArgumentException("maxPending must be >= 1");
        }
        this.maxPending = maxPending;
        this.failureHandler = failureHandler;
    }

    public InMemoryEventBus() {
        this(DEFAULT_MAX_PENDING, null);
    }

    @Override
    public PublishResult publish(EventDraft event) {
        if (event == null) {
            throw EventDraft.invalid("event must not be null");
        }
        lock.lock();
        try {
            if (closed) {
                return PublishResult.rejected();
            }
            Map<String, Long> perAggregate =
                    lastRevisionByTopic.computeIfAbsent(event.topic(), ignored -> new HashMap<>());
            Long last = perAggregate.get(event.aggregateId());
            if (last != null) {
                if (event.revision() < last) {
                    return PublishResult.stale();
                }
                if (event.revision() == last) {
                    return PublishResult.duplicate();
                }
            }
            if (deliveryQueue.size() + (draining ? 1 : 0) >= maxPending) {
                return PublishResult.rejected();
            }
            long assigned = ++seq;
            perAggregate.put(event.aggregateId(), event.revision());
            DomainEvent domainEvent = new DomainEvent(assigned, event.tick(), event.topic(),
                    event.aggregateId(), event.revision(), event.fields());
            deliveryQueue.addLast(domainEvent);
            PublishResult result = PublishResult.accepted(assigned);
            if (draining) {
                return result;
            }
            draining = true;
            try {
                while (!deliveryQueue.isEmpty()) {
                    deliver(deliveryQueue.pollFirst());
                }
            } finally {
                draining = false;
                if (closed) {
                    subscriptions.clear();
                }
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    private void deliver(DomainEvent event) {
        List<Map.Entry<SubscriptionId, Subscription>> snapshot =
                new ArrayList<>(subscriptions.entrySet());
        for (Map.Entry<SubscriptionId, Subscription> entry : snapshot) {
            Subscription captured = entry.getValue();
            if (!captured.topics.contains(event.topic())) {
                continue;
            }
            Subscription current = subscriptions.get(entry.getKey());
            if (current != captured) {
                continue;
            }
            try {
                captured.subscriber.onEvent(event);
            } catch (Throwable failure) {
                if (failureHandler != null) {
                    try {
                        failureHandler.onFailure(entry.getKey(), event, failure);
                    } catch (Throwable ignored) {
                        // Failure reporters must not interrupt delivery to later subscribers.
                    }
                }
            }
        }
    }

    @Override
    public void subscribe(SubscriptionId id, Set<String> topics, EventSubscriber subscriber) {
        if (id == null || topics == null || subscriber == null) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " invalid subscription");
        }
        LinkedHashSet<String> topicCopy = new LinkedHashSet<>();
        if (topics.isEmpty()) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " empty topics");
        }
        for (Object raw : topics) {
            if (!(raw instanceof String) || !EventTopics.isValid((String) raw)) {
                throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " invalid topic");
            }
            topicCopy.add((String) raw);
        }
        Set<String> immutableTopics = Collections.unmodifiableSet(topicCopy);
        lock.lock();
        try {
            if (closed) {
                throw new IllegalArgumentException(EventCodes.REJECTED + " bus is closed");
            }
            Subscription existing = subscriptions.get(id);
            if (existing != null) {
                if (existing.topics.equals(immutableTopics) && existing.subscriber == subscriber) {
                    return;
                }
                throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " subscription id already bound");
            }
            subscriptions.put(id, new Subscription(immutableTopics, subscriber));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean unsubscribe(SubscriptionId id) {
        if (id == null) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " null subscription id");
        }
        lock.lock();
        try {
            return subscriptions.remove(id) != null;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long lastSeq() {
        lock.lock();
        try {
            return seq;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            deliveryQueue.clear();
            if (!draining) {
                subscriptions.clear();
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isClosed() {
        lock.lock();
        try {
            return closed;
        } finally {
            lock.unlock();
        }
    }

    private static final class Subscription {
        private final Set<String> topics;
        private final EventSubscriber subscriber;

        private Subscription(Set<String> topics, EventSubscriber subscriber) {
            this.topics = topics;
            this.subscriber = subscriber;
        }
    }
}
