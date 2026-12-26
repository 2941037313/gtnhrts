package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable material shortage for one item key derived from the projection model. */
public record MaterialGap(ItemKey key, int required, int available, int missing, List<Integer> stageIndexes) {
    public MaterialGap {
        Objects.requireNonNull(key, "key");
        if (required < 0 || available < 0 || missing < 0 || missing != Math.max(0, required - available))
            throw new IllegalArgumentException("invalid material gap amounts");
        Objects.requireNonNull(stageIndexes, "stageIndexes");
        List<Integer> stages = new ArrayList<>(stageIndexes);
        for (Integer index : stages)
            if (index == null || index < 0) throw new IllegalArgumentException("invalid stage index");
        stages = List.copyOf(new java.util.TreeSet<>(stages));
        stageIndexes = stages;
    }
}
