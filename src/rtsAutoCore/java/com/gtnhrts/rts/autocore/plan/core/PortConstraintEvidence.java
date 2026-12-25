package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Typed shared-port evidence actually exposed by a batch/stage decision. capacity/demand are
 * -1 when the upstream decision did not publish them; they are never fabricated as zero.
 */
public record PortConstraintEvidence(
        boolean evaluated,
        boolean feasible,
        String code,
        String reason,
        Set<PortId> requiredPorts,
        List<BatchChain> chains,
        int capacity,
        int demand) {
    public PortConstraintEvidence {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(reason, "reason");
        if (!evaluated && (feasible || !code.isEmpty() || !reason.isEmpty())) {
            throw new IllegalArgumentException("unevaluated constraint carries no verdict");
        }
        if (evaluated && !feasible && (code.isBlank() || reason.isBlank())) {
            throw new IllegalArgumentException("infeasible constraint needs code and reason");
        }
        if (capacity < -1 || demand < -1 || (capacity >= 0 && demand >= 0 && demand < 0)) {
            throw new IllegalArgumentException("capacity/demand must be -1 unknown or >= 0");
        }
        ArrayList<PortId> portList = new ArrayList<>(Objects.requireNonNull(requiredPorts, "requiredPorts"));
        portList.forEach(p -> Objects.requireNonNull(p, "port"));
        portList.sort(Comparator.comparing(PortId::value));
        requiredPorts = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(portList));
        List<BatchChain> chainCopy = new ArrayList<>(Objects.requireNonNull(chains, "chains"));
        chainCopy.forEach(c -> Objects.requireNonNull(c, "chain"));
        chains = List.copyOf(chainCopy);
    }
    public boolean sharedPortViolation() {
        return evaluated && !feasible && PlanCoreDiagnostics.SHARED_PORT.equals(code);
    }
}
