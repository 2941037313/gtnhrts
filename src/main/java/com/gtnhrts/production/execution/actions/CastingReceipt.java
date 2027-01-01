package com.gtnhrts.production.execution.actions;

/** 取件后只核对库存增量。继续操作可重新同步，但不能用新库存覆盖原始基线。 */
final class CastingReceipt {
    enum Result { WAIT, REFRESH, RECEIVED, REVIEW }
    private int ticks;
    private boolean refreshed;

    Result tick(int before, int now, int expected) {
        return tick(before, now, expected, true);
    }

    Result tick(int before, int now, int expected, boolean canRefresh) {
        if (expected > 0 && now - before >= expected) return Result.RECEIVED;
        if (++ticks >= 200) return Result.REVIEW;
        if (ticks >= 30 && !refreshed && canRefresh) {
            refreshed = true;
            return Result.REFRESH;
        }
        return Result.WAIT;
    }

    void restart() {
        ticks = 0;
        refreshed = false;
    }
}
