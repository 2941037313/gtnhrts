package com.gtnhrts.rts.automation.production.ae2;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.plan.Ae2Port;
import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.production.ae2.Ae2ContinuationPlanner;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2NetworkGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2RequestTracker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * C05 Ae2Port adapter. It coordinates pure gates/tracker with injected read-only terminal/window
 * facts, a neutral transport/receipt port and C02 SUPPLY reservation writes. No AE2/Forge/Minecraft
 * type is loaded, no packet/pattern/CPU is sent or written, and no wall clock/thread/storage is used.
 * The first poll of a RECORDED request dispatches transport exactly once; later polls only query.
 */
public final class Ae2RequestPort implements Ae2Port {
    private static final String REASON_TIMEOUT = "rts.exec.ae2.timeout";
    private static final String REASON_WINDOW = "rts.exec.ae2.windowInterrupted";
    private static final String REASON_CONTINUATION = "rts.exec.ae2.continuation";
    private static final String REASON_DISPATCH_REJECTED = "rts.exec.ae2.dispatchRejected";
    private static final String REASON_DISPATCH_BLOCKED = "rts.exec.ae2.dispatchBlocked";
    private static final String REASON_RECEIPT_FAILURE = "rts.exec.ae2.receiptFailure";

    @FunctionalInterface
    public interface TickSource {
        long tick();
    }

    public enum DispatchOutcome { ACCEPTED, UNCERTAIN, REJECTED, PERMISSION_DENIED, STORAGE_UNAVAILABLE, WINDOW_INTERRUPTED }

    public record Dispatch(DispatchOutcome outcome, String receiptRef, String code, String detail) {
        public Dispatch {
            Objects.requireNonNull(outcome, "outcome");
            receiptRef = receiptRef == null ? "" : receiptRef;
            code = code == null ? "" : code;
            detail = detail == null ? "" : detail;
            validateReference(receiptRef, "receiptRef", 160);
            validateCode(code);
            validateDetail(detail);
        }
    }

    public enum PollOutcome {
        AWAITING, CONFIRMED, PARTIAL, UNCONFIRMED, STALE, FAILED, PERMISSION_DENIED,
        STORAGE_UNAVAILABLE, WINDOW_INTERRUPTED
    }

    public record PollResult(PollOutcome outcome, int confirmedTotal, String receiptRef, String code, String detail) {
        public PollResult {
            Objects.requireNonNull(outcome, "outcome");
            if (confirmedTotal < 0) throw new IllegalArgumentException("confirmedTotal must be >= 0");
            receiptRef = receiptRef == null ? "" : receiptRef;
            code = code == null ? "" : code;
            detail = detail == null ? "" : detail;
            validateReference(receiptRef, "receiptRef", 160);
            validateCode(code);
            validateDetail(detail);
        }
    }

    /** Injected actual AE2 request transport. Production must not be confused with the fake. */
    public interface Transport {
        Dispatch dispatch(Ae2Request request, long tick);

        PollResult poll(Ae2Request request, long tick);
    }

    /** Narrow C02 integration port; real ReservationLedger is wrapped below. */
    public interface SupplyLedger {
        ReservationId reserveSupply(String requestId, String orderId, String stageId, String keyCanonical,
                int amount, long tick);

        void confirmSupply(ReservationId reservationId, int amount, long tick);

        void releaseRemaining(ReservationId reservationId, String reasonKey, long tick);

        void loseRemaining(ReservationId reservationId, String reasonKey, long tick);
    }

    @FunctionalInterface
    public interface KeyResolver {
        ResourceKey resolve(String keyCanonical);
    }

    @FunctionalInterface
    public interface TaskResolver {
        TaskId resolve(String orderId, String stageId);
    }

    /**
     * Real P017 binding: only reserve/confirm/release/markLost on C02 ReservationLedger, kind
     * SUPPLY, no own ledger, no direct storage mutation, no persisted state here.
     */
    public static SupplyLedger reservationLedger(ReservationLedger ledger, TaskResolver tasks, KeyResolver keys) {
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(keys, "keys");
        return new SupplyLedger() {
            @Override public ReservationId reserveSupply(String requestId, String orderId, String stageId,
                    String keyCanonical, int amount, long tick) {
                Objects.requireNonNull(requestId, "requestId");
                TaskId task = tasks.resolve(orderId, stageId);
                ResourceKey key = keys.resolve(keyCanonical);
                if (task == null || key == null)
                    throw new IllegalArgumentException("task/key resolver returned null");
                Reservation reservation = ledger.reserve(new ReservationRequest(task, ReservationKind.SUPPLY,
                        MatchMode.EXACT, new ResourceAmount(key, amount, key.unit()), null, false, 0L), tick);
                if (reservation == null) throw new IllegalStateException("ledger returned null reservation");
                return reservation.id();
            }

            @Override public void confirmSupply(ReservationId reservationId, int amount, long tick) {
                Objects.requireNonNull(reservationId, "reservationId");
                ledger.confirm(reservationId, amount, tick);
            }

            @Override public void releaseRemaining(ReservationId reservationId, String reasonKey, long tick) {
                Objects.requireNonNull(reservationId, "reservationId");
                Objects.requireNonNull(reasonKey, "reasonKey");
                Reservation current = ledger.findReservation(reservationId)
                        .orElseThrow(() -> new IllegalStateException("supply reservation missing"));
                long remaining = current.remaining();
                if (remaining > 0L) ledger.release(reservationId, remaining, reasonKey, tick);
            }

            @Override public void loseRemaining(ReservationId reservationId, String reasonKey, long tick) {
                Objects.requireNonNull(reservationId, "reservationId");
                Objects.requireNonNull(reasonKey, "reasonKey");
                Reservation current = ledger.findReservation(reservationId)
                        .orElseThrow(() -> new IllegalStateException("supply reservation missing"));
                long remaining = current.remaining();
                if (remaining > 0L) ledger.markLost(reservationId, remaining, reasonKey, tick);
            }
        };
    }

    private final Ae2RequestTracker tracker;
    private final Ae2TerminalReader terminalReader;
    private final Ae2WindowVerifier windowVerifier;
    private final Transport transport;
    private final SupplyLedger ledger;
    private final TickSource tickSource;
    private final Map<String, ReservationId> supplyIds = new LinkedHashMap<>();
    private final List<Ae2RequestEvidence.Receipt> receipts = new ArrayList<>();
    private long receiptSequence;
    private long lastTick;

    public Ae2RequestPort(TickSource tickSource, Ae2TerminalReader terminalReader, Ae2WindowVerifier windowVerifier,
            Transport transport, SupplyLedger ledger) {
        this(tickSource, terminalReader, windowVerifier, transport, ledger, new Ae2RequestTracker());
    }

    public Ae2RequestPort(TickSource tickSource, Ae2TerminalReader terminalReader, Ae2WindowVerifier windowVerifier,
            Transport transport, SupplyLedger ledger, Ae2RequestTracker tracker) {
        this.tickSource = Objects.requireNonNull(tickSource, "tickSource");
        this.terminalReader = Objects.requireNonNull(terminalReader, "terminalReader");
        this.windowVerifier = Objects.requireNonNull(windowVerifier, "windowVerifier");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.tracker = Objects.requireNonNull(tracker, "tracker");
    }

    public synchronized List<Ae2RequestEvidence.Receipt> receipts() { return List.copyOf(receipts); }

    public synchronized List<Ae2RequestEvidence.Receipt> receiptsFor(String requestId) {
        List<Ae2RequestEvidence.Receipt> selected = new ArrayList<>();
        for (Ae2RequestEvidence.Receipt receipt : receipts)
            if (Objects.equals(requestId, receipt.requestId())) selected.add(receipt);
        return List.copyOf(selected);
    }

    public synchronized Optional<Ae2Request> find(String requestId) { return tracker.find(requestId); }

    @Override public synchronized Ae2Request submit(Ae2Request draft) {
        Objects.requireNonNull(draft, "draft");
        Optional<Ae2Request> existing = tracker.find(draft.requestId());
        if (existing.isPresent()) return existing.get();
        long tick = now();
        Ae2Request recorded = tracker.record(draft);
        Ae2TerminalReader.TerminalRead read = terminalReader.read(draft, tick);
        Ae2NetworkGate.Result network = network(read, draft);
        if (!network.usable()) {
            Ae2RequestState target = network.status() == Ae2NetworkGate.Status.PERMISSION_DENIED
                    ? Ae2RequestState.PERMISSION_DENIED
                    : network.status() == Ae2NetworkGate.Status.STORAGE_UNAVAILABLE
                    ? Ae2RequestState.STORAGE_UNAVAILABLE : Ae2RequestState.FAILED;
            return reject(recorded, target, network.code(), network.detail(), tick);
        }
        Ae2WindowVerifier.Result window = windowVerifier.verify(draft, tick);
        if (!window.openConfirmed()) {
            Ae2RequestState target = "RTS-EXEC-018".equals(window.code())
                    ? Ae2RequestState.PERMISSION_DENIED : Ae2RequestState.FAILED;
            return reject(recorded, target, window.code(), window.detail(), tick);
        }
        KindVerdict allowed = checkKind(draft, network, read, tick);
        if (!allowed.allowed())
            return reject(recorded, allowed.target(), allowed.code(), allowed.detail(), tick);
        ReservationId reservationId;
        try {
            reservationId = ledger.reserveSupply(draft.requestId(), draft.orderId(), draft.stageId(), draft.key(),
                    draft.requested(), tick);
            if (reservationId == null) throw new IllegalStateException("null supply reservation");
        } catch (RuntimeException denied) {
            return reject(recorded, Ae2RequestState.FAILED, ledgerCode(denied), "ledgerReserveRejected", tick);
        }
        supplyIds.put(draft.requestId(), reservationId);
        String action = draft.continuationOf() == null ? "RECORDED" : "CONTINUATION";
        String detail = draft.continuationOf() == null ? "recorded" : "continuationRecorded";
        String evidence = evidence("", detail, recorded, reservationId.canonical(), tick, 0).encode();
        Ae2Request updated = tracker.annotate(draft.requestId(), evidence);
        addReceipt(action, updated, 0, tick, evidence);
        return updated;
    }

    @Override public synchronized Ae2Request poll(String requestId) {
        if (requestId == null) return null;
        Optional<Ae2Request> found = tracker.find(requestId);
        if (found.isEmpty()) return null;
        long tick = now();
        Ae2Request request = found.get();
        return switch (request.state()) {
            case RECORDED -> dispatchRecorded(request, tick);
            case SUBMITTED -> {
                String evidence = evidence("", "submittedOutcomeUnknown", request, reservationText(request),
                        tick, tracker.interruptions(requestId)).encode();
                Ae2Request updated = tracker.markAwaiting(requestId, tick, evidence);
                addReceipt("AWAITING", updated, updated.confirmed(), tick, evidence);
                yield updated;
            }
            case AWAITING, WINDOW_INTERRUPTED -> pollInFlight(request, tick);
            default -> request;
        };
    }

    /**
     * Plans (does not record/submit/settle) a continuation from fresh read-only facts. The caller
     * submits the returned DRAFT (or uses continueRequest). In-flight/failed/denied requests yield
     * NONE or FAILED; manual STORAGE_UNAVAILABLE fails with 019 rather than silently changing source.
     */
    public synchronized Ae2ContinuationPlanner.Result planContinuation(String originalId, String nextRequestId,
            String nextTerminalRef, boolean automatic) {
        if (originalId == null) return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED,
                null, Ae2NetworkGate.NETWORK_UNKNOWN, "unknownRequest");
        Optional<Ae2Request> found = tracker.find(originalId);
        if (found.isEmpty()) return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED,
                null, Ae2NetworkGate.NETWORK_UNKNOWN, "unknownRequest");
        Ae2Request original = found.get();
        long tick = now();
        for (Ae2Request stored : tracker.records()) {
            if (originalId.equals(stored.continuationOf()))
                return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.NONE, null, "",
                        "continuationAlreadyExists");
        }
        String terminalRef = nextTerminalRef == null ? original.terminalRef() : nextTerminalRef;
        Ae2RequestState state = original.state();
        boolean candidate = state == Ae2RequestState.PARTIAL || state == Ae2RequestState.STORAGE_UNAVAILABLE
                || state == Ae2RequestState.TIMEOUT;
        if (!candidate)
            return Ae2ContinuationPlanner.plan(original, original.confirmed(), nextRequestId, terminalRef,
                    automatic, null, null);
        if (terminalRef.isBlank())
            return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED, null,
                    Ae2NetworkGate.NETWORK_UNKNOWN, "terminalMissing");
        if (state == Ae2RequestState.PARTIAL && !terminalRef.equals(original.terminalRef()))
            return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED, null,
                    Ae2NetworkGate.NETWORK_UNKNOWN, "terminalSwitchNotAllowed");
        Ae2Request probe = withTerminal(original, terminalRef);
        Ae2TerminalReader.TerminalRead read = terminalReader.read(probe, tick);
        Ae2NetworkGate.Result network = network(read, probe);
        if (!network.usable())
            return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED, null,
                    network.code(), network.detail());
        Ae2WindowVerifier.Result window = windowVerifier.verify(probe, tick);
        if (!window.openConfirmed())
            return new Ae2ContinuationPlanner.Result(Ae2ContinuationPlanner.Outcome.FAILED, null,
                    window.code(), window.detail());
        Ae2CraftGate.CraftObservation craft = original.kind() == Ae2RequestKind.CRAFT_REQUEST
                ? terminalReader.craftable(probe, tick) : null;
        return Ae2ContinuationPlanner.plan(original, original.confirmed(), nextRequestId, terminalRef,
                automatic, Ae2TerminalReader.view(read), craft);
    }

    public synchronized Ae2ContinuationPlanner.Result planContinuation(String originalId, String nextRequestId,
            boolean automatic) {
        String terminalRef = tracker.find(originalId).map(Ae2Request::terminalRef).orElse(null);
        return planContinuation(originalId, nextRequestId, terminalRef, automatic);
    }

    public synchronized Optional<Ae2Request> continuationDraft(String originalId, String nextRequestId,
            String nextTerminalRef, boolean automatic) {
        Ae2ContinuationPlanner.Result result = planContinuation(originalId, nextRequestId, nextTerminalRef, automatic);
        return result.outcome() == Ae2ContinuationPlanner.Outcome.CONTINUE
                ? Optional.of(result.draft()) : Optional.empty();
    }

    public synchronized Optional<Ae2Request> continueRequest(String originalId, String nextRequestId,
            String nextTerminalRef, boolean automatic) {
        Optional<Ae2Request> draft = continuationDraft(originalId, nextRequestId, nextTerminalRef, automatic);
        return draft.map(this::submit);
    }

    private Ae2Request dispatchRecorded(Ae2Request request, long tick) {
        String requestId = request.requestId();
        Ae2TerminalReader.TerminalRead read = terminalReader.read(request, tick);
        Ae2NetworkGate.Result network = network(read, request);
        if (!network.usable()) {
            Ae2RequestState target = network.status() == Ae2NetworkGate.Status.PERMISSION_DENIED
                    ? Ae2RequestState.PERMISSION_DENIED
                    : network.status() == Ae2NetworkGate.Status.STORAGE_UNAVAILABLE
                    ? Ae2RequestState.STORAGE_UNAVAILABLE : Ae2RequestState.FAILED;
            return failBeforeDispatch(request, target, network.code(), network.detail(), tick,
                    REASON_DISPATCH_BLOCKED);
        }
        Ae2WindowVerifier.Result window = windowVerifier.verify(request, tick);
        if (!window.openConfirmed()) {
            Ae2RequestState target = "RTS-EXEC-018".equals(window.code())
                    ? Ae2RequestState.PERMISSION_DENIED : Ae2RequestState.FAILED;
            return failBeforeDispatch(request, target, window.code(), window.detail(), tick,
                    REASON_DISPATCH_BLOCKED);
        }
        KindVerdict allowed = checkKind(request, network, read, tick);
        if (!allowed.allowed())
            return failBeforeDispatch(request, allowed.target(), allowed.code(), allowed.detail(), tick,
                    REASON_DISPATCH_BLOCKED);
        String reservation = reservationText(request);
        String submitEvidence = evidence("", "submitting", request, reservation, tick,
                tracker.interruptions(requestId)).encode();
        Ae2Request submitted = tracker.beginSubmit(requestId, tick, submitEvidence);
        addReceipt("SUBMITTED", submitted, submitted.confirmed(), tick, submitEvidence);
        Dispatch dispatch;
        try {
            dispatch = transport.dispatch(submitted, tick);
        } catch (RuntimeException uncertain) {
            dispatch = new Dispatch(DispatchOutcome.UNCERTAIN, "", "", "dispatchException");
        }
        if (dispatch == null) dispatch = new Dispatch(DispatchOutcome.UNCERTAIN, "", "", "dispatchNull");
        switch (dispatch.outcome()) {
            case ACCEPTED -> {
                String evidence = evidence("", "dispatchAccepted", submitted, dispatch.receiptRef(), reservation,
                        tick, tracker.interruptions(requestId)).encode();
                Ae2Request updated = tracker.markAwaiting(requestId, tick, evidence);
                addReceipt("AWAITING", updated, updated.confirmed(), tick, evidence);
                return updated;
            }
            case UNCERTAIN -> {
                String code = dispatch.code().isEmpty() ? "RTS-EXEC-008" : dispatch.code();
                String evidence = evidence(code, dispatch.detail().isEmpty() ? "dispatchUncertain" : dispatch.detail(),
                        submitted, dispatch.receiptRef(), reservation, tick,
                        tracker.interruptions(requestId)).encode();
                Ae2Request updated = tracker.markAwaiting(requestId, tick, evidence);
                addReceipt("AWAITING", updated, updated.confirmed(), tick, evidence);
                return updated;
            }
            case WINDOW_INTERRUPTED -> {
                return windowInterrupted(submitted, tick, dispatch.receiptRef(),
                        dispatch.detail().isEmpty() ? "dispatchWindowInterrupted" : dispatch.detail());
            }
            default -> {
                Ae2RequestState target = dispatch.outcome() == DispatchOutcome.PERMISSION_DENIED
                        ? Ae2RequestState.PERMISSION_DENIED
                        : dispatch.outcome() == DispatchOutcome.STORAGE_UNAVAILABLE
                        ? Ae2RequestState.STORAGE_UNAVAILABLE : Ae2RequestState.FAILED;
                String code = dispatch.code().isEmpty()
                        ? (target == Ae2RequestState.PERMISSION_DENIED ? "RTS-EXEC-018"
                        : target == Ae2RequestState.STORAGE_UNAVAILABLE ? "RTS-EXEC-019" : "RTS-EXEC-019")
                        : dispatch.code();
                String evidence = evidence(code, dispatch.detail(), submitted, dispatch.receiptRef(), reservation,
                        tick, tracker.interruptions(requestId)).encode();
                Ae2Request failed = tracker.fail(requestId, target, tick, evidence);
                safeRelease(request, REASON_DISPATCH_REJECTED, tick);
                addReceipt("FAILED", failed, failed.confirmed(), tick, evidence);
                return failed;
            }
        }
    }

    private Ae2Request pollInFlight(Ae2Request request, long tick) {
        PollResult poll;
        try {
            poll = transport.poll(request, tick);
        } catch (RuntimeException unavailable) {
            poll = new PollResult(PollOutcome.UNCONFIRMED, 0, "", "RTS-EXEC-008", "pollException");
        }
        if (poll == null) poll = new PollResult(PollOutcome.UNCONFIRMED, 0, "", "RTS-EXEC-008", "pollNull");
        return switch (poll.outcome()) {
            case CONFIRMED, PARTIAL -> applyProgress(request, poll, tick);
            case AWAITING -> pending(request, tick, "", poll.detail(), poll.receiptRef(), false);
            case UNCONFIRMED -> pending(request, tick, poll.code().isEmpty() ? "RTS-EXEC-008" : poll.code(),
                    poll.detail(), poll.receiptRef(), true);
            case STALE -> pending(request, tick, poll.code().isEmpty() ? "RTS-EXEC-010" : poll.code(),
                    poll.detail(), poll.receiptRef(), true);
            case WINDOW_INTERRUPTED -> {
                if (tracker.timeoutDue(request.requestId(), tick))
                    yield timeout(request, tick, poll.receiptRef());
                yield windowInterrupted(request, tick, poll.receiptRef(), poll.detail());
            }
            case FAILED -> failInFlight(request, Ae2RequestState.FAILED,
                    poll.code().isEmpty() ? "RTS-EXEC-019" : poll.code(), poll.detail(), poll.receiptRef(),
                    REASON_RECEIPT_FAILURE, tick);
            case PERMISSION_DENIED -> failInFlight(request, Ae2RequestState.PERMISSION_DENIED,
                    poll.code().isEmpty() ? "RTS-EXEC-018" : poll.code(), poll.detail(), poll.receiptRef(),
                    REASON_RECEIPT_FAILURE, tick);
            case STORAGE_UNAVAILABLE -> failInFlight(request, Ae2RequestState.STORAGE_UNAVAILABLE,
                    poll.code().isEmpty() ? "RTS-EXEC-019" : poll.code(), poll.detail(), poll.receiptRef(),
                    REASON_RECEIPT_FAILURE, tick);
        };
    }

    private Ae2Request applyProgress(Ae2Request request, PollResult poll, long tick) {
        String requestId = request.requestId();
        int requested = request.requested();
        int confirmedTotal = poll.confirmedTotal();
        boolean valid = false;
        if (poll.outcome() == PollOutcome.CONFIRMED) {
            valid = confirmedTotal == requested
                    || (confirmedTotal > request.confirmed() && confirmedTotal < requested);
        } else {
            valid = confirmedTotal == requested
                    || (confirmedTotal > request.confirmed() && confirmedTotal < requested);
        }
        if (!valid)
            return pending(request, tick, "RTS-EXEC-008", "receiptInconsistent", poll.receiptRef(), true);
        ReservationId reservationId = reservationId(request);
        String reservation = reservationText(request);
        if (reservationId == null)
            return failInFlight(request, Ae2RequestState.FAILED, "RTS-EXEC-019", "reservationMissing",
                    poll.receiptRef(), REASON_RECEIPT_FAILURE, tick);
        int delta = confirmedTotal - request.confirmed();
        try {
            ledger.confirmSupply(reservationId, delta, tick);
            if (confirmedTotal < requested)
                ledger.releaseRemaining(reservationId, REASON_CONTINUATION, tick);
        } catch (RuntimeException denied) {
            String code = ledgerCode(denied);
            String detail = confirmedTotal < requested ? "ledgerSettleRejected" : "ledgerConfirmRejected";
            String evidence = evidence(code, detail, request, poll.receiptRef(), reservation, tick,
                    tracker.interruptions(requestId)).encode();
            Ae2Request failed = tracker.fail(requestId, Ae2RequestState.FAILED, tick, evidence);
            addReceipt("FAILED", failed, request.confirmed(), tick, evidence);
            return failed;
        }
        ReceiptStatus status = confirmedTotal == requested ? ReceiptStatus.CONFIRMED : ReceiptStatus.PARTIAL;
        String code = status == ReceiptStatus.CONFIRMED ? "" : "RTS-EXEC-009";
        String detail = status == ReceiptStatus.CONFIRMED ? "receiptConfirmed" : "receiptPartial";
        String evidence = evidence(code, detail, request, poll.receiptRef(), reservation, tick, 0).encode();
        Ae2Request updated = tracker.applyReceipt(requestId, status, confirmedTotal, tick, evidence);
        addReceipt("RECEIPT", updated, confirmedTotal, tick, evidence);
        return updated;
    }

    private Ae2Request pending(Ae2Request request, long tick, String code, String detail, String receiptRef,
            boolean writeReceipt) {
        String requestId = request.requestId();
        Ae2WindowVerifier.Result window = windowVerifier.verify(request, tick);
        if (!window.openConfirmed()) {
            if ("RTS-EXEC-018".equals(window.code())) {
                return failInFlight(request, Ae2RequestState.PERMISSION_DENIED, window.code(), window.detail(),
                        receiptRef, REASON_RECEIPT_FAILURE, tick);
            }
            if (tracker.timeoutDue(requestId, tick)) return timeout(request, tick, receiptRef);
            return windowInterrupted(request, tick, receiptRef, "windowInterrupted");
        }
        String reservation = reservationText(request);
        String evidence = evidence(code, detail, request, receiptRef, reservation, tick, 0).encode();
        Ae2Request updated = tracker.notePending(requestId, tick, evidence);
        if (tracker.timeoutDue(requestId, tick)) return timeout(request, tick, receiptRef);
        if (writeReceipt) addReceipt("RECEIPT_UNCONFIRMED", updated, request.confirmed(), tick, evidence);
        return updated;
    }

    private Ae2Request timeout(Ae2Request request, long tick, String receiptRef) {
        String requestId = request.requestId();
        String reservation = reservationText(request);
        String evidence = evidence("RTS-EXEC-019", "timeout", request, receiptRef, reservation, tick,
                tracker.interruptions(requestId)).encode();
        Ae2Request updated = tracker.fail(requestId, Ae2RequestState.STORAGE_UNAVAILABLE, tick, evidence);
        safeLose(request, REASON_TIMEOUT, tick);
        addReceipt("TIMEOUT", updated, updated.confirmed(), tick, evidence);
        return updated;
    }

    private Ae2Request windowInterrupted(Ae2Request request, long tick, String receiptRef, String detail) {
        String requestId = request.requestId();
        String reservation = reservationText(request);
        String initial = evidence("RTS-EXEC-020", detail, request, receiptRef, reservation, tick, 1).encode();
        Ae2Request updated = tracker.markWindowInterrupted(requestId, tick, initial);
        int streak = tracker.interruptions(requestId);
        String finalDetail = updated.state() == Ae2RequestState.FAILED ? "windowInterruptLimit" : detail;
        String finalEvidence = evidence("RTS-EXEC-020", finalDetail, updated, receiptRef, reservation, tick,
                streak).encode();
        updated = tracker.annotate(requestId, finalEvidence);
        if (updated.state() == Ae2RequestState.FAILED) safeLose(request, REASON_WINDOW, tick);
        addReceipt("WINDOW_INTERRUPTED", updated, updated.confirmed(), tick, finalEvidence);
        return updated;
    }

    private Ae2Request failInFlight(Ae2Request request, Ae2RequestState target, String code, String detail,
            String receiptRef, String reason, long tick) {
        String requestId = request.requestId();
        String reservation = reservationText(request);
        String evidence = evidence(code, detail, request, receiptRef, reservation, tick,
                tracker.interruptions(requestId)).encode();
        Ae2Request failed = tracker.fail(requestId, target, tick, evidence);
        safeLose(request, reason, tick);
        addReceipt("FAILED", failed, failed.confirmed(), tick, evidence);
        return failed;
    }

    private Ae2Request reject(Ae2Request recorded, Ae2RequestState target, String code, String detail, long tick) {
        String evidence = evidence(code, detail, recorded, "", tick, 0).encode();
        Ae2Request failed = tracker.fail(recorded.requestId(), target, tick, evidence);
        addReceipt("REJECTED", failed, 0, tick, evidence);
        return failed;
    }

    private Ae2Request failBeforeDispatch(Ae2Request request, Ae2RequestState target, String code, String detail,
            long tick, String reason) {
        String reservation = reservationText(request);
        String evidence = evidence(code, detail, request, reservation, tick,
                tracker.interruptions(request.requestId())).encode();
        Ae2Request failed = tracker.fail(request.requestId(), target, tick, evidence);
        safeRelease(request, reason, tick);
        addReceipt("REJECTED", failed, failed.confirmed(), tick, evidence);
        return failed;
    }

    private record KindVerdict(boolean allowed, Ae2RequestState target, String code, String detail) { }

    private KindVerdict checkKind(Ae2Request request, Ae2NetworkGate.Result network,
            Ae2TerminalReader.TerminalRead read, long tick) {
        if (request.kind() == Ae2RequestKind.CRAFT_REQUEST) {
            Ae2CraftGate.CraftObservation craft = terminalReader.craftable(request, tick);
            Ae2CraftGate.Decision decision = Ae2CraftGate.check(request, network, craft);
            if (decision.allowed()) return new KindVerdict(true, null, "", "");
            Ae2RequestState target = "RTS-EXEC-018".equals(decision.code()) ? Ae2RequestState.PERMISSION_DENIED
                    : "RTS-EXEC-019".equals(decision.code()) ? Ae2RequestState.STORAGE_UNAVAILABLE
                    : Ae2RequestState.FAILED;
            return new KindVerdict(false, target, decision.code(), decision.detail());
        }
        if (network.status() != Ae2NetworkGate.Status.CONFIRMED_STOCK
                || Ae2NetworkGate.confirmedAmount(read.snapshot(), request.key()) < request.requested())
            return new KindVerdict(false, Ae2RequestState.FAILED, Ae2NetworkGate.NETWORK_UNKNOWN,
                    "insufficientConfirmedStock");
        return new KindVerdict(true, null, "", "");
    }

    private Ae2NetworkGate.Result network(Ae2TerminalReader.TerminalRead read, Ae2Request request) {
        Ae2NetworkGate.Result network = Ae2NetworkGate.evaluate(Ae2TerminalReader.view(read));
        if (!Ae2TerminalReader.matchesRequest(read, request) || !network.gridIdentity().equals(request.gridIdentity()))
            return new Ae2NetworkGate.Result(Ae2NetworkGate.Status.UNKNOWN, Ae2NetworkGate.NETWORK_UNKNOWN,
                    "terminalIdentityMismatch", network.gridIdentity());
        return network;
    }

    private Ae2RequestEvidence.Evidence evidence(String code, String detail, Ae2Request request,
            String reservationId, long tick, int interruptions) {
        return new Ae2RequestEvidence.Evidence(code, detail, request.gridIdentity(), request.terminalRef(), "",
                reservationId, interruptions, tick);
    }

    private Ae2RequestEvidence.Evidence evidence(String code, String detail, Ae2Request request,
            String receiptRef, String reservationId, long tick, int interruptions) {
        return new Ae2RequestEvidence.Evidence(code, detail, request.gridIdentity(), request.terminalRef(),
                receiptRef, reservationId, interruptions, tick);
    }

    private void addReceipt(String action, Ae2Request request, int observed, long tick, String evidence) {
        Ae2RequestEvidence.Receipt receipt = new Ae2RequestEvidence.Receipt("ae2receipt:" + (++receiptSequence),
                request.requestId(), action, request.state(), request.requested(), request.confirmed(), observed,
                tick, evidence);
        receipts.add(receipt);
    }

    private ReservationId reservationId(Ae2Request request) {
        ReservationId known = supplyIds.get(request.requestId());
        if (known != null) return known;
        String token = request.evidence();
        if (token == null || token.isEmpty()) return null;
        try {
            String text = Ae2RequestEvidence.decode(token).reservationId();
            if (text.isEmpty()) return null;
            ReservationId parsed = ReservationId.parse(text);
            supplyIds.put(request.requestId(), parsed);
            return parsed;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private String reservationText(Ae2Request request) {
        ReservationId id = reservationId(request);
        return id == null ? "" : id.canonical();
    }

    private void safeRelease(Ae2Request request, String reasonKey, long tick) {
        ReservationId id = reservationId(request);
        if (id == null) return;
        try { ledger.releaseRemaining(id, reasonKey, tick); }
        catch (RuntimeException ignored) { /* hold remains fail-closed; never retry world action */ }
    }

    private void safeLose(Ae2Request request, String reasonKey, long tick) {
        ReservationId id = reservationId(request);
        if (id == null) return;
        try { ledger.loseRemaining(id, reasonKey, tick); }
        catch (RuntimeException ignored) { /* unresolved hold is conservative; request already terminal */ }
    }

    private static String ledgerCode(RuntimeException failure) {
        if (failure instanceof ReservationDeniedException denied && denied.errorCode() != null
                && denied.errorCode().matches("RTS-[A-Z0-9]+-[0-9]{3}")) return denied.errorCode();
        return "RTS-EXEC-019";
    }

    private static Ae2Request withTerminal(Ae2Request request, String terminalRef) {
        return new Ae2Request(request.requestId(), request.orderId(), request.stageId(), request.continuationOf(),
                request.kind(), request.gridIdentity(), terminalRef, request.key(), request.requested(),
                request.confirmed(), request.state(), request.submittedTick(), request.evidence());
    }

    private long now() {
        long value;
        try { value = tickSource.tick(); }
        catch (RuntimeException unavailable) { throw new IllegalStateException("tick source unavailable"); }
        if (value < 0L) throw new IllegalArgumentException("tick must be >= 0");
        if (value < lastTick) value = lastTick;
        lastTick = value;
        return value;
    }

    private static void validateReference(String value, String name, int max) {
        if (value.length() > max || value.chars().anyMatch(c -> c < 0x20 || c == 0x7f))
            throw new IllegalArgumentException(name + " invalid");
    }

    private static void validateCode(String code) {
        if (!code.isEmpty() && !code.matches("RTS-[A-Z0-9]+-[0-9]{3}"))
            throw new IllegalArgumentException("stable RTS code required");
    }

    private static void validateDetail(String detail) {
        if (detail.isEmpty() || !detail.matches("[A-Za-z0-9_.:+-]{1,96}"))
            throw new IllegalArgumentException("detail must be a bounded stable token");
    }
}
