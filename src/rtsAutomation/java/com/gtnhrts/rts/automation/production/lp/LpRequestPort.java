package com.gtnhrts.rts.automation.production.lp;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.production.lp.*;
import com.gtnhrts.rts.automation.storage.lp.LpRequestTableGateway;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * A-grade neutral LpPort. It never sends LP network packets, touches MainProxy/PacketHandler/LP
 * classes or writes a physical .order file. All effects go through injected narrow neutral ports.
 */
public final class LpRequestPort implements LpPort {
    public interface Transport { boolean submit(LpOrder submitted); }
    public interface Supplies { boolean reserve(String orderId, int amount, long tick); boolean confirm(String orderId, long amount, long tick); }
    public interface Environment { LpEnvGate.EnvFacts facts(LpOrder draft); }
    public interface ArrivalSource { Optional<LpArrivalVerifier.Observation> observe(LpOrder order, long tick); }
    private final LpEnvGate gate; private final LpTableReader tables; private final LpOrderFileStore files;
    private final LpArrivalVerifier verifier = new LpArrivalVerifier(); private final Environment environment;
    private final Transport transport; private final ArrivalSource arrivals; private final Supplies supplies; private final LongSupplier ticker;
    private final Map<String,LpOrder> orders = new LinkedHashMap<>(); private final Map<String,LpOrderTracker> trackers = new LinkedHashMap<>();
    private String activeId; private String lastCode = "";
    public LpRequestPort(LpEnvGate gate, LpTableReader tables, LpOrderFileStore files, Environment environment,
            Transport transport, ArrivalSource arrivals, Supplies supplies, LongSupplier ticker) {
        this.gate = Objects.requireNonNull(gate, "gate"); this.tables = Objects.requireNonNull(tables, "tables");
        this.files = Objects.requireNonNull(files, "files"); this.environment = Objects.requireNonNull(environment, "environment");
        this.transport = Objects.requireNonNull(transport, "transport"); this.arrivals = Objects.requireNonNull(arrivals, "arrivals");
        this.supplies = supplies; this.ticker = Objects.requireNonNull(ticker, "ticker");
    }
    public String lastCode() { return lastCode; }
    public Optional<LpOrder> find(String orderId) { return Optional.ofNullable(orders.get(orderId)); }
    /** Reads P064's frozen target directly; never recomputes or mutates a Plan. */
    public static Optional<LpOrder> draftFromPlan(Plan plan, String orderId, String worldKey, String playerKey,
            GridPos tablePos, String orderFileRef, long tick) {
        if (plan == null || plan.status() != PlanStatus.READY || plan.goal().key().kind() != com.gtnhrts.rts.api.resource.ResourceKind.ITEM
                || plan.goal().amount() <= 0 || tick < 0L) return Optional.empty();
        try {
            return Optional.of(new LpOrder(orderId, worldKey, playerKey, plan.goal().key().canonical(), plan.goal().amount(),
                    tablePos, LpOrderState.RECORDED, tick, tick, orderFileRef));
        } catch (RuntimeException invalid) { return Optional.empty(); }
    }
    private long now() { long tick = ticker.getAsLong(); if (tick < 0L) throw new IllegalArgumentException("negative tick"); return tick; }
    private static LpOrder failed(LpOrder draft) {
        return new LpOrder(draft.orderId(), draft.worldKey(), draft.playerKey(), draft.itemKey(), draft.remaining(), draft.tablePos(),
                LpOrderState.STALE, draft.createdAtTick(), draft.lastConfirmedTick(), draft.orderFileRef());
    }
    @Override public LpOrder submit(LpOrder draft) {
        Objects.requireNonNull(draft, "draft");
        if (draft.state() != LpOrderState.RECORDED) { lastCode = "RTS-EXEC-030"; return draft; }
        if (activeId != null && outstanding(orders.get(activeId))) { lastCode = "RTS-EXEC-023"; return draft; }
        long tick = now();
        if (draft.remaining() <= 0 || tick < draft.createdAtTick()) { lastCode = "RTS-RES-017"; return failed(draft); }
        LpEnvGate.EnvFacts facts;
        try { facts = environment.facts(draft); } catch (RuntimeException unavailable) { facts = null; }
        if (!gate.evaluate(facts).allowed()) { lastCode = "RTS-EXEC-021"; return failed(draft); }
        LpOrderFileStore.Result stored = files.write(LpOrderFile.from(draft), draft.orderFileRef());
        if (!stored.ok()) { lastCode = "RTS-EXEC-021"; return failed(draft); }
        if (supplies != null) {
            try { if (!supplies.reserve(draft.orderId(), draft.remaining(), tick)) { lastCode = "RTS-EXEC-023"; return failed(draft); } }
            catch (RuntimeException unavailable) { lastCode = "RTS-EXEC-023"; return failed(draft); }
        }
        LpOrderTracker tracker = new LpOrderTracker(draft);
        LpOrderTracker.Transition submitted = tracker.markSubmitted(tick);
        if (!submitted.ok()) { lastCode = "RTS-EXEC-030"; return failed(draft); }
        boolean accepted;
        try { accepted = transport.submit(submitted.order()); } catch (RuntimeException unavailable) { accepted = false; }
        if (!accepted) { lastCode = "RTS-EXEC-021"; return failed(submitted.order()); }
        trackers.put(draft.orderId(), tracker); orders.put(draft.orderId(), submitted.order()); activeId = draft.orderId(); lastCode = "";
        return submitted.order();
    }
    private static boolean outstanding(LpOrder order) {
        return order != null && (order.state() == LpOrderState.SUBMITTED || order.state() == LpOrderState.AWAITING
                || order.state() == LpOrderState.PARTIAL || order.state() == LpOrderState.WINDOW_INTERRUPTED);
    }
    @Override public LpOrder poll(String orderId) {
        LpOrderTracker tracker = trackers.get(orderId);
        if (tracker == null) { lastCode = "RTS-EXEC-030"; return null; }
        long tick = now(); LpOrder current = tracker.order();
        if (current.state() == LpOrderState.FULFILLED || current.state() == LpOrderState.TIMEOUT || current.state() == LpOrderState.STALE) {
            lastCode = current.state() == LpOrderState.TIMEOUT ? "RTS-EXEC-022" : ""; return current;
        }
        Optional<LpRequestTableGateway.LpTableObservation> observation = tables.observe(current, tick);
        boolean tableOk = observation.isPresent() && LpTableReader.confirmed27(observation.get());
        if (!tableOk) {
            tracker.onTableLost(tick); orders.put(orderId, tracker.order()); lastCode = "RTS-EXEC-021"; return tracker.order();
        }
        if (current.state() == LpOrderState.WINDOW_INTERRUPTED) {
            LpEnvGate.EnvFacts facts;
            try { facts = environment.facts(current); } catch (RuntimeException unavailable) { facts = null; }
            if (gate.evaluate(facts).allowed()) {
                tracker.recover(true); current = tracker.order(); orders.put(orderId, current);
            }
        }
        Optional<LpArrivalVerifier.Observation> arrival = Optional.empty();
        try { arrival = arrivals.observe(current, tick); } catch (RuntimeException unavailable) { arrival = Optional.empty(); }
        if (arrival != null && arrival.isPresent()) {
            LpArrivalVerifier.Observation observed = arrival.get();
            LpArrivalVerifier.Verification verified = verifier.verify(observed, tracker.lastProgressTick());
            if (verified.accepted() && verified.confirmedDelta() > 0L) {
                LpOrderTracker.Transition received = tracker.onArrival(tick, verified.confirmedDelta(), true, verified.inventoryFull());
                if (received.needsReceipt() && supplies != null) {
                    try { supplies.confirm(orderId, verified.confirmedDelta(), tick); } catch (RuntimeException ignored) { }
                }
                current = tracker.order(); orders.put(orderId, current);
            }
        }
        LpOrderTracker.Transition timed = tracker.onTick(tick); orders.put(orderId, tracker.order()); lastCode = timed.code();
        if (!outstanding(tracker.order()) && orderId.equals(activeId)) activeId = null;
        return tracker.order();
    }
}
