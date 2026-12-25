package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDeviation;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** One selected station with whole-batch share, chosen ports and optional deviation evidence. */
public record Assignment(Station station, Set<PortId> ports, int batchCount, Optional<PlanDeviation> deviation,
        String reason) {
    public Assignment {
        Objects.requireNonNull(station, "station");
        ports = Set.copyOf(Objects.requireNonNull(ports, "ports"));
        if (batchCount <= 0) {
            throw new IllegalArgumentException("batchCount must be > 0");
        }
        Objects.requireNonNull(deviation, "deviation");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }
}
