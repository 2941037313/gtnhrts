package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import java.util.Objects;

/** Immutable target intent; execution requires confirmed order and a host-injected bridge. */
public record DemolitionRequest(DemolitionOrder order, DemolitionTarget target) {
    public DemolitionRequest { Objects.requireNonNull(order); Objects.requireNonNull(target); if (!order.confirmed()) throw new IllegalArgumentException("unconfirmed order"); }
    public String idempotencyKey() { return order.orderId() + "|" + target.pos().x() + "," + target.pos().y() + "," + target.pos().z(); }
}
