package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropPlotState;
import com.rtsforeman.legacy.world.BlockPos3;

/** 补种后等到正确品种出现，防止高延迟下在同一格反复右键。 */
final class CropPlanting {
    enum Result { WAIT, CONFIRMED, CHANGED, RETRY, FAILED }
    private BlockPos3 target;
    private String crop;
    private int sentAt, attempts;
    private boolean pending;

    boolean pending() { return pending; }
    BlockPos3 target() { return target; }

    void reset() {
        target = null;
        attempts = 0;
        pending = false;
    }

    void sent(BlockPos3 pos, String id, int tick) {
        if (!pos.equals(target) || !CropsNhPlanner.cropIdMatches(id,crop)) attempts = 0;
        target = pos;
        crop = id;
        attempts++;
        sentAt = tick;
        pending = true;
    }

    Result check(CropPlotState plot, int tick) {
        if (plot != null && target.equals(plot.pos) && (plot.weed || plot.crossCrop || !plot.isEmpty())) {
            boolean correct = !plot.weed && CropsNhPlanner.cropIdMatches(plot.cropId,crop);
            reset();
            return correct ? Result.CONFIRMED : Result.CHANGED;
        }
        if (tick - sentAt < 40) return Result.WAIT;
        pending = false;
        return attempts >= 3 ? Result.FAILED : Result.RETRY;
    }
}
