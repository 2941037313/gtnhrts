package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.build.FormationResult;
import com.gtnhrts.rts.api.build.FormationState;
import java.util.*;

/** Bounded 256-entry LRU; only FORMED/INCOMPLETE are cached, UNKNOWN is never stored. */
public final class FormationCache {
    public static final int CAPACITY = 256;
    private final LinkedHashMap<FormationCacheKey, FormationResult> entries =
            new LinkedHashMap<>(16, 0.75f, true);
    public synchronized Optional<FormationResult> get(FormationCacheKey key) {
        Objects.requireNonNull(key, "key");
        FormationResult value = entries.get(key);
        return Optional.ofNullable(value);
    }
    public synchronized boolean put(FormationCacheKey key, FormationResult result) {
        Objects.requireNonNull(key, "key"); Objects.requireNonNull(result, "result");
        if (result.state() == FormationState.UNKNOWN) return false;
        entries.put(key, result);
        while (entries.size() > CAPACITY) {
            Iterator<Map.Entry<FormationCacheKey, FormationResult>> it = entries.entrySet().iterator();
            it.next(); it.remove();
        }
        return true;
    }
    public synchronized void invalidate(FormationCacheKey key) { entries.remove(key); }
    public synchronized void clear() { entries.clear(); }
    public synchronized int size() { return entries.size(); }
}
