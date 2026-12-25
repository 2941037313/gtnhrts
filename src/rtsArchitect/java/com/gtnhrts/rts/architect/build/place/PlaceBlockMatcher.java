package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Pure identity/config comparison; null machineId is a real value, never a wildcard. */
public final class PlaceBlockMatcher {
    private PlaceBlockMatcher() { }
    public static boolean sameIdentity(BlockIdentity actual, BlockIdentity expected) { return actual != null && expected != null && actual.blockId().equals(expected.blockId()) && actual.meta() == expected.meta() && Objects.equals(actual.machineId(), expected.machineId()); }
    public static boolean sameConfig(Map<String,String> actual, Map<String,String> expected) { return actual != null && expected != null && actual.equals(expected); }
    public static Set<String> configDifferences(Map<String,String> actual, Map<String,String> expected) {
        LinkedHashSet<String> keys = new LinkedHashSet<>(); if (actual != null) keys.addAll(actual.keySet()); if (expected != null) keys.addAll(expected.keySet());
        LinkedHashSet<String> diff = new LinkedHashSet<>(); for (String k : keys) if (actual == null || expected == null || !Objects.equals(actual.get(k), expected.get(k))) diff.add(k); return Set.copyOf(diff);
    }
}
