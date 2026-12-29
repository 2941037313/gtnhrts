package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.window.*;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.*;

/**
 * Main-thread window facade over P033 WindowProtocol. It owns no static state, never sleeps and only calls
 * the injected bridge; receipts are evidence-based and failed/unknown outcomes are never replayed.
 */
public final class WindowExecutor implements InteractionPort {
    private static final Set<String> TRIGGERS = Set.of("player_takeover", "esc", "ui_open", "pause", "emergency");
    private final WindowExecutorPolicy policy; private final WindowGameBridge bridge; private final StorageWindowDirectory directory;
    private final PlayerControl control; private final Ticker ticker; private final WorldQuery world;
    private final Map<String, WindowSessionRecord> sessions = new LinkedHashMap<>();
    private final Map<String, PendingClick> pending = new LinkedHashMap<>();
    private final ArrayDeque<WindowEvidence> evidence = new ArrayDeque<>();
    private WindowSessionRecord active; private WindowProtocol protocol; private long lastOpenSeq; private long sequence;
    private static final class PendingClick {
        final WindowSessionRecord session; final ClickOp op; final long sentTick;
        PendingClick(WindowSessionRecord s, ClickOp op, long tick) { session = s; this.op = op; sentTick = tick; }
    }
    public WindowExecutor(WindowExecutorPolicy policy, WindowGameBridge bridge, StorageWindowDirectory directory,
            PlayerControl control, Ticker ticker, WorldQuery world) {
        this.policy = Objects.requireNonNull(policy); this.bridge = Objects.requireNonNull(bridge); this.directory = Objects.requireNonNull(directory);
        this.control = Objects.requireNonNull(control); this.ticker = Objects.requireNonNull(ticker); this.world = Objects.requireNonNull(world);
    }
    public WindowExecutorPolicy policy() { return policy; }
    private long tick() { return Math.max(0L, ticker.tick()); }
    private long revision() { try { return Math.max(0L, world.revision()); } catch (RuntimeException unavailable) { return 0L; } }
    private Observation observation(long at) { return new Observation(at, revision(), "window-executor", Confidence.OBSERVED); }
    private Observation unknownObservation(long at) { return new Observation(at, revision(), "window-executor", Confidence.UNKNOWN); }
    private WindowIdentity placeholder(InteractionTarget target, long openSeq) {
        return new WindowIdentity(target.pos(), target.expectedType(), 0, Math.max(0L, openSeq), 0, "");
    }
    private WindowSnapshot unknownSnapshot(WindowSessionRecord rec, long at) {
        return new WindowSnapshot(rec.identity(), List.of(), new CursorView("", 0), false, unknownObservation(at));
    }
    private boolean activeState(WindowSessionRecord rec) {
        return rec != null && (rec.state() == SessionState.OPENING || rec.state() == SessionState.CONFIRMED || rec.state() == SessionState.CLOSING);
    }
    /**
     * Additive read-only accessor (W1a): the session that currently owns or is opening the automation
     * window. Empty while idle, yielded, failed or closed. Never starts, advances or mutates anything;
     * callers must still use {@link #poll(long)}/{@link #read(InteractionSession)} to advance state.
     */
    public Optional<WindowSessionRecord> activeSession() {
        return activeState(active) ? Optional.of(active) : Optional.empty();
    }
    /**
     * Additive read-only accessor (W1a): true exactly while this executor owns or is opening a
     * server window (OPENING/CONFIRMED/CLOSING), i.e. the automation - not the player - owns the
     * open container. False after yield, failure or close.
     */
    public boolean automationOwnsOrOpeningWindow() {
        return activeState(active);
    }
    /**
     * Additive read-only accessor (W1a): the stored receipt for {@code opId} on {@code session},
     * exactly as recorded (a provisional UNKNOWN is returned as-is, never upgraded here). Empty for
     * a foreign session or an unknown op id; reading never replays or re-sends a click.
     */
    public Optional<ClickReceipt> receipt(InteractionSession session, String opId) {
        if (!(session instanceof WindowSessionRecord rec) || opId == null) return Optional.empty();
        return Optional.ofNullable(rec.receiptByOpId().get(opId));
    }
    public boolean owns(InteractionSession session) {
        return session instanceof WindowSessionRecord rec && sessions.get(rec.sessionId()) == rec && rec.state() != SessionState.CLOSED && rec.state() != SessionState.FAILED;
    }
    private boolean controlValid() {
        if (!control.canAutoRun()) return false; PlayerControlState state = control.state();
        if (state == null || state.owner() != ControlOwner.AUTO || state.lease() == null) return false;
        return state.lease().worldRevision() == revision();
    }
    private static String validCode(String code) { if (code == null || !code.matches("RTS-INT-[0-9]{3}")) return "RTS-INT-001"; return code; }
    private SessionState mapPhase(WindowPhase phase) {
        return switch (phase) {
            case OPENING -> SessionState.OPENING; case CONFIRMED -> SessionState.CONFIRMED; case CLOSING -> SessionState.CLOSING;
            case CLOSED -> SessionState.CLOSED; case YIELDED -> SessionState.YIELDED; default -> SessionState.FAILED;
        };
    }
    private WindowSessionRecord failed(InteractionTarget target, String code) {
        long seq = lastOpenSeq; WindowSessionRecord rec = new WindowSessionRecord("win-" + (++sequence), target, placeholder(target, seq));
        rec.state(SessionState.FAILED); rec.openAttempts(0); sessions.put(rec.sessionId(), rec); return rec;
    }
    @Override public InteractionSession open(InteractionTarget target, OpenPolicy openPolicy) {
        Objects.requireNonNull(target, "target"); Objects.requireNonNull(openPolicy, "openPolicy"); long now = tick();
        if (active != null && active.state() == SessionState.CONFIRMED && openPolicy.allowReuse() && active.target().equals(target)) return active;
        if (activeState(active)) return failed(target, "RTS-INT-014");
        if (!controlValid()) return failed(target, "RTS-INT-011");
        final WindowGameBridge.TargetFacts facts;
        try { Optional<WindowGameBridge.TargetFacts> inspected = bridge.inspectTarget(target); if (inspected == null || inspected.isEmpty()) return failed(target, "RTS-INT-003"); facts = inspected.get(); }
        catch (Exception unavailable) { return failed(target, "RTS-INT-003"); }
        if (facts == null || !facts.loaded()) return failed(target, "RTS-INT-003");
        if (!target.expectedType().equals(facts.containerType())) return failed(target, "RTS-INT-005");
        long maxReach = Math.min(target.maxReachMm(), policy.defaultMaxReachMm());
        if (facts.distanceMm() < 0 || facts.distanceMm() > maxReach) return failed(target, "RTS-INT-003");
        final String digest;
        try { digest = bridge.layoutDigestFor(target); } catch (Exception unavailable) { return failed(target, "RTS-INT-016"); }
        if (digest == null || digest.isEmpty()) return failed(target, "RTS-INT-016");
        WindowProtocol protocol = new WindowProtocol(lastOpenSeq, WindowProtocolConfig.defaults()); WindowOpenDecision decision;
        try { decision = protocol.beginOpen(target, openPolicy, digest, now); } catch (RuntimeException rejected) { return failed(target, "RTS-INT-001"); }
        lastOpenSeq = decision.openSeq(); WindowSessionRecord rec = new WindowSessionRecord("win-" + (++sequence) + "-a" + decision.attemptNumber(), target, placeholder(target, decision.openSeq()));
        rec.openAttempts(decision.attemptNumber()); this.protocol = protocol; active = rec; sessions.put(rec.sessionId(), rec);
        if (decision.code() != null || decision.phase() != WindowPhase.OPENING) { sync(rec, decision.phase(), decision.code()); return rec; }
        try { bridge.activate(target, decision.openSeq()); } catch (Exception unavailable) { fail(rec, "RTS-INT-001"); return rec; }
        observe(rec, now); return rec;
    }
    public InteractionSession openStorage(StorageRef ref, OpenPolicy openPolicy) {
        Objects.requireNonNull(ref, "ref"); Objects.requireNonNull(openPolicy, "openPolicy");
        InteractionTarget unresolvedTarget = new InteractionTarget(new WorldPos(0, new BlockPos(0, 0, 0)), BlockFace.UP, "unresolved", Set.of(), policy.defaultMaxReachMm());
        final Optional<InteractionTarget> resolved; try { resolved = directory.targetFor(ref); } catch (RuntimeException unavailable) { return failed(unresolvedTarget, "RTS-INT-003"); }
        if (resolved == null || resolved.isEmpty()) return failed(unresolvedTarget, "RTS-INT-003");
        return open(resolved.get(), openPolicy);
    }
    private void recordEvidence(WindowSessionRecord rec, String opId, ClickKind kind, ClickStatus status, int accepted, long at) {
        recordEvidence(rec, opId, kind, status, accepted, at, false);
    }
    private void recordEvidence(WindowSessionRecord rec, String opId, ClickKind kind, ClickStatus status, int accepted, long at, boolean provisional) {
        while (evidence.size() >= policy.maxSeenOps()) evidence.removeFirst();
        evidence.addLast(new WindowEvidence(rec.sessionId(), rec.identity(), opId, kind, status, accepted, at, provisional));
    }
    public List<WindowEvidence> evidence() { return List.copyOf(evidence); }
    /** Explicit receipt lifecycle visible to callers without changing the frozen ClickReceipt API type. */
    public enum ReceiptPhase { NONE, PROVISIONAL, FINAL }
    public ReceiptPhase receiptPhase(InteractionSession session, String opId) {
        if (!(session instanceof WindowSessionRecord rec) || opId == null || !rec.receiptByOpId().containsKey(opId)) return ReceiptPhase.NONE;
        return rec.isProvisional(opId) ? ReceiptPhase.PROVISIONAL : ReceiptPhase.FINAL;
    }
    private void fail(WindowSessionRecord rec, String code) {
        rec.state(SessionState.FAILED); rec.identity(placeholder(rec.target(), protocol == null ? lastOpenSeq : protocol.openSeq())); rec.resyncRequired(true);
    }
    private void sync(WindowSessionRecord rec, WindowPhase phase, String code) {
        rec.state(mapPhase(phase)); if (rec.state() == SessionState.FAILED) rec.identity(placeholder(rec.target(), protocol == null ? lastOpenSeq : protocol.openSeq()));
    }
    private void observe(WindowSessionRecord rec, long at) {
        if (!activeState(rec) || protocol == null) return;
        final WindowSnapshot snapshot; try { snapshot = bridge.readSnapshot(rec.target(), protocol.openSeq()); }
        catch (Exception unavailable) { fail(rec, "RTS-INT-001"); return; }
        if (snapshot == null) { fail(rec, "RTS-INT-001"); return; }
        final WindowReadDecision decision; try { decision = protocol.onSnapshot(snapshot, at); } catch (RuntimeException rejected) { fail(rec, "RTS-INT-001"); return; }
        rec.lastSnapshot(snapshot); rec.openAttempts(protocol.attempt() == null ? rec.openAttempts() : protocol.attempt().attemptNumber());
        if (protocol.openedAtTick() >= 0) rec.openedAtTick(protocol.openedAtTick()); lastOpenSeq = Math.max(lastOpenSeq, protocol.openSeq());
        sync(rec, decision.phase(), decision.code());
        if (decision.phase() == WindowPhase.CONFIRMED) {
            rec.identity(decision.identity()); if (decision.clickable() && decision.fresh() && decision.identityMatched() && decision.synced()) rec.resyncRequired(false);
        } else rec.identity(placeholder(rec.target(), protocol.openSeq()));
    }
    private ClickReceipt store(WindowSessionRecord rec, ClickOp op, ClickStatus status, int accepted, long at, String code) {
        return store(rec, op, status, accepted, at, code, false);
    }
    private ClickReceipt store(WindowSessionRecord rec, ClickOp op, ClickStatus status, int accepted, long at, String code, boolean provisional) {
        WindowIdentity identity = (rec.state() == SessionState.OPENING || rec.state() == SessionState.FAILED || rec.state() == SessionState.YIELDED)
                ? placeholder(rec.target(), protocol == null ? lastOpenSeq : protocol.openSeq()) : rec.identity();
        Observation observed = provisional || rec.state() == SessionState.FAILED ? unknownObservation(at) : observation(at);
        ClickReceipt receipt = new ClickReceipt(op.opId(), status, accepted, identity, observed, code);
        rec.receipt(receipt, provisional); recordEvidence(rec, op.opId(), op.kind(), status, accepted, at, provisional); return receipt;
    }
    private ClickReceipt deny(WindowSessionRecord rec, ClickOp op, long at, String code) {
        String safe = validCode(code); if (safe.equals("RTS-INT-007")) rec.resyncRequired(true);
        return store(rec, op, ClickStatus.NOT_SENT, 0, at, safe);
    }
    private void settle(WindowSessionRecord rec, PendingClick pendingClick, ClickStatus status, int accepted, long at, String code) {
        if (protocol != null) protocol.recordResult(pendingClick.op.opId(), status, accepted, at);
        pending.remove(pendingClick.op.opId()); rec.resyncRequired(status != ClickStatus.ACCEPTED);
        store(rec, pendingClick.op, status, accepted, at, code);
    }
    private int outcomeCount(WindowGameBridge.ClickOutcome outcome) {
        if (outcome == null) return -1; ClickStatus status = outcome.status(); int count = outcome.acceptedCount();
        if (status == ClickStatus.REJECTED) return count == 0 ? 0 : -1;
        return count > 0 ? count : -1;
    }
    private ClickReceipt settleObserved(WindowSessionRecord rec, ClickOp op, WindowGameBridge.ClickOutcome outcome, long at, String windowFailure) {
        int count = outcomeCount(outcome);
        if (count < 0) return store(rec, op, ClickStatus.UNKNOWN, 0, at, windowFailure == null ? "RTS-INT-009" : validCode(windowFailure));
        switch (outcome.status()) {
            case ACCEPTED -> { if (windowFailure != null) return store(rec, op, ClickStatus.UNKNOWN, 0, at, validCode(windowFailure));
                protocol.recordResult(op.opId(), ClickStatus.ACCEPTED, count, at); rec.resyncRequired(false); return store(rec, op, ClickStatus.ACCEPTED, count, at, null); }
            case PARTIAL -> { protocol.recordResult(op.opId(), ClickStatus.PARTIAL, count, at); rec.resyncRequired(true); return store(rec, op, ClickStatus.PARTIAL, count, at, "RTS-INT-015"); }
            case REJECTED -> { protocol.recordResult(op.opId(), ClickStatus.REJECTED, 0, at); rec.resyncRequired(true); return store(rec, op, ClickStatus.REJECTED, 0, at, "RTS-INT-008"); }
            default -> { return store(rec, op, ClickStatus.UNKNOWN, 0, at, "RTS-INT-009"); }
        }
    }
    private void settleExpired(WindowSessionRecord rec, long at, String recFailure) {
        for (PendingClick p : new ArrayList<>(pending.values())) {
            if (p.session != rec || !pending.containsKey(p.op.opId())) continue;
            WindowGameBridge.ClickOutcome outcome = null;
            if (rec.state() == SessionState.CONFIRMED) { try { outcome = bridge.clickOutcome(p.op).orElse(null); } catch (Exception unavailable) { outcome = null; } }
            if (outcome != null) { settleObserved(rec, p.op, outcome, at, recFailure); pending.remove(p.op.opId()); }
            else settle(rec, p, ClickStatus.UNKNOWN, 0, at, recFailure == null ? "RTS-INT-009" : validCode(recFailure));
        }
    }
    public void poll(long requestedTick) {
        long at = Math.max(0L, requestedTick); WindowSessionRecord rec = active; if (rec == null || !activeState(rec) || protocol == null) return;
        if (rec.state() == SessionState.OPENING) {
            final WindowTickDecision decision; try { decision = protocol.tick(at); } catch (RuntimeException rejected) { fail(rec, "RTS-INT-004"); settleExpired(rec, at, "RTS-INT-004"); return; }
            lastOpenSeq = Math.max(lastOpenSeq, decision.openSeq());
            if (decision.retryOpen()) {
                int attempt = protocol.attempt() == null ? rec.openAttempts() + 1 : protocol.attempt().attemptNumber();
                sessions.remove(rec.sessionId()); rec.sessionId("win-" + sequence + "-r" + attempt + "-" + decision.openSeq()); sessions.put(rec.sessionId(), rec);
                rec.openAttempts(attempt); rec.identity(placeholder(rec.target(), decision.openSeq())); rec.lastSnapshot(null);
                try { bridge.activate(rec.target(), decision.openSeq()); } catch (Exception unavailable) { fail(rec, "RTS-INT-001"); settleExpired(rec, at, "RTS-INT-001"); return; }
            } else if (decision.phase() == WindowPhase.FAILED || decision.code() != null) { sync(rec, decision.phase(), decision.code()); settleExpired(rec, at, decision.code() == null ? "RTS-INT-004" : decision.code()); return; }
            observe(rec, at);
        } else if (rec.state() == SessionState.CONFIRMED) {
            if (!controlValid()) { abortPending(rec, "pause"); return; }
            observe(rec, at);
        }
        if (rec.state() == SessionState.FAILED) { settleExpired(rec, at, "RTS-INT-006"); return; }
        if (rec.state() != SessionState.CONFIRMED) return;
        for (PendingClick p : new ArrayList<>(pending.values())) {
            if (p.session != rec || !pending.containsKey(p.op.opId())) continue;
            if (at - p.sentTick >= policy.clickTimeoutTicks()) { settle(rec, p, ClickStatus.TIMEOUT, 0, at, "RTS-INT-009"); continue; }
            WindowGameBridge.ClickOutcome outcome = null;
            try { outcome = bridge.clickOutcome(p.op).orElse(null); } catch (Exception unavailable) { outcome = null; }
            if (outcome != null) { WindowGameBridge.ClickOutcome resolved = outcome; ClickReceipt receipt = settleObserved(rec, p.op, resolved, at, null); pending.remove(p.op.opId()); if (receipt.diagnosticCode() != null) rec.resyncRequired(true); }
        }
    }
    @Override public WindowSnapshot read(InteractionSession session) {
        if (!(session instanceof WindowSessionRecord rec)) throw new IllegalArgumentException("foreign session");
        long at = tick(); WindowSessionRecord known = sessions.get(rec.sessionId());
        if (known != rec || rec.state() == SessionState.CLOSED || rec.state() == SessionState.FAILED) return rec.lastSnapshot() != null ? rec.lastSnapshot() : unknownSnapshot(rec, at);
        if (active == rec && activeState(rec)) poll(at);
        return rec.lastSnapshot() != null ? rec.lastSnapshot() : unknownSnapshot(rec, at);
    }
    @Override public ClickReceipt click(InteractionSession session, ClickOp op) {
        if (!(session instanceof WindowSessionRecord rec) || op == null) throw new IllegalArgumentException("session/op required");
        long at = tick(); ClickReceipt existing = rec.receiptByOpId().get(op.opId());
        if (existing != null) { recordEvidence(rec, op.opId(), op.kind(), existing.status(), existing.acceptedCount(), at, rec.isProvisional(op.opId()));
            return new ClickReceipt(existing.opId(), existing.status(), existing.acceptedCount(), existing.window(), existing.observed(), "RTS-INT-018"); }
        if (sessions.get(rec.sessionId()) != rec || active != rec || rec.state() != SessionState.CONFIRMED || rec.resyncRequired()) {
            String code = rec.state() == SessionState.YIELDED ? "RTS-INT-011" : rec.state() == SessionState.FAILED ? "RTS-INT-006" : "RTS-INT-007";
            return deny(rec, op, at, code);
        }
        if (!controlValid()) { abortPending(rec, "pause"); return deny(rec, op, at, "RTS-INT-011"); }
        poll(at);
        if (rec.state() != SessionState.CONFIRMED) return deny(rec, op, at, rec.state() == SessionState.YIELDED ? "RTS-INT-011" : "RTS-INT-006");
        if (rec.resyncRequired()) return deny(rec, op, at, "RTS-INT-007");
        WindowSnapshot latest = rec.lastSnapshot();
        if (latest == null || latest.observation().observedAtTick() > at || at - latest.observation().observedAtTick() > policy.maxSnapshotAgeTicks()) return deny(rec, op, at, "RTS-INT-007");
        final ClickDecision decision; try { decision = protocol.authorizeClick(op, at); } catch (RuntimeException rejected) { return deny(rec, op, at, "RTS-INT-007"); }
        if (!decision.allowed()) {
            if (decision.replay()) { ClickReceipt prev = rec.receiptByOpId().get(op.opId()); if (prev != null) return new ClickReceipt(prev.opId(), prev.status(), prev.acceptedCount(), prev.window(), prev.observed(), "RTS-INT-018"); }
            return deny(rec, op, at, decision.code());
        }
        try { bridge.sendClick(op); } catch (Exception unavailable) { return deny(rec, op, at, "RTS-INT-001"); }
        if (!protocol.markSent(op.opId(), at)) return deny(rec, op, at, "RTS-INT-018");
        rec.resyncRequired(true); observe(rec, at);
        String failure = rec.state() == SessionState.FAILED ? (protocol.failureCode() == null ? "RTS-INT-006" : protocol.failureCode()) : null;
        WindowGameBridge.ClickOutcome outcome = null;
        if (failure == null) { try { outcome = bridge.clickOutcome(op).orElse(null); } catch (Exception unavailable) { outcome = null; } }
        if (outcome != null) return settleObserved(rec, op, outcome, at, failure);
        if (failure != null) { protocol.recordResult(op.opId(), ClickStatus.UNKNOWN, 0, at); rec.resyncRequired(true); return store(rec, op, ClickStatus.UNKNOWN, 0, at, validCode(failure)); }
        rec.resyncRequired(true); pending.put(op.opId(), new PendingClick(rec, op, at));
        return store(rec, op, ClickStatus.UNKNOWN, 0, at, "RTS-INT-009", true);
    }
    @Override public void abortPending(InteractionSession session, String reason) {
        if (!(session instanceof WindowSessionRecord rec) || !owns(rec) || protocol == null) return;
        if (rec.state() == SessionState.YIELDED || rec.state() == SessionState.CLOSED || rec.state() == SessionState.FAILED) return;
        long at = tick(); settleExpired(rec, at, "RTS-INT-011"); String trigger = reason != null && TRIGGERS.contains(reason) ? reason : "player_takeover";
        try { protocol.yieldToPlayer(trigger, at); } catch (RuntimeException invalid) { fail(rec, "RTS-INT-011"); return; }
        rec.state(SessionState.YIELDED); rec.resyncRequired(true);
    }
    @Override public CloseReceipt close(InteractionSession session, CloseReason reason) {
        if (!(session instanceof WindowSessionRecord rec) || reason == null) throw new IllegalArgumentException("session/reason required");
        long at = tick(); WindowSessionRecord known = sessions.get(rec.sessionId());
        CursorView currentCursor = rec.lastSnapshot() == null ? new CursorView("", 0) : rec.lastSnapshot().cursor();
        if (known != rec) return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, unknownObservation(at), "RTS-INT-011");
        if (rec.state() == SessionState.CLOSED) return new CloseReceipt(rec.sessionId(), CloseStatus.ALREADY_CLOSED, new CursorView("", 0), observation(at), null);
        if (rec.state() != SessionState.CONFIRMED || active != rec || protocol == null) return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, observation(at), "RTS-INT-011");
        if (!controlValid()) { abortPending(rec, "pause"); return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, observation(at), "RTS-INT-011"); }
        poll(at); if (rec.state() != SessionState.CONFIRMED) return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, observation(at), "RTS-INT-011");
        WindowCloseDecision decision = protocol.close(reason, at);
        if (decision.status() == CloseStatus.CURSOR_PENDING) {
            if (decision.code() != null) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING, currentCursor, observation(at), validCode(decision.code()));
            if (decision.restorePlan().isEmpty()) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING, currentCursor, observation(at), "RTS-INT-010");
            int stepNumber = 0;
            for (CursorRestoreStep step : decision.restorePlan()) {
                WindowSnapshot last = rec.lastSnapshot(); if (last == null) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING, currentCursor, observation(at), "RTS-INT-007");
                WindowSlot slot = null; for (WindowSlot candidate : last.slots()) if (candidate.index() == step.windowSlot()) { slot = candidate; break; }
                if (slot == null) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING, currentCursor, observation(at), "RTS-INT-010");
                ClickOp restore = new ClickOp("restore-" + rec.sessionId() + "-" + (++stepNumber), rec.identity(), slot.index(), ClickKind.PLACE, 0,
                        slot.itemToken() == null ? "" : slot.itemToken(), slot.count());
                ClickReceipt placed = click(rec, restore); poll(at);
                if (placed.status() != ClickStatus.ACCEPTED) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING,
                        rec.lastSnapshot() == null ? currentCursor : rec.lastSnapshot().cursor(), placed.observed(), placed.diagnosticCode() == null ? "RTS-INT-010" : placed.diagnosticCode());
                if (rec.state() != SessionState.CONFIRMED) return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, observation(at), "RTS-INT-011");
                decision = protocol.close(reason, at); if (decision.status() != CloseStatus.CLOSED || !decision.closeAllowed()) break;
            }
        }
        if (decision.status() == CloseStatus.CURSOR_PENDING) return new CloseReceipt(rec.sessionId(), CloseStatus.CURSOR_PENDING,
                rec.lastSnapshot() == null ? currentCursor : rec.lastSnapshot().cursor(), observation(at), decision.code() == null ? "RTS-INT-010" : validCode(decision.code()));
        if (decision.status() == CloseStatus.WRONG_WINDOW) { fail(rec, decision.code() == null ? "RTS-INT-005" : decision.code()); return new CloseReceipt(rec.sessionId(), CloseStatus.WRONG_WINDOW, currentCursor, unknownObservation(at), decision.code()); }
        if (decision.status() != CloseStatus.CLOSED || !decision.closeAllowed()) return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, observation(at), decision.code() == null ? "RTS-INT-011" : decision.code());
        WindowIdentity identity = rec.identity();
        try { bridge.closeOwnedWindow(identity); boolean stillOwned = bridge.windowOwnedBy(identity); if (stillOwned) { fail(rec, "RTS-INT-001"); return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, unknownObservation(at), "RTS-INT-001"); } }
        catch (Exception unavailable) { fail(rec, "RTS-INT-001"); return new CloseReceipt(rec.sessionId(), CloseStatus.NOT_OWNED, currentCursor, unknownObservation(at), "RTS-INT-001"); }
        WindowCloseDecision closed = protocol.onClosed(at, new CursorView("", 0)); rec.state(SessionState.CLOSED); rec.resyncRequired(false); rec.lastSnapshot(null);
        return new CloseReceipt(rec.sessionId(), CloseStatus.CLOSED, new CursorView("", 0), observation(at), closed.code());
    }
}
