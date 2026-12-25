package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import java.util.Objects;

/**
 * Non-BATCH count is the desired number of qualifying target individuals. BATCH count is the
 * desired total accessible target seeds+plants, including existing ones. Stats ZERO means no
 * attribute threshold is requested (BATCH still uses it for parent qualification if non-zero).
 */
public record CropGoal(CropSpeciesId target, CropPlanMode mode, int count, CropStats stats) {
    public CropGoal {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(stats, "stats");
        if (count < 1 || count > 1_000_000) {
            throw new IllegalArgumentException("goal count must be in [1, 1000000]");
        }
    }

    public static CropGoal of(CropSpeciesId target, CropPlanMode mode) {
        return new CropGoal(target, mode, 1, CropStats.ZERO);
    }

    public static CropGoal of(CropSpeciesId target, CropPlanMode mode, int count, CropStats stats) {
        return new CropGoal(target, mode, count, stats);
    }
}
