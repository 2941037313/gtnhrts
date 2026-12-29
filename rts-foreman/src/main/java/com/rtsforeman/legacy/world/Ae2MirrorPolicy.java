package com.rtsforeman.legacy.world;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import java.util.Map;

/** A grid reference, when exposed by the client, takes priority over stock observations. */
final class Ae2MirrorPolicy {
    private Ae2MirrorPolicy() {}

    static boolean same(Object first, Object second, Map<ItemKey, Integer> a, Map<ItemKey, Integer> b,
                        long observedApartMs) {
        if (first != null && second != null) return first == second;
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        // Do not infer a relationship from small, stale or merely overlapping inventories.
        int size = Math.max(a.size(), b.size());
        if (size < 8 || observedApartMs > 60_000L || observedApartMs < 0) return false;
        int allowance = Math.max(1, size / 100);
        if (Math.abs(a.size() - b.size()) > allowance) return false;
        int differences = 0;
        for (var e : a.entrySet()) {
            Integer other = b.get(e.getKey());
            if (e.getValue().equals(other)) continue;
            if (++differences > allowance || Math.abs((long) e.getValue() - (other == null ? 0 : other)) > 64)
                return false;
        }
        for (var e : b.entrySet()) {
            if (!a.containsKey(e.getKey()) && (++differences > allowance || e.getValue() > 64)) return false;
        }
        return true;
    }
}
