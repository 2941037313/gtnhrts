package com.gtnhrts.rts.automation.machine;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Main-thread bounded exact-key cache (four entries, insertion order). There is no TTL, wall
 * clock, persistence or static state; changing any key component misses.
 */
public final class StationSnapshotCache {

    public static final int CAPACITY = 4;
    private final Map<StationCacheKey, StationSnapshot> entries =
            new LinkedHashMap<StationCacheKey, StationSnapshot>();

    public Optional<StationSnapshot> get(StationCacheKey key) {
        Objects.requireNonNull(key, "key");
        return Optional.ofNullable(entries.get(key));
    }

    public void put(StationCacheKey key, StationSnapshot snapshot) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(snapshot, "snapshot");
        if (!entries.containsKey(key) && entries.size() >= CAPACITY) {
            Iterator<StationCacheKey> iterator = entries.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
        entries.put(key, snapshot);
    }

    public void invalidate(StationCacheKey key) {
        Objects.requireNonNull(key, "key");
        entries.remove(key);
    }

    public void invalidateScope(String scopeKey) {
        Objects.requireNonNull(scopeKey, "scopeKey");
        entries.entrySet().removeIf(entry -> entry.getKey().scopeKey().equals(scopeKey));
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }
}
