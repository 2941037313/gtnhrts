package com.gtnhrts.rts.architect.build.driver;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;

/** Strict stage lifecycle; illegal transitions are rejected without changing state. */
public final class BuildStageMachine {
    public enum State {
        IDLE, WAITING_MATERIAL, DISPATCHING, AWAITING_RESULT, VERIFYING, STAGE_DONE, ACCEPTED, FAILED, CANCELLED
    }

    private static final Map<State, EnumSet<State>> ALLOWED = new EnumMap<>(State.class);
    static {
        ALLOWED.put(State.IDLE, EnumSet.of(State.WAITING_MATERIAL, State.DISPATCHING, State.FAILED, State.CANCELLED));
        ALLOWED.put(State.WAITING_MATERIAL, EnumSet.of(State.DISPATCHING, State.FAILED, State.CANCELLED));
        ALLOWED.put(State.DISPATCHING, EnumSet.of(State.AWAITING_RESULT, State.VERIFYING, State.STAGE_DONE,
                State.WAITING_MATERIAL, State.FAILED, State.CANCELLED));
        ALLOWED.put(State.AWAITING_RESULT, EnumSet.of(State.VERIFYING, State.DISPATCHING, State.WAITING_MATERIAL,
                State.FAILED, State.CANCELLED));
        ALLOWED.put(State.VERIFYING, EnumSet.of(State.STAGE_DONE, State.DISPATCHING, State.FAILED, State.CANCELLED));
        ALLOWED.put(State.STAGE_DONE, EnumSet.of(State.DISPATCHING, State.WAITING_MATERIAL, State.ACCEPTED,
                State.FAILED, State.CANCELLED));
        ALLOWED.put(State.ACCEPTED, EnumSet.noneOf(State.class));
        ALLOWED.put(State.FAILED, EnumSet.noneOf(State.class));
        ALLOWED.put(State.CANCELLED, EnumSet.noneOf(State.class));
    }

    private State state = State.IDLE;

    public State state() { return state; }
    public boolean isTerminal() { return state == State.ACCEPTED || state == State.FAILED || state == State.CANCELLED; }
    public boolean canTransition(State next) {
        return next != null && ALLOWED.get(state).contains(next);
    }
    public boolean transition(State next) {
        if (!canTransition(next)) return false;
        state = next;
        return true;
    }
    public void reset() { state = State.IDLE; }
}
