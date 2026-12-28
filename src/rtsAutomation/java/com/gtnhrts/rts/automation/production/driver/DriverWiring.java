package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.automation.production.queue.QueueDriverCallbacks;
import com.gtnhrts.rts.automation.production.ae2.Ae2RequestPort;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Explicit injected wiring for P073. Optional actual host ports are carried for assembly, while
 * execution effects go only through the narrow neutral seams implemented by the host adapter.
 */
public final class DriverWiring {
    @FunctionalInterface public interface OrderSource { Optional<ProductionOrder> resolve(String orderId, long tick); }
    @FunctionalInterface public interface RequestSource { Optional<PlanRequest> latest(ProductionOrder order, long tick); }
    public interface LifecycleBridge {
        boolean opened(ScopeId scope, String entryId, String orderId);
        boolean executing(ScopeId scope, String entryId, String orderId);
        boolean progress(ScopeId scope, String entryId, String orderId, int confirmedProduced);
        boolean completed(ScopeId scope, String entryId, String orderId, int confirmedProduced);
        boolean waitingManual(ScopeId scope, String entryId, String orderId, String reasonCode);
        boolean failed(ScopeId scope, String entryId, String orderId, String reasonCode);
        boolean cancelled(ScopeId scope, String entryId, String orderId, boolean partialOrUnconfirmed);
    }
    @FunctionalInterface public interface Ae2Continuation {
        Optional<Ae2Request> continueRequest(String originalId, String nextRequestId, String nextTerminalRef, boolean automatic);
    }
    public final PlanService plans; public final DriverMachinePort machines; public final DriverPersistence persistence;
    public final DriverEvidenceSink evidence; public final OrderSource orders; public final RequestSource requests;
    public final LifecycleBridge lifecycle; public final LongSupplier ticker;
    public QueueService queue; public PortScheduler portScheduler; public Ae2Port ae2; public LpPort lp; public ReservationLedger ledger;
    public PortClaimScheduler portClaims;
    public Ae2Continuation ae2Continuation;
    public DriverWiring(PlanService plans, DriverMachinePort machines, DriverPersistence persistence,
            DriverEvidenceSink evidence, OrderSource orders, RequestSource requests, LifecycleBridge lifecycle, LongSupplier ticker) {
        this.plans = Objects.requireNonNull(plans, "plans"); this.machines = Objects.requireNonNull(machines, "machines");
        this.persistence = Objects.requireNonNull(persistence, "persistence"); this.evidence = Objects.requireNonNull(evidence, "evidence");
        this.orders = Objects.requireNonNull(orders, "orders"); this.requests = Objects.requireNonNull(requests, "requests");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle"); this.ticker = Objects.requireNonNull(ticker, "ticker");
    }
    public DriverWiring withQueue(QueueService value) { this.queue = value; return this; }
    public DriverWiring withPorts(PortScheduler ports, Ae2Port ae2, LpPort lp, ReservationLedger ledger) {
        this.portScheduler = ports; if (ports instanceof PortClaimScheduler actual) this.portClaims = actual;
        if (ae2 instanceof Ae2RequestPort actualAe2)
            this.ae2Continuation = (originalId, nextRequestId, nextTerminalRef, automatic) ->
                    actualAe2.continueRequest(originalId, nextRequestId, nextTerminalRef, automatic);
        this.ae2 = ae2; this.lp = lp; this.ledger = ledger; return this;
    }
    public DriverWiring withAe2Continuation(Ae2Continuation value) { this.ae2Continuation = value; return this; }
    public DriverWiring withPortClaims(PortClaimScheduler actual) {
        this.portClaims = actual; this.portScheduler = actual; return this;
    }
    /** Thin adapter onto the real P065 callbacks; no queue state is edited here. */
    public static LifecycleBridge fromQueueCallbacks(QueueDriverCallbacks callbacks) {
        Objects.requireNonNull(callbacks, "callbacks");
        return new LifecycleBridge() {
            public boolean opened(ScopeId s, String e, String o) { return callbacks.onOrderOpened(s, e, o); }
            public boolean executing(ScopeId s, String e, String o) { return callbacks.onOrderExecuting(s, e, o); }
            public boolean progress(ScopeId s, String e, String o, int p) { return callbacks.onConfirmedProgress(s, e, o, p); }
            public boolean completed(ScopeId s, String e, String o, int p) { return callbacks.onOrderCompleted(s, e, o, p); }
            public boolean waitingManual(ScopeId s, String e, String o, String r) { return callbacks.onOrderWaitingManual(s, e, o, r); }
            public boolean failed(ScopeId s, String e, String o, String r) { return callbacks.onOrderFailed(s, e, o, r); }
            public boolean cancelled(ScopeId s, String e, String o, boolean p) { return callbacks.onOrderCancelled(s, e, o, p); }
        };
    }
}
