package com.gtnhrts.rts.core.view;

import com.gtnhrts.rts.core.event.EventCodes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/** Lock-protected view store; notification callbacks run synchronously on the publishing thread. */
public final class InMemoryViewStore implements ViewStore {

    public static final int DEFAULT_MAX_VIEWS = 4096;
    public static final int MAX_REENTRANT_DEPTH = 16;

    private final ReentrantLock lock = new ReentrantLock();
    private final int maxViews;
    private final ViewFailureHandler failureHandler;
    private final LinkedHashMap<ViewKey, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<ViewSubscriptionId, Registration> subscriptions = new LinkedHashMap<>();
    private boolean closed;
    private int depth;

    public InMemoryViewStore(int maxViews, ViewFailureHandler failureHandler) {
        if (maxViews < 1) {
            throw new IllegalArgumentException("maxViews must be >= 1");
        }
        this.maxViews = maxViews;
        this.failureHandler = failureHandler;
    }

    public InMemoryViewStore() {
        this(DEFAULT_MAX_VIEWS, null);
    }

    @Override
    public <T> ViewPublishResult publish(Class<T> type, ViewKey key, long revision, long tick, T value) {
        if (type == null || key == null || value == null) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " invalid view publish argument");
        }
        if (revision < 1L || tick < 0L) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " invalid view revision/tick");
        }
        lock.lock();
        try {
            Entry existing = entries.get(key);
            if (closed) {
                return new ViewPublishResult(ViewPublishOutcome.REJECTED,
                        existing == null ? 0L : existing.snapshot.revision(), EventCodes.REJECTED);
            }
            if (depth >= MAX_REENTRANT_DEPTH) {
                return new ViewPublishResult(ViewPublishOutcome.REJECTED,
                        existing == null ? 0L : existing.snapshot.revision(), EventCodes.REJECTED);
            }
            depth++;
            try {
                if (existing != null && existing.type != type) {
                    return new ViewPublishResult(ViewPublishOutcome.TYPE_MISMATCH,
                            existing.snapshot.revision(), EventCodes.TYPE_MISMATCH);
                }
                if (existing == null && entries.size() >= maxViews) {
                    return new ViewPublishResult(ViewPublishOutcome.REJECTED, 0L, EventCodes.VIEW_CAPACITY);
                }
                if (existing != null) {
                    long current = existing.snapshot.revision();
                    if (revision < current) {
                        return new ViewPublishResult(ViewPublishOutcome.STALE, current, EventCodes.STALE);
                    }
                    if (revision == current) {
                        if (Objects.equals(existing.snapshot.value(), value)) {
                            return new ViewPublishResult(ViewPublishOutcome.DUPLICATE, current, "");
                        }
                        return new ViewPublishResult(ViewPublishOutcome.CONFLICT, current, EventCodes.CONFLICT);
                    }
                }
                ViewSnapshot<T> snapshot = new ViewSnapshot<>(key, revision, tick, value);
                entries.put(key, new Entry(type, snapshot));
                notifySubscribers(type, key, snapshot);
                return new ViewPublishResult(ViewPublishOutcome.APPLIED, revision, "");
            } finally {
                depth--;
                if (closed && depth == 0) {
                    subscriptions.clear();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private <T> void notifySubscribers(Class<T> type, ViewKey key, ViewSnapshot<T> snapshot) {
        List<Registration> snapshotSubscribers = new ArrayList<>();
        for (Registration registration : subscriptions.values()) {
            if (registration.type == type && registration.key.equals(key)) {
                snapshotSubscribers.add(registration);
            }
        }
        for (Registration captured : snapshotSubscribers) {
            if (subscriptions.get(captured.id) != captured) {
                continue;
            }
            try {
                @SuppressWarnings("unchecked")
                ViewSubscriber<T> subscriber = (ViewSubscriber<T>) captured.subscriber;
                subscriber.onView(snapshot);
            } catch (Throwable failure) {
                if (failureHandler != null) {
                    try {
                        failureHandler.onFailure(captured.id, key, failure);
                    } catch (Throwable ignored) {
                        // Failure reporting must not break other subscribers or later publishes.
                    }
                }
            }
        }
    }

    @Override
    public <T> Optional<ViewSnapshot<T>> find(Class<T> type, ViewKey key) {
        if (type == null || key == null) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " find requires type and key");
        }
        lock.lock();
        try {
            Entry entry = entries.get(key);
            if (entry == null) {
                return Optional.empty();
            }
            if (entry.type != type) {
                throw new IllegalArgumentException(EventCodes.TYPE_MISMATCH + " view type mismatch");
            }
            @SuppressWarnings("unchecked")
            ViewSnapshot<T> snapshot = (ViewSnapshot<T>) entry.snapshot;
            return Optional.of(snapshot);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<ViewKey> keys() {
        lock.lock();
        try {
            ArrayList<ViewKey> sorted = new ArrayList<>(entries.keySet());
            Collections.sort(sorted);
            return Collections.unmodifiableList(sorted);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public <T> void subscribe(ViewSubscriptionId id, Class<T> type, ViewKey key, ViewSubscriber<T> subscriber) {
        if (id == null || type == null || key == null || subscriber == null) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " invalid view subscription");
        }
        lock.lock();
        try {
            if (closed) {
                throw new IllegalArgumentException(EventCodes.REJECTED + " view store is closed");
            }
            Registration existing = subscriptions.get(id);
            if (existing != null) {
                if (existing.type == type && existing.key.equals(key) && existing.subscriber == subscriber) {
                    return;
                }
                throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " view subscription id already bound");
            }
            subscriptions.put(id, new Registration(id, type, key, subscriber));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean unsubscribe(ViewSubscriptionId id) {
        if (id == null) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " null view subscription id");
        }
        lock.lock();
        try {
            return subscriptions.remove(id) != null;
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
            if (depth == 0) {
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

    private static final class Entry {
        private final Class<?> type;
        private final ViewSnapshot<?> snapshot;

        private Entry(Class<?> type, ViewSnapshot<?> snapshot) {
            this.type = type;
            this.snapshot = snapshot;
        }
    }

    private static final class Registration {
        private final ViewSubscriptionId id;
        private final Class<?> type;
        private final ViewKey key;
        private final Object subscriber;

        private Registration(ViewSubscriptionId id, Class<?> type, ViewKey key, Object subscriber) {
            this.id = id;
            this.type = type;
            this.key = key;
            this.subscriber = subscriber;
        }
    }
}
