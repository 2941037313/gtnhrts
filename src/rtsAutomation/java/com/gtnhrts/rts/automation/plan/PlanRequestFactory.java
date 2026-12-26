package com.gtnhrts.rts.automation.plan;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import java.util.Map;
import java.util.Objects;

/** Pure PlanRequest assembly. Unknown stock is represented only by UNKNOWN confidence, never zero-filled. */
public final class PlanRequestFactory {
    public PlanRequest create(PlanId requestId, Goal goal, PlanSnapshotSource.Snapshot snapshot) {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(goal, "goal");
        Objects.requireNonNull(snapshot, "snapshot");
        Observation source = snapshot.observation();
        Observation effective = new Observation(source.observedAtTick(), snapshot.worldRevision(), source.source(),
                snapshot.confirmedStockKnown() ? source.confidence() : Confidence.UNKNOWN);
        Map<com.gtnhrts.rts.api.resource.ResourceKey, Integer> stock = snapshot.confirmedStockKnown()
                ? snapshot.confirmedStock() : Map.of();
        return new PlanRequest(requestId, snapshot.generation(), snapshot.worldRevision(), goal, stock, effective,
                snapshot.catalog(), snapshot.stations(), snapshot.topology(), snapshot.policy(), snapshot.budget());
    }
}
