package com.gtnhrts.production.execution.actions;

import java.util.function.BooleanSupplier;

/** MOVE_REGION has no transaction receipt. Only the server's matrix updates show progress. */
final class Ae2GridClear {
    enum Step { WAIT, RECLAIM, READY, HOLD }

    private boolean attempted;
    private int remainingTicks;
    private int originalCount;
    private boolean moved;

    boolean pending() { return remainingTicks > 0; }
    boolean movedToMe() { return moved; }

    Step advance(int batchesCompleted, int fillAttempts, int items, BooleanSupplier tryReturn) {
        if (pending()) {
            moved |= items < originalCount;
            if (--remainingTicks > 0 && items > 0) return Step.WAIT;
            remainingTicks = 0;
        }
        if (items == 0) return Step.READY;
        if (batchesCompleted != 0 || fillAttempts != 0) return Step.HOLD;
        if (!attempted) {
            attempted = true;
            if (tryReturn.getAsBoolean()) {
                originalCount = items;
                remainingTicks = 20;
                return Step.WAIT;
            }
        }
        return Step.RECLAIM;
    }
}
