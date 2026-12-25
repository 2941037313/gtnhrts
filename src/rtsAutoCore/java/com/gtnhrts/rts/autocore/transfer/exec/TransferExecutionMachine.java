package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.storage.*;
import java.util.*;

/**
 * Single-run pure transfer state machine. Receipts are append-only and terminal results are frozen.
 * It never retries a failed click, rolls back confirmed amounts, changes plan steps or writes ledgers.
 */
public final class TransferExecutionMachine {
    public enum ActionKind { OBSERVE, SEND, STOP, DONE }
    public record NextAction(ActionKind kind, int stepIndex, StepGesture gesture, String code, long tick) {
        public NextAction { Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(code, "code"); }
    }
    private final TransferExecPolicy policy;
    private final GesturePlanner planner = new GesturePlanner();
    private final ReceiptClassifier classifier = new ReceiptClassifier();
    private final List<TransferReceipt> receipts = new ArrayList<>();
    private TransferRunPhase phase = TransferRunPhase.INIT;
    private int currentStep;
    private StepGesture pendingGesture;
    private TransferResult result;
    private String planId;
    private long lastTick;

    public TransferExecutionMachine(TransferExecPolicy policy) { this.policy = Objects.requireNonNull(policy, "policy"); }
    public TransferExecPolicy policy() { return policy; }
    public TransferRunPhase phase() { return phase; }
    public int currentStepIndex() { return currentStep; }
    public List<TransferReceipt> receipts() { return List.copyOf(receipts); }
    public Optional<TransferResult> result() { return Optional.ofNullable(result); }
    public Optional<StepGesture> pendingGesture() { return Optional.ofNullable(pendingGesture); }

    private void bind(TransferPlan plan, long tick) {
        Objects.requireNonNull(plan, "plan"); if (tick < 0L) throw new IllegalArgumentException("tick");
        if (planId == null) planId = plan.planId(); else if (!planId.equals(plan.planId())) throw new IllegalArgumentException("plan changed");
        if (plan.steps().isEmpty()) throw new IllegalArgumentException("empty plan");
        lastTick = Math.max(lastTick, tick);
    }
    /** Reports the next pure action without touching a port, world, inventory or time source. */
    public NextAction nextAction(TransferPlan plan, long tick) {
        bind(plan, tick);
        if (result != null) return new NextAction(ActionKind.DONE, currentStep, null, result.errorCode() == null ? "" : result.errorCode(), tick);
        if (phase == TransferRunPhase.SENDING && pendingGesture != null)
            return new NextAction(ActionKind.SEND, currentStep, pendingGesture, pendingGesture.unsupportedCode() == null ? "" : pendingGesture.unsupportedCode(), tick);
        if (phase == TransferRunPhase.READY || phase == TransferRunPhase.INIT)
            return new NextAction(ActionKind.OBSERVE, currentStep, null, "", tick);
        return new NextAction(ActionKind.STOP, currentStep, pendingGesture, "", tick);
    }
    /** Plan the pure gesture for current step using an observed before snapshot. */
    public StepGesture planCurrent(TransferPlan plan, StepObservation before, long tick) {
        bind(plan, tick);
        if (result != null || (phase != TransferRunPhase.INIT && phase != TransferRunPhase.READY)) throw new IllegalStateException("not observing");
        Objects.requireNonNull(before, "before");
        if (before.stepIndex() != currentStep) throw new IllegalArgumentException("observation step mismatch");
        pendingGesture = planner.plan(plan.steps().get(currentStep), before, policy);
        phase = TransferRunPhase.SENDING;
        return pendingGesture;
    }
    /** Seal the sole outcome receipt for the in-flight step. */
    public TransferReceipt onStepOutcome(TransferPlan plan, StepGesture gesture, StepObservation observation, long tick) {
        bind(plan, tick);
        Objects.requireNonNull(gesture, "gesture"); Objects.requireNonNull(observation, "observation");
        if (result != null || phase != TransferRunPhase.SENDING || pendingGesture == null) throw new IllegalStateException("no step in flight");
        if (gesture != pendingGesture && !gesture.equals(pendingGesture)) throw new IllegalArgumentException("gesture mismatch");
        if (gesture.stepIndex() != currentStep || observation.stepIndex() != currentStep) throw new IllegalArgumentException("step mismatch");
        ReceiptClassifier.Classification classified = classifier.classify(plan.planId(), plan.steps().get(currentStep), gesture, observation, policy);
        receipts.add(classified.receipt());
        pendingGesture = null;
        if (classified.confirmed() && currentStep + 1 < plan.steps().size()) {
            currentStep++; phase = TransferRunPhase.READY;
        } else {
            phase = TransferRunPhase.CLOSING;
            result = aggregate(plan, receipts, Math.max(tick, observation.observedAtTick()));
        }
        return classified.receipt();
    }
    /** Reject the current step before any click with a stable existing code; still seals one receipt. */
    public TransferReceipt rejectCurrent(TransferPlan plan, String code, StepObservation observation, long tick) {
        bind(plan, tick);
        if (result != null || (phase != TransferRunPhase.INIT && phase != TransferRunPhase.READY && phase != TransferRunPhase.SENDING))
            throw new IllegalStateException("cannot reject");
        if (observation == null || observation.stepIndex() != currentStep) throw new IllegalArgumentException("observation step");
        StepGesture rejected = StepGesture.unsupported(currentStep, Objects.requireNonNull(code, "code"));
        pendingGesture = rejected; phase = TransferRunPhase.SENDING;
        return onStepOutcome(plan, rejected, observation, tick);
    }
    /**
     * Stop before a normal step outcome. An unsent gesture is CANCELLED; a gesture already handed to
     * SENDING is conservatively UNCONFIRMED and never promoted to success.
     */
    public TransferResult cancel(TransferPlan plan, long tick) {
        bind(plan, tick);
        if (result != null) return result;
        if (currentStep < plan.steps().size()) {
            TransferStep step = plan.steps().get(currentStep);
            boolean inFlight = phase == TransferRunPhase.SENDING && pendingGesture != null;
            ReceiptState state = inFlight ? ReceiptState.UNCONFIRMED : ReceiptState.CANCELLED;
            Map<String,String> ev = new LinkedHashMap<>();
            ev.put("state", state.name()); ev.put("requested", Long.toString(step.amount())); ev.put("cancel", "RTS-INT-017");
            if (!inFlight) ev.put("error_code", "RTS-INT-017"); else ev.put("error_code", "RTS-INT-009");
            receipts.add(new TransferReceipt(plan.planId() + "@" + step.index(), step.index(), step.key(), step.amount(), 0L, 0L,
                    state, ev, tick));
        }
        pendingGesture = null; phase = TransferRunPhase.CLOSING;
        result = aggregate(plan, receipts, tick);
        return result;
    }
    /** Pure aggregation shared with read-only reconciliation. */
    public static TransferResult aggregate(TransferPlan plan, List<TransferReceipt> source, long tick) {
        Objects.requireNonNull(plan, "plan"); Objects.requireNonNull(source, "source");
        if (tick < 0L) throw new IllegalArgumentException("tick");
        List<TransferReceipt> frozen = List.copyOf(source);
        long confirmed = 0L; boolean lost = false, unconfirmed = false, allConfirmed = true, allCancelled = !frozen.isEmpty();
        long observed = frozen.isEmpty() ? tick : frozen.stream().mapToLong(TransferReceipt::observedAtTick).max().orElse(tick);
        String firstError = null;
        for (TransferReceipt receipt : frozen) {
            if (!receipt.receiptId().startsWith(plan.planId() + "@")) throw new IllegalArgumentException("foreign receipt");
            confirmed += receipt.confirmedAmount();
            if (receipt.state() == ReceiptState.LOST) lost = true;
            if (receipt.state() == ReceiptState.UNCONFIRMED) unconfirmed = true;
            if (receipt.state() != ReceiptState.CONFIRMED) allConfirmed = false;
            if (receipt.state() != ReceiptState.CANCELLED) allCancelled = false;
            if (firstError == null && receipt.evidence().get("error_code") != null) firstError = receipt.evidence().get("error_code");
        }
        boolean allSteps = frozen.size() == plan.steps().size();
        TransferStatus status; String error;
        if (unconfirmed) { status = TransferStatus.UNCERTAIN; error = firstError == null ? "RTS-INT-009" : firstError; }
        else if (lost) { status = confirmed > 0L ? TransferStatus.PARTIAL : TransferStatus.FAILED; error = "RTS-RES-012"; }
        else if (allSteps && allConfirmed) { status = TransferStatus.COMPLETED; error = null; }
        else if (confirmed > 0L) { status = TransferStatus.PARTIAL; error = firstError == null ? "RTS-INT-015" : firstError; }
        else if (allCancelled) { status = TransferStatus.CANCELLED; error = firstError == null ? "RTS-INT-017" : firstError; }
        else { status = TransferStatus.FAILED; error = firstError == null ? "RTS-RES-007" : firstError; }
        String messageKey = "rts.automation.storage.transfer.result." + status.name().toLowerCase(Locale.ROOT);
        return new TransferResult(plan.planId(), status, frozen, error, messageKey, Math.max(0L, observed));
    }
}
