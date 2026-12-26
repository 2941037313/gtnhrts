package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import java.util.Objects;

/** One in-memory planning/result session; all mutable transitions are synchronized by the engine. */
public final class PlanSession implements CancelToken {
    public enum State {
        REQUESTED, PLANNING, READY, NO_SOLUTION, BUDGET_EXHAUSTED, CANCELLED, UNSUPPORTED,
        WAITING_FOR_SELECTION, STALE;

        PlanStatus planStatus() {
            return switch (this) {
                case READY -> PlanStatus.READY;
                case NO_SOLUTION -> PlanStatus.NO_SOLUTION;
                case BUDGET_EXHAUSTED -> PlanStatus.BUDGET_EXHAUSTED;
                case CANCELLED -> PlanStatus.CANCELLED;
                case UNSUPPORTED -> PlanStatus.UNSUPPORTED;
                case WAITING_FOR_SELECTION -> PlanStatus.WAITING_FOR_SELECTION;
                case STALE, REQUESTED, PLANNING -> PlanStatus.STALE;
            };
        }

        static State of(PlanStatus status) {
            return switch (status) {
                case READY -> READY;
                case NO_SOLUTION -> NO_SOLUTION;
                case BUDGET_EXHAUSTED -> BUDGET_EXHAUSTED;
                case CANCELLED -> CANCELLED;
                case UNSUPPORTED -> UNSUPPORTED;
                case WAITING_FOR_SELECTION -> WAITING_FOR_SELECTION;
                case STALE -> STALE;
            };
        }

        boolean terminal() {
            return this == CANCELLED || this == STALE || this == NO_SOLUTION || this == BUDGET_EXHAUSTED
                    || this == UNSUPPORTED;
        }
    }

    private final PlanId planId;
    private final String requestId;
    private final long generation;
    private final long worldRevision;
    private final String inputHash;
    private final String policyHash;
    private final PlanId previewOf;
    private State state = State.REQUESTED;
    private boolean consumed;
    private boolean cancelRequested;
    private Plan plan;

    PlanSession(PlanId planId, PlanRequest request, PlanId previewOf) {
        this.planId = Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(request, "request");
        this.requestId = request.requestId().value();
        this.generation = request.generation();
        this.worldRevision = request.worldRevision();
        this.inputHash = PlanHashes.inputHash(request);
        this.policyHash = PlanHashes.policyHash(request.policy(), request.budget());
        this.previewOf = previewOf;
    }

    public PlanId planId() { return planId; }
    public String requestId() { return requestId; }
    public long generation() { return generation; }
    public long worldRevision() { return worldRevision; }
    public String inputHash() { return inputHash; }
    public String policyHash() { return policyHash; }
    public PlanId previewOf() { return previewOf; }
    public synchronized State state() { return state; }
    public synchronized boolean consumed() { return consumed; }
    public synchronized Plan plan() { return plan; }
    @Override public synchronized boolean isCancelled() { return cancelRequested || state == State.CANCELLED; }

    synchronized boolean beginPlanning() {
        if (state != State.REQUESTED || cancelRequested) return false;
        state = State.PLANNING;
        return true;
    }

    synchronized void complete(Plan value) {
        Objects.requireNonNull(value, "value");
        plan = value;
        state = cancelRequested || value.status() == PlanStatus.CANCELLED ? State.CANCELLED : State.of(value.status());
    }

    synchronized boolean markConsumed() {
        if (consumed) return false;
        consumed = true;
        return true;
    }

    synchronized boolean requestCancel() {
        if (state.terminal() || cancelRequested) return false;
        cancelRequested = true;
        return true;
    }

    synchronized void markCancelled(Plan replacement) {
        cancelRequested = true;
        state = State.CANCELLED;
        if (replacement != null) plan = replacement;
    }

    synchronized void markStale(Plan replacement) {
        state = State.STALE;
        if (replacement != null) plan = replacement;
    }

    synchronized void replacePlan(Plan replacement) {
        if (replacement != null) plan = replacement;
    }

    synchronized boolean casState(State expected, State next) {
        if (state != expected) return false;
        state = next;
        return true;
    }
}
