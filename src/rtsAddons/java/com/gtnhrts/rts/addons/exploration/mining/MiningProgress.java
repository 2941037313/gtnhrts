package com.gtnhrts.rts.addons.exploration.mining;

/** Only confirmed receipts/position changes enter these counters; clicks/swings never do. */
public record MiningProgress(int confirmedBroken, int confirmedCollected, int positionProgress, int deposits) {
    public MiningProgress {
        if (confirmedBroken < 0 || confirmedCollected < 0 || positionProgress < 0 || deposits < 0) {
            throw new IllegalArgumentException("progress counters must be >= 0");
        }
    }

    public static MiningProgress initial() {
        return new MiningProgress(0, 0, 0, 0);
    }

    public MiningProgress broken(int delta) {
        return new MiningProgress(Math.addExact(confirmedBroken, Math.max(0, delta)), confirmedCollected,
                positionProgress, deposits);
    }

    public MiningProgress collected(int delta, int depositDelta) {
        return new MiningProgress(confirmedBroken, Math.addExact(confirmedCollected, Math.max(0, delta)),
                positionProgress, Math.addExact(deposits, Math.max(0, depositDelta)));
    }

    public MiningProgress position(int delta) {
        return new MiningProgress(confirmedBroken, confirmedCollected,
                Math.addExact(positionProgress, Math.max(0, delta)), deposits);
    }
}
