package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Shared-port capacity/serialization result; never a PortClaim or execution reservation. */
public record SharedPortConstraint(
        boolean feasible,
        Set<PortId> requiredPorts,
        List<BatchChain> chains,
        int capacity,
        int demand,
        String reason) {

    public SharedPortConstraint {
        List<PortId> portCopy = new ArrayList<>();
        for (PortId port : Objects.requireNonNull(requiredPorts, "requiredPorts")) {
            portCopy.add(Objects.requireNonNull(port, "port"));
        }
        portCopy.sort(Comparator.comparing(PortId::value));
        requiredPorts = Collections.unmodifiableSet(new LinkedHashSet<>(portCopy));
        List<BatchChain> chainCopy = new ArrayList<>();
        for (BatchChain chain : Objects.requireNonNull(chains, "chains")) {
            chainCopy.add(Objects.requireNonNull(chain, "chain"));
        }
        chainCopy.sort(Comparator.comparingInt(BatchChain::fromShard)
                .thenComparingInt(BatchChain::toShard).thenComparing(BatchChain::sharedPort));
        chains = Collections.unmodifiableList(chainCopy);
        if (capacity < 0 || demand < 0) {
            throw new IllegalArgumentException("capacity/demand must be >= 0");
        }
        if (feasible && reason != null) {
            throw new IllegalArgumentException("feasible constraint must not carry a reason");
        }
        if (!feasible && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException("infeasible constraint needs a reason");
        }
    }

    public static SharedPortConstraint ok(Set<PortId> requiredPorts, List<BatchChain> chains,
            int capacity, int demand) {
        return new SharedPortConstraint(true, requiredPorts, chains, capacity, demand, null);
    }

    public static SharedPortConstraint rejected(String reason) {
        return new SharedPortConstraint(false, Set.of(), List.of(), 0, 0, reason);
    }
}
