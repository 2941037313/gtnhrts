package com.gtnhrts.production.execution.actions;

/** 取件后只核对库存增量。继续操作可重新同步，但不能用新库存覆盖原始基线。 */
final class CastingReceipt {
    enum Result { WAIT, REFRESH, RECEIVED, REVIEW }
    private int ticks;

    Result tick(int before, int now, int expected) {
        if (expected > 0 && now - before >= expected) return Result.RECEIVED;
        if (++ticks == 30) return Result.REFRESH;
        return ticks >= 200 ? Result.REVIEW : Result.WAIT;
    }

    void restart() { ticks = 0; }
}
