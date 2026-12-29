package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropPlotState;
import com.rtsforeman.legacy.world.BlockPos3;

/** 第二根架再点一次会被拆掉，等服务端同步地块后再决定是否需要补点。 */
final class CrossStickPlacement {
    enum Result { WAIT, CONFIRMED, OCCUPIED, RETRY, FAILED }
    private BlockPos3 target;
    private boolean base;
    private int sentAt;
    private int attempts;
    private boolean pending;

    boolean pending() { return pending; }
    BlockPos3 target() { return target; }
    boolean base() { return base; }

    void reset() {
        target = null;
        attempts = 0;
        pending = false;
    }

    void sent(BlockPos3 pos, boolean firstStick, int tick) {
        if (!pos.equals(target) || base != firstStick) attempts = 0;
        target = pos;
        base = firstStick;
        attempts++;
        sentAt = tick;
        pending = true;
    }

    Result check(CropPlotState plot, int tick) {
        if (plot != null && target.equals(plot.pos)) {
            if (plot.weed || !plot.isEmpty()) {
                reset();
                return Result.OCCUPIED;
            }
            if (base || plot.crossCrop) {
                reset();
                return Result.CONFIRMED;
            }
        }
        // 通常每 20 tick 同步一次，留出三个周期。超时后由规划器重新检查亲本与地块。
        if (tick - sentAt < 60) return Result.WAIT;
        pending = false;
        return attempts >= 3 ? Result.FAILED : Result.RETRY;
    }
}
