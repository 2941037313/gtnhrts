package com.gtnhrts.rts.automation.storage.transfer;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import java.util.*;

/**
 * One main-thread transfer run. A tick issues at most one ClickOp; receipts are append-only, plan
 * steps are never reordered/replayed, and unknown outcomes never count as confirmed.
 */
public final class TransferRun {
    private final TransferPlan plan;
    private final TransferExecPolicy policy;
    private final WindowExecutor port;
    private final StorageService storage;
    private final PlayerControl control;
    private final FluidStepBridge fluidBridge;
    private final TransferExecutionMachine machine;
    private final boolean fromIsPlayer;
    private TransferRunPhase phase = TransferRunPhase.INIT;
    private StorageEndpointSession endpoint;
    private TransferResult result;
    private long lastAdvanceTick = -1L;
    private WindowSnapshot lastSnapshot;
    private StepObservation beforeObs;
    private StepGesture gesture;
    private int nextIntent;
    private final List<ClickReceipt> stepReceipts = new ArrayList<>();
    private int cursorAttempts;
    private long readbackDeadline;
    private long lastClickTick;
    private WindowSnapshot stableSnapshot;
    private long stableSinceTick = -1L;
    private Map<String, String> closeEvidence = Map.of();
    private String cancelReason = "";
    private int cursorOpSeq;

    TransferRun(TransferPlan plan, TransferExecPolicy policy, WindowExecutor port, StorageService storage,
            PlayerControl control, FluidStepBridge fluidBridge) {
        this.plan = Objects.requireNonNull(plan, "plan"); this.policy = Objects.requireNonNull(policy, "policy");
        this.port = port; this.storage = storage; this.control = control; this.fluidBridge = fluidBridge;
        this.machine = new TransferExecutionMachine(policy);
        this.fromIsPlayer = TransferExecutor.isPlayerRef(plan.from());
    }
    private TransferRun(TransferPlan plan, TransferExecPolicy policy, String code, long tick) {
        this.plan = plan; this.policy = policy; this.port = null; this.storage = null; this.control = null; this.fluidBridge = null;
        this.machine = new TransferExecutionMachine(policy); this.fromIsPlayer = false; this.phase = TransferRunPhase.DONE;
        this.result = new TransferResult(plan.planId(), TransferStatus.FAILED, List.of(), code,
                "rts.automation.storage.transfer.result.failed", Math.max(0L, tick));
    }
    static TransferRun failed(TransferPlan plan, TransferExecPolicy policy, String code, long tick) {
        return new TransferRun(Objects.requireNonNull(plan, "plan"), Objects.requireNonNull(policy, "policy"), Objects.requireNonNull(code, "code"), tick);
    }
    public String planId() { return plan.planId(); }
    public TransferPlan plan() { return plan; }
    public TransferRunPhase phase() { return phase; }
    public List<TransferReceipt> receipts() { return machine.receipts(); }
    public Optional<TransferResult> result() { return machine.result().isPresent() ? machine.result() : Optional.ofNullable(result); }
    public Map<String, String> closeEvidence() { return closeEvidence; }
    public long lastAdvanceTick() { return lastAdvanceTick; }

    private boolean controlAllowed() {
        if (control == null || !control.canAutoRun()) return false;
        PlayerControlState state;
        try { state = control.state(); } catch (RuntimeException unavailable) { return false; }
        return state != null && state.owner() == ControlOwner.AUTO && state.lease() != null;
    }
    private static String failedCode(String code, String fallback) {
        return code != null && code.matches("RTS-(INT|RES)-[0-9]{3}") ? code : fallback;
    }
    private void directCancel(String code, long tick) {
        this.result = new TransferResult(plan.planId(), TransferStatus.CANCELLED, machine.receipts(), code,
                "rts.automation.storage.transfer.result.cancelled", Math.max(0L, tick));
        phase = TransferRunPhase.CLOSING;
        closeAfterTerminal(CloseReason.NORMAL);
    }
    private void syncTerminal(long tick, CloseReason reason) {
        Optional<TransferResult> terminal = machine.result();
        if (terminal.isPresent()) { result = terminal.get(); phase = TransferRunPhase.CLOSING; closeAfterTerminal(reason); }
    }
    private void closeAfterTerminal(CloseReason reason) {
        if (result == null || phase == TransferRunPhase.DONE) return;
        Map<String,String> evidence = new LinkedHashMap<>();
        if (!cancelReason.isEmpty()) evidence.put("cancel_reason", cancelReason);
        boolean defer = result.status() == TransferStatus.UNCERTAIN && lastSnapshot != null
                && (lastSnapshot.cursor().count() > 0 || lastSnapshot.cursor().itemToken() != null && !lastSnapshot.cursor().itemToken().isEmpty());
        if (defer || result.status() == TransferStatus.UNCERTAIN && lastSnapshot == null && endpoint != null && endpoint.state() == SessionState.YIELDED) {
            evidence.put("close_status", "DEFERRED_CURSOR_OR_YIELDED"); closeEvidence = TransferEvidence.clean(evidence); phase = TransferRunPhase.DONE; return;
        }
        if (endpoint == null || result.status() == TransferStatus.CANCELLED && !endpoint.ownsConfirmed()) {
            evidence.put("close_status", endpoint == null ? "NOT_OPENED" : "NOT_OWNED"); closeEvidence = TransferEvidence.clean(evidence); phase = TransferRunPhase.DONE; return;
        }
        try {
            CloseReceipt receipt = endpoint.close(reason);
            evidence.put("close_status", receipt.status().name());
            if (receipt.diagnosticCode() != null && receipt.diagnosticCode().matches("RTS-(INT|RES)-[0-9]{3}"))
                evidence.put("close_code", receipt.diagnosticCode());
        } catch (RuntimeException unavailable) {
            evidence.put("close_status", "EXCEPTION"); evidence.put("close_code", "RTS-INT-001");
        }
        closeEvidence = TransferEvidence.clean(evidence); phase = TransferRunPhase.DONE;
    }
    private WindowSnapshot confirmedSnapshot() {
        if (endpoint == null || !endpoint.ownsConfirmed()) return null;
        try {
            WindowSnapshot snapshot = endpoint.read();
            if (snapshot == null || !snapshot.fullySynced() || snapshot.identity().windowId() <= 0) return null;
            if (!snapshot.identity().equals(endpoint.session().identity())) return null;
            if (snapshot.observation().confidence() != com.gtnhrts.rts.api.world.Confidence.OBSERVED) return null;
            lastSnapshot = snapshot; return snapshot;
        } catch (RuntimeException unavailable) { return null; }
    }
    private StepObservation rejectedObservation(TransferStep step, WindowSnapshot snapshot, int stepIndex, long tick, boolean confirmed) {
        StepReadback.SlotView src = snapshot == null ? new StepReadback.SlotView(false, "", 0, 0)
                : StepReadback.slot(snapshot, fromIsPlayer, step.from().index());
        StepReadback.SlotView dst = snapshot == null ? new StepReadback.SlotView(false, "", 0, 0)
                : StepReadback.slot(snapshot, !fromIsPlayer, step.to().index());
        String cursorToken = snapshot == null || snapshot.cursor().itemToken() == null ? "" : snapshot.cursor().itemToken();
        int cursorCount = snapshot == null ? 0 : snapshot.cursor().count();
        return new StepObservation(stepIndex, src.count(), src.count(), dst.count(), dst.count(), cursorToken, cursorCount,
                cursorToken, cursorCount, List.of(), confirmed, !confirmed, Math.max(0L, tick), step.unit() == com.gtnhrts.rts.api.resource.Unit.MB);
    }
    private void rejectStep(TransferStep step, WindowSnapshot snapshot, String code, long tick) {
        StepObservation observation = rejectedObservation(step, snapshot, step.index(), tick, snapshot != null);
        machine.rejectCurrent(plan, failedCode(code, "RTS-RES-017"), observation, tick);
        syncTerminal(tick, CloseReason.NORMAL);
    }
    private void resetStep() {
        beforeObs = null; gesture = null; nextIntent = 0; stepReceipts.clear(); cursorAttempts = 0; cursorOpSeq = 0;
        readbackDeadline = 0L; lastClickTick = 0L; stableSnapshot = null; stableSinceTick = -1L;
    }
    /** Advance at most one state transition/click. Same tick is idempotent; earlier tick is ignored. */
    public void advance(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        if (phase == TransferRunPhase.DONE || tick <= lastAdvanceTick && lastAdvanceTick >= 0L) return;
        lastAdvanceTick = tick;
        if (endpoint != null) endpoint.poll(tick);
        switch (phase) {
            case INIT -> openEndpoint(tick);
            case OPENING -> awaitOpening(tick);
            case READY -> beginStep(tick);
            case SENDING -> sendNextIntent(tick);
            case READBACK -> readback(tick);
            case CLOSING -> closeAfterTerminal(CloseReason.NORMAL);
            case DONE -> { }
        }
    }
    private void openEndpoint(long tick) {
        if (!controlAllowed()) {
            result = new TransferResult(plan.planId(), TransferStatus.CANCELLED, List.of(), "RTS-INT-011",
                    "rts.automation.storage.transfer.result.cancelled", Math.max(0L, tick));
            phase = TransferRunPhase.CLOSING; closeAfterTerminal(CloseReason.NORMAL); return;
        }
        StorageRef containerRef = fromIsPlayer ? plan.to() : plan.from();
        try { endpoint = new StorageEndpointSession(port, containerRef); }
        catch (RuntimeException unavailable) { directCancel("RTS-INT-003", tick); return; }
        phase = TransferRunPhase.OPENING;
        if (endpoint.state() == SessionState.CONFIRMED) phase = TransferRunPhase.READY;
        else if (endpoint.state() == SessionState.FAILED || endpoint.state() == SessionState.CLOSED) directCancel("RTS-INT-004", tick);
        else if (endpoint.state() == SessionState.YIELDED) directCancel("RTS-INT-011", tick);
    }
    private void awaitOpening(long tick) {
        SessionState state = endpoint.state();
        if (state == SessionState.CONFIRMED) { phase = TransferRunPhase.READY; return; }
        if (state == SessionState.OPENING) return;
        directCancel(state == SessionState.YIELDED ? "RTS-INT-011" : "RTS-INT-004", tick);
    }
    private void beginStep(long tick) {
        TransferStep step = plan.steps().get(machine.currentStepIndex());
        if (!controlAllowed()) { rejectStep(step, lastSnapshot, "RTS-INT-011", tick); return; }
        WindowSnapshot snapshot = confirmedSnapshot();
        if (snapshot == null) {
            String code = endpoint != null && endpoint.state() == SessionState.YIELDED ? "RTS-INT-011"
                    : endpoint != null && endpoint.state() == SessionState.FAILED ? "RTS-INT-006" : "RTS-RES-001";
            rejectStep(step, null, code, tick); return;
        }
        if (fluidBridge.isFluid(step)) { rejectStep(step, snapshot, "RTS-INT-016", tick); return; }
        StepReadback.SlotView src = StepReadback.slot(snapshot, fromIsPlayer, step.from().index());
        StepReadback.SlotView dst = StepReadback.slot(snapshot, !fromIsPlayer, step.to().index());
        if (!src.exists() || !dst.exists() || src.empty() || !step.key().canonical().equals(src.token())
                || dst.count() > 0 && !step.key().canonical().equals(dst.token()) || src.count() < step.amount()) {
            rejectStep(step, snapshot, "RTS-RES-017", tick); return;
        }
        if (step.amount() > dst.maxStack() - dst.count()) { rejectStep(step, snapshot, "RTS-RES-016", tick); return; }
        if ((step.wholeContainer() || plan.policy().wholeContainerOnly() || plan.policy().wholeStackOnly())
                && step.amount() != src.count()) { rejectStep(step, snapshot, "RTS-RES-016", tick); return; }
        String cursorToken = snapshot.cursor().itemToken() == null ? "" : snapshot.cursor().itemToken();
        beforeObs = new StepObservation(step.index(), src.count(), src.count(), dst.count(), dst.count(),
                cursorToken, snapshot.cursor().count(), cursorToken, snapshot.cursor().count(), List.of(), true, false,
                Math.max(0L, tick), false);
        gesture = machine.planCurrent(plan, beforeObs, tick);
        if (!gesture.supported()) {
            machine.onStepOutcome(plan, gesture, beforeObs, tick); syncTerminal(tick, CloseReason.NORMAL); return;
        }
        nextIntent = 0; stepReceipts.clear(); phase = TransferRunPhase.SENDING;
    }
    private ClickOp opFor(ClickIntent intent, WindowSnapshot snapshot, int ordinal) {
        TransferStep step = plan.steps().get(machine.currentStepIndex());
        boolean sourceSide = intent.kind() == ClickKind.PICKUP || ordinal == 0
                || gesture.intents().size() > 2 && ordinal == gesture.intents().size() - 1;
        int storageIndex = sourceSide ? step.from().index() : step.to().index();
        boolean playerSide = sourceSide ? fromIsPlayer : !fromIsPlayer;
        int windowSlot = playerSide ? StepReadback.containerWindowSlots(snapshot) + storageIndex : storageIndex;
        return new ClickOp(plan.planId() + "#" + snapshotClassStep() + "#" + ordinal, snapshot.identity(),
                windowSlot, intent.kind(), intent.button(), intent.expectedItemToken(), intent.expectedCount());
    }
    private int snapshotClassStep() { return machine.currentStepIndex(); }
    private void sendNextIntent(long tick) {
        TransferStep step = plan.steps().get(machine.currentStepIndex());
        WindowSnapshot snapshot = confirmedSnapshot();
        if (snapshot == null) { finishFromLostWindow(tick); return; }
        ClickIntent intent = gesture.intents().get(nextIntent);
        ClickOp op = opFor(intent, snapshot, nextIntent);
        ClickReceipt receipt;
        try { receipt = endpoint.click(op); }
        catch (RuntimeException unavailable) { receipt = null; }
        if (receipt == null) receipt = new ClickReceipt(op.opId(), ClickStatus.UNKNOWN, 0, snapshot.identity(), snapshot.observation(), "RTS-INT-001");
        stepReceipts.add(receipt);
        lastClickTick = tick;
        readbackDeadline = tick + policy.clickTimeoutTicks() + policy.settleTicks();
        if (receipt.status() == ClickStatus.ACCEPTED && nextIntent + 1 < gesture.intents().size()) { nextIntent++; return; }
        phase = TransferRunPhase.READBACK; stableSnapshot = null; stableSinceTick = -1L; cursorAttempts = 0;
    }
    private void finishFromLostWindow(long tick) {
        StepObservation observation = new StepObservation(beforeObs.stepIndex(), beforeObs.beforeSourceAmount(), beforeObs.beforeSourceAmount(),
                beforeObs.beforeDestAmount(), beforeObs.beforeDestAmount(), beforeObs.cursorBeforeToken(), beforeObs.cursorBeforeCount(),
                beforeObs.cursorBeforeToken(), beforeObs.cursorBeforeCount(), List.copyOf(stepReceipts), false, true,
                Math.max(0L, tick), false);
        machine.onStepOutcome(plan, gesture, observation, tick);
        syncTerminal(tick, CloseReason.NORMAL);
    }
    private StepObservation readbackObservation(WindowSnapshot snapshot, long tick) {
        TransferStep step = plan.steps().get(machine.currentStepIndex());
        if (snapshot == null) {
            return new StepObservation(step.index(), beforeObs.beforeSourceAmount(), beforeObs.beforeSourceAmount(),
                    beforeObs.beforeDestAmount(), beforeObs.beforeDestAmount(), beforeObs.cursorBeforeToken(), beforeObs.cursorBeforeCount(),
                    beforeObs.cursorBeforeToken(), beforeObs.cursorBeforeCount(), List.copyOf(stepReceipts), false, true,
                    Math.max(0L, tick), step.unit() == com.gtnhrts.rts.api.resource.Unit.MB);
        }
        StepReadback.SlotView src = StepReadback.slot(snapshot, fromIsPlayer, step.from().index());
        StepReadback.SlotView dst = StepReadback.slot(snapshot, !fromIsPlayer, step.to().index());
        String cursorToken = snapshot.cursor().itemToken() == null ? "" : snapshot.cursor().itemToken();
        return new StepObservation(step.index(), beforeObs.beforeSourceAmount(), src.count(), beforeObs.beforeDestAmount(), dst.count(),
                beforeObs.cursorBeforeToken(), beforeObs.cursorBeforeCount(), cursorToken, snapshot.cursor().count(),
                List.copyOf(stepReceipts), true, false, Math.max(0L, tick), step.unit() == com.gtnhrts.rts.api.resource.Unit.MB);
    }
    private void readback(long tick) {
        TransferStep step = plan.steps().get(machine.currentStepIndex());
        WindowSnapshot snapshot = confirmedSnapshot();
        if (snapshot == null) {
            machine.onStepOutcome(plan, gesture, readbackObservation(null, tick), tick); syncTerminal(tick, CloseReason.NORMAL); return;
        }
        CursorView cursor = snapshot.cursor();
        boolean cursorHeld = cursor.count() > 0 || cursor.itemToken() != null && !cursor.itemToken().isEmpty();
        if (cursorHeld) {
            if (cursorAttempts >= policy.cursorResolveTicks()) {
                machine.onStepOutcome(plan, gesture, readbackObservation(snapshot, tick), tick); syncTerminal(tick, CloseReason.NORMAL); return;
            }
            // One placement attempt per tick to a legal existing/source/dest/empty slot. Never drop or force-close.
            Integer target = placementTarget(snapshot, step, cursor);
            if (target != null) {
                WindowSlot targetSlot = null;
                for (WindowSlot candidate : snapshot.slots()) if (candidate.index() == target) { targetSlot = candidate; break; }
                if (targetSlot == null) { machine.onStepOutcome(plan, gesture, readbackObservation(snapshot, tick), tick); syncTerminal(tick, CloseReason.NORMAL); return; }
                String targetToken = targetSlot.itemToken() == null ? "" : targetSlot.itemToken();
                ClickOp op = new ClickOp(plan.planId() + "#" + step.index() + "#cursor#" + (++cursorOpSeq), snapshot.identity(),
                        target, ClickKind.PLACE, 0, targetToken, targetSlot.count());
                ClickReceipt receipt;
                try { receipt = endpoint.click(op); } catch (RuntimeException unavailable) { receipt = null; }
                if (receipt == null) receipt = new ClickReceipt(op.opId(), ClickStatus.UNKNOWN, 0, snapshot.identity(), snapshot.observation(), "RTS-INT-010");
                stepReceipts.add(receipt); cursorAttempts++; lastClickTick = tick; stableSnapshot = null; stableSinceTick = -1L;
                return;
            }
            // No legal destination: never drop, never force-close; classify as UNCONFIRMED/INT010 now.
            machine.onStepOutcome(plan, gesture, readbackObservation(snapshot, tick), tick); syncTerminal(tick, CloseReason.NORMAL); return;
        }
        boolean same = stableSnapshot != null && StepReadback.sameStableView(stableSnapshot, snapshot,
                fromIsPlayer, step.from().index(), !fromIsPlayer, step.to().index());
        if (!same) { stableSnapshot = snapshot; stableSinceTick = tick; }
        boolean settled = same && tick - lastClickTick >= policy.settleTicks();
        boolean timedOut = tick >= readbackDeadline;
        if (!settled && !timedOut) return;
        machine.onStepOutcome(plan, gesture, readbackObservation(snapshot, tick), tick);
        Optional<TransferResult> terminal = machine.result();
        if (terminal.isPresent()) { result = terminal.get(); phase = TransferRunPhase.CLOSING; closeAfterTerminal(CloseReason.NORMAL); }
        else { resetStep(); phase = TransferRunPhase.READY; }
    }
    private Integer placementTarget(WindowSnapshot snapshot, TransferStep step, CursorView cursor) {
        String token = cursor.itemToken() == null ? "" : cursor.itemToken();
        if (token.isEmpty() || cursor.count() <= 0) return null;
        StepReadback.SlotView src = StepReadback.slot(snapshot, fromIsPlayer, step.from().index());
        StepReadback.SlotView dst = StepReadback.slot(snapshot, !fromIsPlayer, step.to().index());
        if (src.exists() && (src.empty() || token.equals(src.token())) && src.count() + cursor.count() <= src.maxStack())
            return fromIsPlayer ? StepReadback.containerWindowSlots(snapshot) + step.from().index() : step.from().index();
        if (dst.exists() && (dst.empty() || token.equals(dst.token())) && dst.count() + cursor.count() <= dst.maxStack())
            return !fromIsPlayer ? StepReadback.containerWindowSlots(snapshot) + step.to().index() : step.to().index();
        for (WindowSlot slot : snapshot.slots()) {
            String slotToken = slot.itemToken() == null ? "" : slot.itemToken();
            if (slot.count() == 0 && slot.maxStack() >= cursor.count() || token.equals(slotToken) && slot.count() + cursor.count() <= slot.maxStack())
                return slot.index();
        }
        return null;
    }
    /** Cancel without replay. Before a click this seals CANCELLED; after an in-flight click it aborts to UNCONFIRMED. */
    public TransferResult cancel(String reasonKey, long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        Optional<TransferResult> existing = result();
        if (existing.isPresent() && phase == TransferRunPhase.DONE) return existing.get();
        cancelReason = reasonKey != null && reasonKey.matches("[a-z0-9_.-]{1,40}") ? reasonKey : "cancelled";
        boolean inFlight = phase == TransferRunPhase.SENDING || phase == TransferRunPhase.READBACK;
        TransferResult cancelled = machine.cancel(plan, tick);
        this.result = cancelled; phase = TransferRunPhase.CLOSING;
        if (inFlight && endpoint != null) {
            try { endpoint.abort("player_takeover"); } catch (RuntimeException ignored) { }
            Map<String,String> evidence = new LinkedHashMap<>();
            evidence.put("close_status", "DEFERRED_AFTER_YIELD"); evidence.put("cancel_reason", cancelReason);
            closeEvidence = TransferEvidence.clean(evidence); phase = TransferRunPhase.DONE;
        } else closeAfterTerminal(inFlight ? CloseReason.ERROR : CloseReason.NORMAL);
        return cancelled;
    }
}
