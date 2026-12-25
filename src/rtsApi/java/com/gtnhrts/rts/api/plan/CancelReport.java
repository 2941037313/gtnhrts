package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Objects;

/** C05 honest cancel report; outstanding/unconfirmed work is not hidden. */
public record CancelReport(List<String> releasedClaims, List<String> inFlightUnconfirmed, List<String> machineLeftovers,
        List<String> outstandingOrders, boolean recoveryRequired) {
    public CancelReport {
        releasedClaims = List.copyOf(Objects.requireNonNull(releasedClaims, "releasedClaims"));
        inFlightUnconfirmed = List.copyOf(Objects.requireNonNull(inFlightUnconfirmed, "inFlightUnconfirmed"));
        machineLeftovers = List.copyOf(Objects.requireNonNull(machineLeftovers, "machineLeftovers"));
        outstandingOrders = List.copyOf(Objects.requireNonNull(outstandingOrders, "outstandingOrders"));
    }
}
