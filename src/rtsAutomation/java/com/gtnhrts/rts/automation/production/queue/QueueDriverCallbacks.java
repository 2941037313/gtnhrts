package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.CancelReport;
import java.util.Objects;

/** P073 driver callback port; every order must be explicitly bound before completion. */
public final class QueueDriverCallbacks {

    private final QueueServiceAdapter adapter;

    public QueueDriverCallbacks(QueueServiceAdapter adapter) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
    }

    public boolean onOrderOpened(ScopeId scope, String entryId, String orderId) {
        return adapter.bindOrder(scope, entryId, orderId);
    }

    public boolean onOrderExecuting(ScopeId scope, String entryId, String orderId) {
        return adapter.markExecuting(scope, entryId, orderId);
    }

    public boolean onConfirmedProgress(ScopeId scope, String entryId, String orderId,
            int confirmedProduced) {
        return adapter.onConfirmedProgress(scope, entryId, orderId, confirmedProduced);
    }

    public boolean onOrderCompleted(ScopeId scope, String entryId, String orderId,
            int confirmedProduced) {
        return adapter.onCompleted(scope, entryId, orderId, confirmedProduced);
    }

    public boolean onOrderWaitingManual(ScopeId scope, String entryId, String orderId,
            String reasonCode) {
        return adapter.onWaitingManual(scope, entryId, orderId, reasonCode);
    }

    public boolean onOrderFailed(ScopeId scope, String entryId, String orderId, String reasonCode) {
        return adapter.onOrderFailed(scope, entryId, orderId, reasonCode);
    }

    public boolean onOrderCancelled(ScopeId scope, String entryId, String orderId, boolean partial) {
        return adapter.onOrderCancelled(scope, entryId, orderId, partial);
    }

    public boolean onOrderCancelled(ScopeId scope, String entryId, String orderId,
            CancelReport report) {
        boolean partial = report != null && (report.recoveryRequired()
                || !report.inFlightUnconfirmed().isEmpty() || !report.machineLeftovers().isEmpty()
                || !report.outstandingOrders().isEmpty());
        return onOrderCancelled(scope, entryId, orderId, partial);
    }
}
