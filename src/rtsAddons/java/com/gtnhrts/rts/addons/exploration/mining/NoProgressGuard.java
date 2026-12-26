package com.gtnhrts.rts.addons.exploration.mining;

import java.util.Objects;

/** Windowed no-progress detector driven only by confirmed progress signals; ignores clicks/swings. */
public final class NoProgressGuard {
    public record State(long windowStartTick, int noProgressWindows, boolean stopped) {
        public State {
            if (windowStartTick < 0 || noProgressWindows < 0) throw new IllegalArgumentException("state invalid");
        }
    }

    public record Result(State state, boolean recheckRequested, boolean stopped, MiningStopReason reason) {
        public Result {
            Objects.requireNonNull(state, "state");
            if (stopped && reason != MiningStopReason.NO_PROGRESS) {
                throw new IllegalArgumentException("stopped needs NO_PROGRESS");
            }
            if (!stopped && reason != null) throw new IllegalArgumentException("running has no reason");
        }
    }

    private NoProgressGuard() {
    }

    public static State start(long tick) {
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        return new State(tick, 0, false);
    }

    public static Result observe(State state, long tick, boolean confirmedProgress, boolean inFlight,
            MiningPolicy policy) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(policy, "policy");
        if (tick < 0 || tick < state.windowStartTick()) throw new IllegalArgumentException("tick must not go back");
        if (state.stopped()) return new Result(state, false, true, MiningStopReason.NO_PROGRESS);
        if (confirmedProgress) return new Result(new State(tick, 0, false), false, false, null);
        if (inFlight) return new Result(state, false, false, null);
        if (tick - state.windowStartTick() < policy.noProgressTicks()) {
            return new Result(state, false, false, null);
        }
        int windows = state.noProgressWindows() + 1;
        if (windows >= policy.maxNoProgressWindows()) {
            return new Result(new State(tick, policy.maxNoProgressWindows(), true), false, true,
                    MiningStopReason.NO_PROGRESS);
        }
        return new Result(new State(tick, windows, false), true, false, null);
    }
}
