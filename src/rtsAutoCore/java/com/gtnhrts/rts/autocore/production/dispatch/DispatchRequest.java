package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.List;
import java.util.Objects;

/**
 * Immutable dispatch input. stations/claims are snapshot values; topology is read-only;
 * optional sharedGroups supplies explicit P068 capacities/kinds. referencePos is the only
 * distance origin and its dimension is the required dimension when present. cancel null
 * means CancelToken.none(); tick is used only for PlanDeviation evidence.
 */
public record DispatchRequest(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
        DispatchPolicy policy, CancelToken cancel, StageRequirements requirements, WorldPos referencePos, long tick,
        SharedGroupRegistry sharedGroups) {
    public DispatchRequest {
        Objects.requireNonNull(stage, "stage");
        stations = List.copyOf(Objects.requireNonNull(stations, "stations"));
        Objects.requireNonNull(topology, "topology");
        claims = List.copyOf(Objects.requireNonNull(claims, "claims"));
        Objects.requireNonNull(policy, "policy");
        cancel = cancel == null ? CancelToken.none() : cancel;
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
    }

    /** Convenience: no explicit capability requirements/reference/shared registry; tick 0. */
    public DispatchRequest(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy, CancelToken cancel) {
        this(stage, stations, topology, claims, policy, cancel, null, null, 0L, null);
    }

    public DispatchRequest(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy, CancelToken cancel, StageRequirements requirements, WorldPos referencePos, long tick) {
        this(stage, stations, topology, claims, policy, cancel, requirements, referencePos, tick, null);
    }
}
