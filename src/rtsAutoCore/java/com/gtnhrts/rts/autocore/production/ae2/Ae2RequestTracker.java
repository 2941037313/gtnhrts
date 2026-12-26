package com.gtnhrts.rts.autocore.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure, instance-local AE2 request state tracker. It owns immutable request records and window
 * interruption streaks only; it never talks to AE2, sends packets, writes patterns/CPUs or touches
 * the reservation ledger. The same requestId is never re-recorded or re-submitted; a continuation
 * gets a fresh requestId and at most one successor per original request.
 */
public final class Ae2RequestTracker {
    public static final long DEFAULT_UNCONFIRMED_TICKS = 120L;
    public static final int DEFAULT_MAX_WINDOW_INTERRUPTS = 2;

    private final long unconfirmedTicks;
    private final int maxWindowInterrupts;
    private final LinkedHashMap<String, Ae2Request> requests = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> windowStreak = new LinkedHashMap<>();

    public Ae2RequestTracker() {
        this(DEFAULT_UNCONFIRMED_TICKS, DEFAULT_MAX_WINDOW_INTERRUPTS, List.of());
    }

    public Ae2RequestTracker(long unconfirmedTicks, int maxWindowInterrupts) {
        this(unconfirmedTicks, maxWindowInterrupts, List.of());
    }

    public Ae2RequestTracker(long unconfirmedTicks, int maxWindowInterrupts, Collection<Ae2Request> restored) {
        if (unconfirmedTicks <= 0L) throw new IllegalArgumentException("unconfirmedTicks must be > 0");
        if (maxWindowInterrupts <= 0) throw new IllegalArgumentException("maxWindowInterrupts must be > 0");
        this.unconfirmedTicks = unconfirmedTicks;
        this.maxWindowInterrupts = maxWindowInterrupts;
        Objects.requireNonNull(restored, "restored");
        for (Ae2Request record : restored) {
            Objects.requireNonNull(record, "restored request");
            if (record.state() == Ae2RequestState.DRAFT) throw new IllegalArgumentException("DRAFT is not a stored record");
            if (requests.putIfAbsent(record.requestId(), record) != null)
                throw new IllegalArgumentException("duplicate restored requestId");
        }
    }

    public long unconfirmedTicks() { return unconfirmedTicks; }
    public int maxWindowInterrupts() { return maxWindowInterrupts; }

    /** Idempotently records a new DRAFT request; an already-known requestId returns its original record. */
    public synchronized Ae2Request record(Ae2Request draft) {
        Objects.requireNonNull(draft, "draft");
        Ae2Request existing = requests.get(draft.requestId());
        if (existing != null) return existing;
        if (draft.state() != Ae2RequestState.DRAFT)
            throw new IllegalArgumentException("only DRAFT may be recorded");
        if (draft.requested() <= 0 || draft.confirmed() != 0)
            throw new IllegalArgumentException("new request needs requested > 0 and confirmed == 0");
        String continuationOf = draft.continuationOf();
        if (continuationOf != null) {
            Ae2Request original = requests.get(continuationOf);
            if (original == null) throw new IllegalArgumentException("unknown continuationOf");
            Ae2RequestState originalState = original.state();
            if (originalState != Ae2RequestState.PARTIAL && originalState != Ae2RequestState.TIMEOUT
                    && originalState != Ae2RequestState.STORAGE_UNAVAILABLE)
                throw new IllegalArgumentException("original request is not terminally continuable");
            if (!original.orderId().equals(draft.orderId()) || !original.stageId().equals(draft.stageId())
                    || original.kind() != draft.kind() || !original.gridIdentity().equals(draft.gridIdentity())
                    || !original.key().equals(draft.key()))
                throw new IllegalArgumentException("continuation must preserve order/stage/kind/grid/key");
            if (originalState == Ae2RequestState.PARTIAL
                    && !original.terminalRef().equals(draft.terminalRef()))
                throw new IllegalArgumentException("partial continuation stays on the same terminal");
            if (original.confirmed() >= original.requested()
                    || draft.requested() != original.requested() - original.confirmed())
                throw new IllegalArgumentException("continuation requested must equal the original remaining amount");
            for (Ae2Request stored : requests.values()) {
                if (continuationOf.equals(stored.continuationOf()))
                    throw new IllegalArgumentException("original request already has a continuation");
            }
        }
        Ae2Request stored = new Ae2Request(draft.requestId(), draft.orderId(), draft.stageId(), continuationOf,
                draft.kind(), draft.gridIdentity(), draft.terminalRef(), draft.key(), draft.requested(), 0,
                Ae2RequestState.RECORDED, 0L, draft.evidence());
        requests.put(stored.requestId(), stored);
        return stored;
    }

    public synchronized Optional<Ae2Request> find(String requestId) {
        if (requestId == null) return Optional.empty();
        return Optional.ofNullable(requests.get(requestId));
    }

    public synchronized List<Ae2Request> records() { return List.copyOf(requests.values()); }

    public synchronized int interruptions(String requestId) {
        require(requestId);
        return windowStreak.getOrDefault(requestId, 0);
    }

    /** The one allowed transition RECORDED -> SUBMITTED; returns the new immutable projection. */
    public synchronized Ae2Request beginSubmit(String requestId, long tick, String evidence) {
        Ae2Request current = require(requestId);
        requireState(current, Ae2RequestState.RECORDED, "beginSubmit");
        requireTick(tick);
        Objects.requireNonNull(evidence, "evidence");
        Ae2Request next = copy(current, Ae2RequestState.SUBMITTED, current.confirmed(), tick, evidence);
        store(next);
        return next;
    }

    /** SUBMITTED -> AWAITING after an accepted dispatch (or a fail-closed uncertain dispatch). */
    public synchronized Ae2Request markAwaiting(String requestId, long tick, String evidence) {
        Ae2Request current = require(requestId);
        requireState(current, Ae2RequestState.SUBMITTED, "markAwaiting");
        requireTickAtOrAfter(current, tick);
        Objects.requireNonNull(evidence, "evidence");
        Ae2Request next = copy(current, Ae2RequestState.AWAITING, current.confirmed(), current.submittedTick(), evidence);
        store(next);
        return next;
    }

    /** A non-interrupting pending/stale poll remains waiting and clears a prior empty interrupt streak. */
    public synchronized Ae2Request notePending(String requestId, long tick, String evidence) {
        Ae2Request current = require(requestId);
        if (current.state() != Ae2RequestState.AWAITING && current.state() != Ae2RequestState.WINDOW_INTERRUPTED)
            throw new IllegalStateException("pending requires AWAITING or WINDOW_INTERRUPTED");
        if (current.state() == Ae2RequestState.AWAITING) requireTickAtOrAfter(current, tick);
        Objects.requireNonNull(evidence, "evidence");
        windowStreak.remove(requestId);
        Ae2Request next = copy(current, Ae2RequestState.AWAITING, current.confirmed(), current.submittedTick(), evidence);
        store(next);
        return next;
    }

    /**
     * Applies one receipt to an in-flight request. Only CONFIRMED/PARTIAL progress changes the
     * confirmed amount. An unconfirmed/stale receipt keeps the exact prior amount; an explicit
     * FAILED receipt is terminal without counting any unconfirmed amount.
     */
    public synchronized Ae2Request applyReceipt(String requestId, ReceiptStatus status, int observedConfirmed,
            long tick, String evidence) {
        Ae2Request current = require(requestId);
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(evidence, "evidence");
        if (current.state() != Ae2RequestState.AWAITING && current.state() != Ae2RequestState.WINDOW_INTERRUPTED)
            throw new IllegalStateException("receipt requires an in-flight request");
        requireTickAtOrAfter(current, tick);
        if (observedConfirmed < 0 || observedConfirmed > current.requested())
            throw new IllegalArgumentException("observedConfirmed out of range");
        switch (status) {
            case CONFIRMED -> {
                if (observedConfirmed != current.requested())
                    throw new IllegalArgumentException("CONFIRMED receipt must confirm the whole requested amount");
                windowStreak.remove(requestId);
                Ae2Request next = copy(current, Ae2RequestState.CONFIRMED, current.requested(), current.submittedTick(), evidence);
                store(next);
                return next;
            }
            case PARTIAL -> {
                if (observedConfirmed <= current.confirmed() || observedConfirmed >= current.requested())
                    throw new IllegalArgumentException("PARTIAL receipt must add a strict partial amount");
                windowStreak.remove(requestId);
                Ae2Request next = copy(current, Ae2RequestState.PARTIAL, observedConfirmed, current.submittedTick(), evidence);
                store(next);
                return next;
            }
            case UNCONFIRMED, STALE -> {
                Ae2Request next = copy(current, current.state(), current.confirmed(), current.submittedTick(), evidence);
                store(next);
                return next;
            }
            case FAILED -> {
                Ae2Request next = copy(current, Ae2RequestState.FAILED, current.confirmed(), current.submittedTick(), evidence);
                store(next);
                return next;
            }
            default -> throw new IllegalArgumentException("unsupported receipt status");
        }
    }

    /** Counts one window interruption; the second consecutive interruption becomes terminal FAILED. */
    public synchronized Ae2Request markWindowInterrupted(String requestId, long tick, String evidence) {
        Ae2Request current = require(requestId);
        Objects.requireNonNull(evidence, "evidence");
        if (current.state() != Ae2RequestState.SUBMITTED && current.state() != Ae2RequestState.AWAITING
                && current.state() != Ae2RequestState.WINDOW_INTERRUPTED)
            throw new IllegalStateException("window interrupt requires an in-flight request");
        requireTickAtOrAfter(current, tick);
        int streak = current.state() == Ae2RequestState.WINDOW_INTERRUPTED
                ? windowStreak.getOrDefault(requestId, 1) + 1 : 1;
        windowStreak.put(requestId, streak);
        Ae2RequestState nextState = streak >= maxWindowInterrupts
                ? Ae2RequestState.FAILED : Ae2RequestState.WINDOW_INTERRUPTED;
        Ae2Request next = copy(current, nextState, current.confirmed(), current.submittedTick(), evidence);
        store(next);
        return next;
    }

    /** Explicit terminal failure without changing confirmed amounts; terminal states are idempotent. */
    public synchronized Ae2Request fail(String requestId, Ae2RequestState terminal, long tick, String evidence) {
        Ae2Request current = require(requestId);
        Objects.requireNonNull(terminal, "terminal");
        Objects.requireNonNull(evidence, "evidence");
        if (terminal != Ae2RequestState.FAILED && terminal != Ae2RequestState.PERMISSION_DENIED
                && terminal != Ae2RequestState.STORAGE_UNAVAILABLE && terminal != Ae2RequestState.TIMEOUT)
            throw new IllegalArgumentException("not an explicit failure state");
        if (isTerminal(current.state())) return current;
        requireTick(tick);
        if (current.state() != Ae2RequestState.RECORDED && current.state() != Ae2RequestState.SUBMITTED
                && current.state() != Ae2RequestState.AWAITING && current.state() != Ae2RequestState.WINDOW_INTERRUPTED)
            throw new IllegalStateException("current state cannot fail explicitly");
        if (current.state() != Ae2RequestState.RECORDED) requireTickAtOrAfter(current, tick);
        Ae2Request next = copy(current, terminal, current.confirmed(), current.submittedTick(), evidence);
        store(next);
        return next;
    }

    /** Timeout check helper for the adapter after a pending receipt: no arrival for 120 ticks. */
    public synchronized boolean timeoutDue(String requestId, long tick) {
        Ae2Request current = require(requestId);
        requireTick(tick);
        if (current.state() != Ae2RequestState.AWAITING && current.state() != Ae2RequestState.WINDOW_INTERRUPTED)
            return false;
        if (tick < current.submittedTick()) return false;
        return tick - current.submittedTick() >= unconfirmedTicks;
    }

    /** Updates only the stable evidence token while preserving state/counters. */
    public synchronized Ae2Request annotate(String requestId, String evidence) {
        Ae2Request current = require(requestId);
        Objects.requireNonNull(evidence, "evidence");
        Ae2Request next = copy(current, current.state(), current.confirmed(), current.submittedTick(), evidence);
        store(next);
        return next;
    }

    private static boolean isTerminal(Ae2RequestState state) {
        return state == Ae2RequestState.CONFIRMED || state == Ae2RequestState.PARTIAL
                || state == Ae2RequestState.FAILED || state == Ae2RequestState.PERMISSION_DENIED
                || state == Ae2RequestState.STORAGE_UNAVAILABLE || state == Ae2RequestState.TIMEOUT;
    }

    private Ae2Request require(String requestId) {
        Objects.requireNonNull(requestId, "requestId");
        Ae2Request current = requests.get(requestId);
        if (current == null) throw new IllegalArgumentException("unknown AE2 requestId");
        return current;
    }

    private static void requireState(Ae2Request current, Ae2RequestState expected, String operation) {
        if (current.state() != expected)
            throw new IllegalStateException(operation + " requires " + expected + " but was " + current.state());
    }

    private static void requireTick(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
    }

    private static void requireTickAtOrAfter(Ae2Request current, long tick) {
        requireTick(tick);
        if (tick < current.submittedTick())
            throw new IllegalArgumentException("tick must not precede submittedTick");
    }

    private void store(Ae2Request next) {
        requests.put(next.requestId(), next);
    }

    private static Ae2Request copy(Ae2Request current, Ae2RequestState state, int confirmed, long submittedTick,
            String evidence) {
        return new Ae2Request(current.requestId(), current.orderId(), current.stageId(), current.continuationOf(),
                current.kind(), current.gridIdentity(), current.terminalRef(), current.key(), current.requested(),
                confirmed, state, submittedTick, evidence);
    }
}
