package com.gtnhrts.production.execution;

import com.gtnhrts.world.BlockPos3;
import java.util.List;

/** Only dispatch sleeps. World observation, recovery and idle timers continue every job tick. */
final class IdleDispatchGate {
    record Machine(int stage, int active, int received, int visible, boolean ready, boolean refill,
                   boolean complete, boolean blocked) {}
    record Melt(int stage, boolean melting, int loaded, int liquid) {}
    record State(long bag, int storage, int access, BlockPos3 feet, BlockPos3 grid,
                 boolean queued, boolean paused, int otherMachines, int completed, boolean unblock,
                 List<Machine> machines, List<Melt> melts) {}

    private State previous;
    private long wake;

    void waitUntil(long now, long requested, State state) {
        wake = Math.min(requested, now + 10);
        previous = state;
    }

    void clear() { previous = null; }

    boolean armed(long now) { return previous != null && now < wake; }

    boolean sleep(long now, State current, boolean urgent) {
        if (!urgent && armed(now) && previous.equals(current)) return true;
        clear();
        return false;
    }
}
