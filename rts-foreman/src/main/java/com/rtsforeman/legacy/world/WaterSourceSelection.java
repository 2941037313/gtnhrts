package com.rtsforeman.legacy.world;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/** 取水前复核计划中的实际位置。站点表可能正在分帧刷新，不能用“暂时不在表中”判断水源已消失。 */
final class WaterSourceSelection {
    private WaterSourceSelection() {}

    static final int UNAVAILABLE = -1;
    static final int UNKNOWN = 0;

    static WorldStation choose(WorldStation planned, Supplier<List<WorldStation>> byDistance,
                               Set<BlockPos3> tried, int needed, ToIntFunction<WorldStation> availableBuckets) {
        int required = Math.max(1, needed);
        int best = UNAVAILABLE;
        WorldStation fallback = null;
        if (planned != null && !tried.contains(planned.pos)) {
            best = availableBuckets.applyAsInt(planned);
            if (best >= required) return planned;
            if (best >= UNKNOWN) fallback = planned;
        }
        for (WorldStation candidate : byDistance.get()) {
            if (tried.contains(candidate.pos) || (planned != null && planned.pos.equals(candidate.pos)
                    && planned.type == candidate.type)) continue;
            int buckets = availableBuckets.applyAsInt(candidate);
            if (buckets >= required) return candidate;
            if (buckets > best) {
                best = buckets;
                fallback = candidate;
            }
        }
        return fallback;
    }
}
