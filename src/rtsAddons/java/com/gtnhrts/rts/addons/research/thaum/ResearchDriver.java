package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Single-threaded, instance-local research driver. It plans from a fresh read-only observation,
 * rechecks before every action, reads back after every action and halts on any uncertainty.
 * It never retries a move, never clicks on its own and never sends a second action after a
 * failed or unconfirmed action until a caller explicitly resets after manual review.
 */
public final class ResearchDriver {
    public enum State { IDLE, READY, COMPLETE, STOPPED }

    public enum Status { IDLE, READY, STEP_APPLIED, COMPLETE, REPLAN_REQUIRED, STOPPED }

    public enum StopReason {
        NONE,
        SOURCE_UNAVAILABLE,
        OBSERVATION_INVALID,
        UNSUPPORTED,
        NO_PROOF,
        UNSOLVABLE,
        BUDGET_EXHAUSTED,
        CANCELLED,
        STALE_PLAN_RECOMPUTED,
        PLAN_INVALID,
        ACTION_NOT_APPLIED,
        READBACK_NO_CHANGE,
        READBACK_UNEXPECTED,
        READBACK_UNAVAILABLE,
        ACTION_EXCEPTION,
        REPLAY_HALTED
    }

    public record Outcome(Status status, State state, StopReason reason, ResearchPlan plan,
            int executedMoves, int totalMoves, String messageKey, List<String> evidence) {
        public Outcome {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(messageKey, "messageKey");
            evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
            if (executedMoves < 0 || totalMoves < executedMoves) throw new IllegalArgumentException("move counts");
        }
    }

    private final ResearchObservationSource source;
    private final ResearchInteractionPort port;
    private final ResearchBudget budget;
    private final ResearchDraftStore draftStore;
    private final String draftScope;
    private final List<String> trace = new ArrayList<>();
    private State state = State.IDLE;
    private StopReason reason = StopReason.NONE;
    private ResearchPlan plan;
    private ResearchObservation plannedObservation;
    private int executedMoves, totalMoves;
    private boolean replayLocked;
    private Outcome lastOutcome;

    public ResearchDriver(ResearchObservationSource source, ResearchInteractionPort port, ResearchBudget budget) {
        this(source, port, budget, null, "");
    }

    public ResearchDriver(ResearchObservationSource source, ResearchInteractionPort port, ResearchBudget budget,
            ResearchDraftStore draftStore, String scope) {
        this.source = Objects.requireNonNull(source, "source");
        this.port = Objects.requireNonNull(port, "port");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.draftStore = draftStore;
        this.draftScope = draftStore == null ? "" : ResearchIds.scope(scope);
    }

    public Outcome current() { return lastOutcome != null ? lastOutcome : outcome(Status.IDLE, State.IDLE, StopReason.NONE,
            null, "rts.research.thaum.status.idle"); }

    public boolean replayHalted() { return replayLocked; }

    /** Reads and solves without touching a window. Explicitly usable after an ordinary stop. */
    public Outcome prepare() {
        if (replayLocked) return lockedOutcome();
        trace.clear();
        state = State.IDLE; reason = StopReason.NONE; plan = null; plannedObservation = null;
        executedMoves = 0; totalMoves = 0;
        ResearchReadResult read = readSource();
        if (read == null || read.status() != ResearchReadResult.Status.READY || read.observation() == null) {
            trace.add("source.unavailable");
            state = State.STOPPED; reason = StopReason.SOURCE_UNAVAILABLE;
            return remember(outcome(Status.STOPPED, state, reason, null,
                    read == null ? "rts.research.thaum.reason.unavailable" : read.messageKey()));
        }
        ResearchObservation observation = read.observation();
        ResearchPlan solved;
        try {
            solved = ResearchSolver.solve(observation, budget);
        } catch (RuntimeException invalid) {
            trace.add("solve.invalid");
            state = State.STOPPED; reason = StopReason.OBSERVATION_INVALID;
            return remember(outcome(Status.STOPPED, state, reason, null, "rts.research.thaum.reason.observationInvalid"));
        }
        trace.add("plan." + solved.status());
        trace.add("moves.total=" + solved.moves().size());
        return remember(installPlan(observation, solved, false));
    }

    /**
     * Performs at most one proven move. A changed paper/aspects/window before the action is
     * never clicked on: the old plan is discarded, the new observation is re-solved and the
     * caller gets REPLAN_REQUIRED with the fresh plan. Any ambiguity after sending an action
     * halts further actions until {@link #resetForManualReview()} is called explicitly.
     */
    public Outcome step() {
        if (replayLocked) return lockedOutcome();
        if (state == State.IDLE) return prepare();
        if (state == State.COMPLETE) return lastOutcome != null ? lastOutcome : current();
        if (state == State.STOPPED) return lastOutcome != null ? lastOutcome : current();
        if (plan == null || plan.status() != ResearchPlanStatus.READY || plan.moves().isEmpty()
                || plannedObservation == null) return halt(StopReason.PLAN_INVALID);

        ResearchReadResult read = readSource();
        if (read == null || read.status() != ResearchReadResult.Status.READY || read.observation() == null) {
            trace.add("source.unavailable");
            state = State.STOPPED; reason = StopReason.SOURCE_UNAVAILABLE; plan = null; plannedObservation = null;
            return remember(outcome(Status.STOPPED, state, reason, null,
                    read == null ? "rts.research.thaum.reason.unavailable" : read.messageKey()));
        }
        ResearchObservation now = read.observation();
        if (!sameFact(now, plannedObservation)) {
            trace.add("observation.changed");
            return replan(now);
        }
        ResearchPlanVerifier.Verification check = ResearchPlanVerifier.verify(now, plan);
        if (!check.valid()) { trace.add("plan.invalid"); return halt(StopReason.PLAN_INVALID); }

        ResearchMove move = plan.moves().get(0);
        ResearchObservation expected;
        try {
            expected = ResearchModel.apply(now, move);
        } catch (RuntimeException invalid) {
            trace.add("move.invalid");
            return halt(StopReason.PLAN_INVALID);
        }
        trace.add("step." + (executedMoves + 1) + "." + move.kind());
        ResearchInteractionPort.ActionResult action;
        try {
            action = port.apply(move, now);
        } catch (RuntimeException failed) {
            action = null;
        }
        if (action == null) { trace.add("action.exception"); return halt(StopReason.ACTION_EXCEPTION); }
        trace.add("action." + action.status());

        ResearchReadResult back = readSource();
        if (back == null || back.status() != ResearchReadResult.Status.READY || back.observation() == null) {
            trace.add("readback.unavailable");
            return halt(StopReason.READBACK_UNAVAILABLE);
        }
        ResearchObservation actual = back.observation();
        if (action.status() != ResearchInteractionPort.ActionStatus.APPLIED || !sameFact(actual, expected)) {
            if (action.status() != ResearchInteractionPort.ActionStatus.APPLIED)
                trace.add("action.unconfirmed");
            else if (sameFact(actual, now)) trace.add("readback.nochange");
            else trace.add("readback.unexpected");
            return halt(action.status() != ResearchInteractionPort.ActionStatus.APPLIED
                    ? StopReason.ACTION_NOT_APPLIED
                    : sameFact(actual, now) ? StopReason.READBACK_NO_CHANGE : StopReason.READBACK_UNEXPECTED);
        }

        executedMoves++;
        plannedObservation = actual;
        if (plan.moves().size() == 1) {
            plan = new ResearchPlan(ResearchPlanStatus.COMPLETE, List.of(), plan.proof(), List.of(), plan.budget(), plan.stats());
            state = State.COMPLETE; reason = StopReason.NONE;
            trace.add("goal.complete");
            return remember(outcome(Status.COMPLETE, state, reason, plan, "rts.research.thaum.status.complete"));
        }
        plan = new ResearchPlan(ResearchPlanStatus.READY, plan.moves().subList(1, plan.moves().size()),
                plan.proof(), List.of(), plan.budget(), plan.stats());
        state = State.READY; reason = StopReason.NONE;
        trace.add("step.confirmed");
        return remember(outcome(Status.STEP_APPLIED, state, reason, plan, "rts.research.thaum.status.ready"));
    }

    /** Cooperative explicit cancel between steps; it never sends a compensating click. */
    public Outcome cancel() {
        if (replayLocked) return lockedOutcome();
        if (state == State.COMPLETE) return lastOutcome != null ? lastOutcome : current();
        plan = null; plannedObservation = null; state = State.STOPPED; reason = StopReason.CANCELLED;
        trace.add("cancel");
        return remember(outcome(Status.STOPPED, state, reason, null, "rts.research.thaum.reason.cancelled"));
    }

    /** Clears a post-action halt only after the caller has manually reviewed the table. */
    public void resetForManualReview() {
        replayLocked = false; state = State.IDLE; reason = StopReason.NONE; plan = null; plannedObservation = null;
        executedMoves = 0; totalMoves = 0; trace.clear(); lastOutcome = null;
    }

    private Outcome replan(ResearchObservation now) {
        ResearchPlan solved;
        try {
            solved = ResearchSolver.solve(now, budget);
        } catch (RuntimeException invalid) {
            trace.add("replan.invalid");
            state = State.STOPPED; reason = StopReason.OBSERVATION_INVALID; plan = null; plannedObservation = null;
            return remember(outcome(Status.STOPPED, state, reason, null, "rts.research.thaum.reason.observationInvalid"));
        }
        trace.add("replan." + solved.status());
        Outcome replaced = installPlan(now, solved, true);
        return remember(replaced);
    }

    private Outcome installPlan(ResearchObservation observation, ResearchPlan solved, boolean replan) {
        plan = solved; plannedObservation = observation; executedMoves = 0; totalMoves = solved.moves().size();
        if (solved.status() == ResearchPlanStatus.READY) {
            state = State.READY; reason = replan ? StopReason.STALE_PLAN_RECOMPUTED : StopReason.NONE;
            return outcome(replan ? Status.REPLAN_REQUIRED : Status.READY, state, reason, solved,
                    replan ? "rts.research.thaum.status.replan" : "rts.research.thaum.status.ready");
        }
        if (solved.status() == ResearchPlanStatus.COMPLETE) {
            state = State.COMPLETE; reason = replan ? StopReason.STALE_PLAN_RECOMPUTED : StopReason.NONE;
            return outcome(replan ? Status.REPLAN_REQUIRED : Status.COMPLETE, state, reason, solved,
                    replan ? "rts.research.thaum.status.replan" : "rts.research.thaum.status.complete");
        }
        state = State.STOPPED; reason = reasonFor(solved.status()); plan = null; plannedObservation = null;
        return outcome(Status.STOPPED, state, reason, solved, messageKey(reason));
    }

    private Outcome halt(StopReason why) {
        replayLocked = true; state = State.STOPPED; reason = why; plan = null; plannedObservation = null;
        return remember(outcome(Status.STOPPED, state, why, null, messageKey(why)));
    }

    private Outcome lockedOutcome() {
        state = State.STOPPED; reason = StopReason.REPLAY_HALTED;
        return remember(outcome(Status.STOPPED, state, reason, null, messageKey(reason)));
    }

    private ResearchReadResult readSource() {
        try {
            return source.read();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean sameFact(ResearchObservation left, ResearchObservation right) {
        return left != null && right != null && left.state() == ResearchInterfaceState.READY
                && right.state() == ResearchInterfaceState.READY && Objects.equals(left.windowId(), right.windowId())
                && Objects.equals(left.windowIdentity(), right.windowIdentity())
                && Objects.equals(left.paper(), right.paper()) && Objects.equals(left.rules(), right.rules());
    }

    private static StopReason reasonFor(ResearchPlanStatus status) {
        return switch (status) {
            case UNSUPPORTED -> StopReason.UNSUPPORTED;
            case NO_PROOF -> StopReason.NO_PROOF;
            case UNSOLVABLE -> StopReason.UNSOLVABLE;
            case BUDGET_EXHAUSTED -> StopReason.BUDGET_EXHAUSTED;
            case CANCELLED -> StopReason.CANCELLED;
            default -> StopReason.OBSERVATION_INVALID;
        };
    }

    private static String messageKey(StopReason why) {
        return switch (why) {
            case NONE -> "";
            case SOURCE_UNAVAILABLE -> "rts.research.thaum.reason.unavailable";
            case OBSERVATION_INVALID -> "rts.research.thaum.reason.observationInvalid";
            case UNSUPPORTED -> "rts.research.thaum.reason.unsupported";
            case NO_PROOF -> "rts.research.thaum.reason.noProof";
            case UNSOLVABLE -> "rts.research.thaum.reason.unsolvable";
            case BUDGET_EXHAUSTED -> "rts.research.thaum.reason.budget";
            case CANCELLED -> "rts.research.thaum.reason.cancelled";
            case STALE_PLAN_RECOMPUTED -> "rts.research.thaum.reason.changed";
            case PLAN_INVALID -> "rts.research.thaum.reason.planInvalid";
            case ACTION_NOT_APPLIED -> "rts.research.thaum.reason.actionNotApplied";
            case READBACK_NO_CHANGE, READBACK_UNEXPECTED, READBACK_UNAVAILABLE -> "rts.research.thaum.reason.readback";
            case ACTION_EXCEPTION -> "rts.research.thaum.reason.actionException";
            case REPLAY_HALTED -> "rts.research.thaum.reason.replayHalted";
        };
    }

    private Outcome outcome(Status status, State state, StopReason reason, ResearchPlan plan, String messageKey) {
        return new Outcome(status, state, reason, plan, executedMoves, totalMoves, messageKey, trace);
    }

    private Outcome remember(Outcome value) {
        if (trace.size() > 128) trace.subList(0, trace.size() - 128).clear();
        if (value.evidence().size() != trace.size())
            value = new Outcome(value.status(), value.state(), value.reason(), value.plan(), value.executedMoves(),
                    value.totalMoves(), value.messageKey(), trace);
        if (draftStore != null && plannedObservation != null && value.plan() != null
                && (value.state() == State.READY || value.state() == State.COMPLETE)
                && (value.plan().status() == ResearchPlanStatus.READY || value.plan().status() == ResearchPlanStatus.COMPLETE)) {
            try {
                draftStore.save(new ResearchDraft(draftScope, plannedObservation.paper().id(),
                        plannedObservation.paper().revision(), value.plan().status(), value.plan().moves(),
                        value.executedMoves(), value.messageKey()));
            } catch (RuntimeException unavailable) {
                trace.add("draft.save.failed");
                value = new Outcome(value.status(), value.state(), value.reason(), value.plan(), value.executedMoves(),
                        value.totalMoves(), value.messageKey(), trace);
            }
        }
        lastOutcome = value;
        return value;
    }
}
