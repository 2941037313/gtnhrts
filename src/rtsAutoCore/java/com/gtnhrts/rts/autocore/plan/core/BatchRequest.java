package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Read-only request to the P058 batch seam. */
public record BatchRequest(
        Recipe recipe,
        ResourceKey targetKey,
        int neededAmount,
        int stageIndex,
        Optional<StationId> preferredStation,
        List<Station> eligibleStations,
        PortTopology topology,
        PlanPolicy policy,
        int remainingStageBudget) {

    public BatchRequest {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(targetKey, "targetKey");
        if (neededAmount <= 0 || stageIndex < 0 || remainingStageBudget < 0) {
            throw new IllegalArgumentException("neededAmount must be > 0; stageIndex/budget >= 0");
        }
        Objects.requireNonNull(preferredStation, "preferredStation");
        Objects.requireNonNull(eligibleStations, "eligibleStations");
        eligibleStations = List.copyOf(eligibleStations);
        Objects.requireNonNull(topology, "topology");
        Objects.requireNonNull(policy, "policy");
    }
}
