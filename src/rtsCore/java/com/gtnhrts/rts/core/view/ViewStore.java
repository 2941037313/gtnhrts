package com.gtnhrts.rts.core.view;

import java.util.List;
import java.util.Optional;

/** Pure in-process read-only view store with CAS by revision and typed snapshots. */
public interface ViewStore {

    <T> ViewPublishResult publish(Class<T> type, ViewKey key, long revision, long tick, T value);

    <T> Optional<ViewSnapshot<T>> find(Class<T> type, ViewKey key);

    List<ViewKey> keys();

    <T> void subscribe(ViewSubscriptionId id, Class<T> type, ViewKey key, ViewSubscriber<T> subscriber);

    boolean unsubscribe(ViewSubscriptionId id);

    void close();

    boolean isClosed();
}
