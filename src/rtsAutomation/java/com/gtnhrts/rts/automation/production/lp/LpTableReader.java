package com.gtnhrts.rts.automation.production.lp;

import com.gtnhrts.rts.api.plan.LpOrder;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.automation.storage.lp.LpRequestTableGateway;
import java.util.*;
import java.util.function.Function;

/** Read-only wrapper over P037 request-table gateway; never opens, clicks, writes or sends. */
public final class LpTableReader {
    private final LpRequestTableGateway gateway;
    private final Function<LpOrder,Optional<StorageRef>> resolver;
    public LpTableReader(LpRequestTableGateway gateway, Function<LpOrder,Optional<StorageRef>> resolver) {
        this.gateway = Objects.requireNonNull(gateway, "gateway"); this.resolver = Objects.requireNonNull(resolver, "resolver");
    }
    public Optional<LpRequestTableGateway.LpTableObservation> observe(LpOrder order, long tick) {
        if (order == null || tick < 0L) return Optional.empty();
        try {
            Optional<StorageRef> ref = resolver.apply(order);
            if (ref == null || ref.isEmpty()) return Optional.empty();
            Optional<LpRequestTableGateway.LpTableObservation> result = gateway.observe(ref.get(), tick);
            return result == null ? Optional.empty() : result;
        } catch (RuntimeException unavailable) { return Optional.empty(); }
    }
    public static boolean confirmed27(LpRequestTableGateway.LpTableObservation observation) {
        return observation != null && observation.windowConfirmed() && observation.slotCount() == 27
                && observation.diagnosticCode().isEmpty() && observation.window().windowId() != 0
                && observation.window().slotCount() == 27;
    }
}
