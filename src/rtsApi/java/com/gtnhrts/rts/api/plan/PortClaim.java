package com.gtnhrts.rts.api.plan;

import java.util.Objects;
import java.util.Set;

/** C05 shared-port claim; only explicit ports can be acquired. */
public record PortClaim(String claimId, String orderId, int stageIndex, String groupId, Set<String> ports, ClaimKind kind,
        ClaimState state, long acquiredTick) {
    public PortClaim {
        requireText(claimId, "claimId");
        requireText(orderId, "orderId");
        requireText(groupId, "groupId");
        if (stageIndex < 0 || acquiredTick < 0) {
            throw new IllegalArgumentException("stageIndex and acquiredTick must be >= 0");
        }
        ports = Set.copyOf(Objects.requireNonNull(ports, "ports"));
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
