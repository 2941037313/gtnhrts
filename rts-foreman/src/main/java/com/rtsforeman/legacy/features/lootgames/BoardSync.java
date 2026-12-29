package com.rtsforeman.legacy.features.lootgames;

/** 一次只允许一个点击在途。扫雷可能一次同步多格，最后一格到达后还要等两次客户端更新。 */
final class BoardSync {
    enum State { READY, WAIT, TIMEOUT }

    private boolean waiting, sampled;
    private int sentAt, changedAt;
    private long sent, last;

    void reset() { waiting = sampled = false; }

    void sent(long fingerprint, int tick) {
        sent = fingerprint;
        sentAt = tick;
        waiting = true;
    }

    State check(long fingerprint, int tick, int settleTicks) {
        if (waiting && sent == fingerprint) return tick - sentAt > 80 ? State.TIMEOUT : State.WAIT;
        if (!sampled || last != fingerprint) {
            sampled = true;
            changedAt = tick;
            last = fingerprint;
        }
        if (tick - changedAt < settleTicks) return State.WAIT;
        waiting = false;
        return State.READY;
    }
}
