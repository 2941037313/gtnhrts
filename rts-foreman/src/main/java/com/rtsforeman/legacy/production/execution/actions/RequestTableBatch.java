package com.rtsforeman.legacy.production.execution.actions;

/** One outstanding LogisticsPipes order per fetch. Amounts are item counts. */
final class RequestTableBatch {
    private int outstanding;
    private int lastCount;
    private int quietTicks;
    private int waitTicks;

    static boolean partialSuccess(int received, int stage) {
        return received > 0 && stage >= 0;
    }

    boolean pending() {
        return outstanding > 0;
    }

    int limitMove(int available) {
        return pending() ? Math.min(available, outstanding) : available;
    }

    int start(int needed, int space, int stackLimit) {
        if (pending()) throw new IllegalStateException("Previous LP order still in transit");
        outstanding = Math.min(needed, Math.min(space, stackLimit));
        lastCount = quietTicks = waitTicks = 0;
        return outstanding;
    }

    // Several packets can merge in the same slot while the cursor is moving.
    boolean ready(int onTable) {
        if (onTable != lastCount) {
            lastCount = onTable;
            quietTicks = 0;
        }
        waitTicks++;
        return onTable > 0 && ++quietTicks >= (onTable < outstanding ? 20 : 4);
    }

    boolean timedOut() {
        return waitTicks >= 600;
    }

    boolean credit(int gain, int slotGain, int needed) {
        if (gain <= 0 || gain != slotGain || gain > needed || (pending() && gain > outstanding)) return false;
        if (pending()) outstanding -= gain;
        lastCount = quietTicks = waitTicks = 0;
        return true;
    }
}
