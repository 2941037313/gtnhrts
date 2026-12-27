package com.gtnhrts.interaction.open;

import com.gtnhrts.world.BlockPos3;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 复合目标寻路失败才排除整组。走到其中一格却点不到时，其他格仍值得试。 */
public final class ApproachCandidates {
    private final Set<BlockPos3> remaining;
    private List<BlockPos3> active;
    private static final int BATCH = 24;

    public ApproachCandidates(List<BlockPos3> ranked, List<BlockPos3> preferred) {
        remaining = new LinkedHashSet<>(ranked);
        active = preferred.stream().filter(remaining::contains).distinct().toList();
        if (active.isEmpty()) active = remaining.stream().limit(BATCH).toList();
    }

    public List<BlockPos3> current() { return active; }

    public List<BlockPos3> advance(BlockPos3 attempted, boolean noPath) {
        if (noPath) {
            remaining.removeAll(active);
        } else {
            // 提前停步或惯性滑行时，实际点击的格子可能不在首选组内。
            remaining.remove(attempted);
            if (!active.contains(attempted)) return active;
        }
        active = remaining.stream().limit(BATCH).toList();
        return active;
    }
}
